package com.nostr.torinos.model

data class ReplyEventReference(
    val id: String,
    val kind: Int,
    val pubkey: String,
    val relayUrl: String? = null,
    val pubkeyRelayUrl: String? = null,
    /** 記事などaddressable eventのaddress。指定時はNIP-22の`A`/`a`タグで参照する。 */
    val address: String? = null,
)

sealed interface ReplyTarget {
    val parent: ReplyEventReference
    val eventKind: Int
    fun tags(): List<List<String>>

    /**
     * 通常タイムラインの返信。kind 1 のノートへの返信は [replyKind] に従って kind 1（NIP-10）か kind 1111（NIP-22）で出す。
     * 記事などへのコメントや kind 1111 への返信は、選択にかかわらず kind 1111 にする。
     */
    data class Timeline(
        val root: ReplyEventReference,
        override val parent: ReplyEventReference,
        val replyKind: TimelineReplyKind = TimelineReplyKind.Comment,
    ) : ReplyTarget {
        private val asNote: Boolean
            get() = replyKind == TimelineReplyKind.Note &&
                root.kind == 1 && parent.kind == 1 &&
                root.address == null && parent.address == null &&
                root.id.isNotBlank()

        override val eventKind: Int get() = if (asNote) 1 else COMMENT_EVENT_KIND

        override fun tags(): List<List<String>> = if (asNote) noteTags() else commentTags()

        /** NIP-10 の印付き e タグ。返信先の作者を先に、スレッドの作者を後に p タグへ入れる。 */
        private fun noteTags(): List<List<String>> = buildList {
            add(markedEventTag(root, "root"))
            if (parent.id != root.id) add(markedEventTag(parent, "reply"))
            listOf(parent, root).map { it.pubkey }.filter { it.isNotBlank() }.distinct().forEach { pubkey ->
                add(listOf("p", pubkey))
            }
        }

        private fun commentTags(): List<List<String>> = buildList {
            root.address?.let { add(addressTag("A", it, root)) }
            if (root.id.isNotBlank()) add(eventTag("E", root))
            else require(root.address != null) { "返信のルートにはIDまたはaddressが必要です" }
            add(listOf("K", root.kind.toString()))
            add(pubkeyTag("P", root))
            parent.address?.let { add(addressTag("a", it, parent)) }
            add(eventTag("e", parent))
            add(listOf("k", parent.kind.toString()))
            add(pubkeyTag("p", parent))
        }
    }

    data class Channel(
        val channelId: String,
        override val parent: ReplyEventReference,
        /** チャンネル(kind 40)の relay hint。通常は relay context の primaryHint(第16.8節)。 */
        val channelRelayUrl: String? = null,
    ) : ReplyTarget {
        override val eventKind: Int = 42

        override fun tags(): List<List<String>> =
            ChannelEventTags.replyMessage(channelId, channelRelayUrl, parent)
    }
}

/**
 * ToriNos が通常タイムラインの返信として扱う、kind 1 か投票の配下の NIP-22 コメントかを検証する。
 * 作者の手がかり（E/e の4番目、P/p）は省くクライアントがあるので必須にしない。あって食い違うときだけ断る。
 * 返信するときに足りない root の作者は [com.nostr.torinos.network.resolveReplyTarget] が root から補う。
 */
fun NostrEvent.isSupportedTimelineComment(): Boolean {
    if (kind != COMMENT_EVENT_KIND) return false
    val rootEvent = tags.firstOrNull { it.firstOrNull() == "E" } ?: return false
    val rootKind = tags.firstOrNull { it.firstOrNull() == "K" }?.getOrNull(1)
    val parentEvent = tags.lastOrNull { it.firstOrNull() == "e" } ?: return false
    val parentKind = tags.firstOrNull { it.firstOrNull() == "k" }?.getOrNull(1)
    return rootKind in TIMELINE_COMMENT_ROOT_KINDS &&
        (parentKind == rootKind || parentKind == COMMENT_EVENT_KIND.toString()) &&
        rootEvent.getOrNull(1)?.isNotBlank() == true &&
        parentEvent.getOrNull(1)?.isNotBlank() == true &&
        authorHintAgrees(rootEvent, "P") &&
        authorHintAgrees(parentEvent, "p")
}

/** [eventTag] の4番目の pubkey と、[pubkeyTagName] のタグが両方あるなら一致する。 */
private fun NostrEvent.authorHintAgrees(eventTag: List<String>, pubkeyTagName: String): Boolean {
    val hinted = eventTag.getOrNull(3)?.takeIf { it.isNotBlank() } ?: return true
    val tagged = tags.filter { it.firstOrNull() == pubkeyTagName }.mapNotNull { it.getOrNull(1)?.takeIf(String::isNotBlank) }
    return tagged.isEmpty() || hinted in tagged
}

fun NostrEvent.toReplyTarget(noteContext: NoteContext): ReplyTarget? = when (noteContext) {
    NoteContext.Timeline -> toTimelineReplyTarget()
    is NoteContext.Channel -> takeIf { kind == noteContext.eventKind }?.let {
        ReplyTarget.Channel(
            channelId = noteContext.channelId,
            parent = ReplyEventReference(id = id, kind = kind, pubkey = pubkey),
        )
    }
}

