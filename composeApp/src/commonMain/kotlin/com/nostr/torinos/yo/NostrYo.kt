package com.nostr.torinos.yo

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.RelayPublishResult
import com.nostr.torinos.network.isFullEventId
import kotlinx.coroutines.CancellationException

/*
 * nostr-yo（https://github.com/kojira/nostr-yo）の Yo。相手の最新の kind 0 に付ける kind 7 のリアクション。
 * NIP として決まったものではなく、nostr-yo の SPEC.md に従う。
 */

internal const val YO_CONTENT = ":yo:"
internal const val YO_SHORTCODE = "yo"

/** nostr-yo が使う絵文字画像。受け取る側は URL を問わないが、nostr-yo に合わせておく。 */
internal const val YO_EMOJI_URL = "https://kojira.github.io/nostr-yo/yo.png"

/** 時計のずれとして許す、未来の created_at の幅。 */
private const val MAX_FUTURE_SECONDS = 10 * 60L

private const val PROFILE_KIND = 0
private const val REACTION_KIND = 7

/**
 * [pubkey] のプロフィール（kind 0）へのリアクションか。Yo の受け取り条件のうち、中身（`:yo:` と絵文字）以外。
 * - `p` タグがちょうど1つで [pubkey]
 * - `e` タグがちょうど1つで64桁の ID。作者ヒントがあれば [pubkey]
 * - `k` が `0`、`a` タグなし
 * - created_at が [now] から10分より先でない
 */
fun NostrEvent.isProfileReactionFor(pubkey: String, now: Long): Boolean {
    if (kind != REACTION_KIND) return false
    if (createdAt > now + MAX_FUTURE_SECONDS) return false
    val pTags = tags.filter { it.firstOrNull() == "p" }
    if (pTags.size != 1 || pTags[0].getOrNull(1) != pubkey) return false
    val eTags = tags.filter { it.firstOrNull() == "e" }
    if (eTags.size != 1) return false
    val eTag = eTags[0]
    if (!isFullEventId(eTag.getOrNull(1).orEmpty())) return false
    eTag.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let { if (it != pubkey) return false }
    if (tags.none { it.firstOrNull() == "k" && it.getOrNull(1) == PROFILE_KIND.toString() }) return false
    if (tags.any { it.firstOrNull() == "a" }) return false
    return true
}

/** `k` が `0` の kind 7。宛先の確認（[isProfileReactionFor]）はしない。 */
fun NostrEvent.claimsProfileReaction(): Boolean =
    kind == REACTION_KIND && tags.any { it.firstOrNull() == "k" && it.getOrNull(1) == PROFILE_KIND.toString() }

/** 中身が Yo か。宛先は [isProfileReactionFor] で確かめる。 */
fun NostrEvent.isYo(): Boolean {
    if (content != YO_CONTENT) return false
    val emoji = tags.filter { it.firstOrNull() == "emoji" }
    if (emoji.size != 1 || emoji[0].getOrNull(1) != YO_SHORTCODE) return false
    val url = emoji[0].getOrNull(2) ?: return false
    return url.length <= 2048 && url.startsWith("https://") && '@' !in url.substringAfter("https://").substringBefore('/')
}

/** [profile]（相手の最新の kind 0）への Yo のタグ。 */
internal fun yoTags(profile: NostrEvent, relayHint: String?): List<List<String>> = listOf(
    listOf("e", profile.id, relayHint.orEmpty(), profile.pubkey),
    listOf("p", profile.pubkey),
    listOf("k", PROFILE_KIND.toString()),
    listOf("emoji", YO_SHORTCODE, YO_EMOJI_URL),
    listOf("t", YO_SHORTCODE),
)

/** [events] のうち [pubkey] の一番新しい kind 0。 */
internal fun latestProfileEvent(pubkey: String, events: Collection<NostrEvent>): NostrEvent? =
    events.filter { it.kind == PROFILE_KIND && it.pubkey == pubkey }
        .maxWithOrNull(compareBy<NostrEvent> { it.createdAt }.thenByDescending { it.id })

/**
 * Yo を送る。相手の最新の kind 0 が見つからなければ送らない（nostr-yo と同じ）。
 * 自分の書き込みリレーに加えて [send] の `extraRelays` にも送る。受け取った Yo を見つけたリレーを渡すと、
 * nostr-yo の利用者が見ているリレーに届く。
 */
class YoSender(
    private val signer: AccountSigner?,
    /** 署名を確かめた、相手の最新の kind 0。見つからなければ null。 */
    private val fetchLatestProfile: suspend (String) -> NostrEvent?,
    /** その kind 0 を見かけたリレー。 */
    private val relayHint: (String) -> String?,
    /** 自分の書き込みリレーと、渡したリレーに送る。 */
    private val publish: suspend (NostrEvent, Set<String>) -> RelayPublishResult,
) {
    suspend fun send(recipient: String, extraRelays: Set<String> = emptySet()): Result<NostrEvent> = try {
        val activeSigner = signer ?: error("秘密鍵が設定されていません")
        val profile = fetchLatestProfile(recipient)?.takeIf { it.kind == PROFILE_KIND && it.pubkey == recipient }
            ?: error("相手のプロフィールが見つからないため Yo を送れません")
        val event = activeSigner.sign(
            content = YO_CONTENT,
            kind = REACTION_KIND,
            tags = yoTags(profile, relayHint(profile.id)),
        )
        val result = publish(event, extraRelays)
        check(result.succeededRelays.isNotEmpty()) { "すべてのリレーへの送信に失敗しました" }
        Result.success(event)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
}