fun NostrEvent.toTimelineReplyTarget(): ReplyTarget.Timeline? = when (kind) {
    POLL_EVENT_KIND -> ReplyEventReference(id = id, kind = kind, pubkey = pubkey).let { ReplyTarget.Timeline(root = it, parent = it) }
    1 -> {
        val parent = ReplyEventReference(id = id, kind = kind, pubkey = pubkey)
        if (tags.none { it.firstOrNull() == "e" }) {
            return ReplyTarget.Timeline(root = parent, parent = parent)
        }
        val rootHint = timelineRootHint() ?: return null
        val rootPubkey = rootHint.pubkey ?: return null
        ReplyTarget.Timeline(
            root = ReplyEventReference(
                id = rootHint.id,
                kind = 1,
                pubkey = rootPubkey,
                relayUrl = rootHint.relayUrl,
            ),
            parent = parent,
        )
    }
    COMMENT_EVENT_KIND -> {
        val rootEventTag = tags.firstOrNull { it.firstOrNull() == "E" } ?: return null
        val rootId = rootEventTag.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val rootEventPubkey = rootEventTag.getOrNull(3)?.takeIf { it.isNotBlank() }
        val rootKind = tags.firstOrNull { it.firstOrNull() == "K" }
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?.takeIf { it in 0..65535 }
            ?: return null
        // E の4番目を省くクライアントがあるので、P だけでも root の作者とする。両方あって食い違うなら使わない。
        val rootPubkey = tags.firstOrNull { it.firstOrNull() == "P" }
            ?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        if (rootEventPubkey != null && rootPubkey != rootEventPubkey) return null
        ReplyTarget.Timeline(
            root = ReplyEventReference(
                id = rootId,
                kind = rootKind,
                pubkey = rootPubkey,
                relayUrl = rootEventTag.getOrNull(2)?.takeIf { it.isNotBlank() },
                pubkeyRelayUrl = tags.firstOrNull { it.firstOrNull() == "P" }
                    ?.getOrNull(2)
                    ?.takeIf { it.isNotBlank() },
            ),
            parent = ReplyEventReference(id = id, kind = kind, pubkey = pubkey),
        )
    }
    else -> null
}

internal data class ReplyRootHint(
    val id: String,
    val relayUrl: String?,
    val pubkey: String?,
)

internal fun NostrEvent.timelineRootHint(): ReplyRootHint? = when (kind) {
    COMMENT_EVENT_KIND -> tags.firstOrNull { it.firstOrNull() == "E" }?.let { tag ->
        ReplyRootHint(
            id = tag.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null,
            relayUrl = tag.getOrNull(2)?.takeIf { it.isNotBlank() },
            pubkey = tag.getOrNull(3)?.takeIf { it.isNotBlank() },
        )
    }
    1 -> {
        val eventTags = tags.filter { it.firstOrNull() == "e" }
        if (eventTags.isEmpty()) return null
        val hasMarkers = eventTags.any { it.getOrNull(3) == "root" || it.getOrNull(3) == "reply" }
        val rootTag = eventTags.firstOrNull { it.getOrNull(3) == "root" }
            ?: eventTags.firstOrNull().takeUnless { hasMarkers }
            ?: return null
        ReplyRootHint(
            id = rootTag.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null,
            relayUrl = rootTag.getOrNull(2)?.takeIf { it.isNotBlank() },
            pubkey = rootTag.getOrNull(4)?.takeIf { it.isNotBlank() },
        )
    }
    else -> null
}

/** kind 1 のノートへの返信をどちらの kind で出すか。既定は多くのクライアントで見える kind 1。 */
enum class TimelineReplyKind(val storageValue: String) {
    /** kind 1（NIP-10）。 */
    Note("kind1"),

    /** kind 1111（NIP-22）。 */
    Comment("kind1111"),
    ;

    companion object {
        val Default = Note

        fun fromStorage(value: String?): TimelineReplyKind = entries.firstOrNull { it.storageValue == value } ?: Default
    }
}

/** 通常タイムラインの返信なら [kind] を選ぶ。チャンネルの返信はそのまま。 */
fun ReplyTarget.withTimelineReplyKind(kind: TimelineReplyKind): ReplyTarget =
    if (this is ReplyTarget.Timeline) copy(replyKind = kind) else this

private fun markedEventTag(reference: ReplyEventReference, marker: String): List<String> =
    listOf("e", reference.id, reference.relayUrl.orEmpty(), marker, reference.pubkey)

private fun addressTag(name: String, address: String, reference: ReplyEventReference): List<String> =
    listOf(name, address, reference.relayUrl.orEmpty())

private fun eventTag(name: String, reference: ReplyEventReference): List<String> =
    listOf(name, reference.id, reference.relayUrl.orEmpty(), reference.pubkey)

private fun pubkeyTag(name: String, reference: ReplyEventReference): List<String> =
    buildList {
        add(name)
        add(reference.pubkey)
        reference.pubkeyRelayUrl?.let { add(it) }
    }
