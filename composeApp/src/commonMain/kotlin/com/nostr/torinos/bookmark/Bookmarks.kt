package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.isFullEventId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** NIP-51 Bookmarks（トップ）。docs/bookmark-design.md B1。 */
internal const val KIND_BOOKMARKS = 10003

/** NIP-51 Bookmark sets（フォルダ）。 */
internal const val KIND_BOOKMARK_SETS = 30003

/** 記事（NIP-23）。ブックマークの `a` はこの kind を指すものだけを項目として読む。 */
internal const val KIND_LONG_FORM = 30023

/** フォルダの深さの上限（B2）。 */
internal const val MAX_FOLDER_DEPTH = 3

/** ブックマークの1項目。[tag] は元のタグ（リレーヒントなどをそのまま書き戻す）。 */
sealed interface BookmarkRef {
    val key: String
    val tag: List<String>

    /** kind 1 の投稿（`e`）。 */
    data class Note(val id: String, override val tag: List<String> = listOf("e", id)) : BookmarkRef {
        override val key: String get() = id
    }

    /** 記事（`a`、`30023:<pubkey>:<d>`）。 */
    data class Address(val coordinate: String, override val tag: List<String> = listOf("a", coordinate)) : BookmarkRef {
        override val key: String get() = coordinate
        val pubkey: String get() = coordinate.split(':')[1]
        val identifier: String get() = coordinate.substringAfter(':').substringAfter(':')
    }

    companion object {
        /** 項目として読めるタグなら返す。読めないものは知らないタグとして残す。 */
        fun fromTag(tag: List<String>): BookmarkRef? {
            val value = tag.getOrNull(1) ?: return null
            return when (tag.firstOrNull()) {
                "e" -> if (isFullEventId(value)) Note(value, tag) else null
                "a" -> if (isArticleCoordinate(value)) Address(value, tag) else null
                else -> null
            }
        }

        fun article(pubkey: String, identifier: String, relayHint: String? = null): Address {
            val coordinate = "$KIND_LONG_FORM:$pubkey:$identifier"
            return Address(coordinate, listOfNotNull("a", coordinate, relayHint))
        }

        fun note(id: String, relayHint: String? = null): Note = Note(id, listOfNotNull("e", id, relayHint))
    }
}

private fun isArticleCoordinate(value: String): Boolean {
    val parts = value.split(':', limit = 3)
    return parts.size == 3 && parts[0] == KIND_LONG_FORM.toString() && isFullEventId(parts[1])
}

/** リストの識別。トップは `d` が null。 */
data class BookmarkListKey(val kind: Int, val d: String?) {
    companion object {
        val Default = BookmarkListKey(KIND_BOOKMARKS, null)
        fun folder(d: String) = BookmarkListKey(KIND_BOOKMARK_SETS, d)
    }
}

/**
 * 1つのリスト（トップかフォルダ）。項目は古い順（タグの順）。
 *
 * - [otherTags]：項目以外のタグ（`d`・`title`・知らないタグ）。順番ごと残す。
 * - [privateOtherTags]：非公開側の項目以外のタグ。
 * - [privateUnreadable]：`content` があるのに読めなかった。書き換えない（B7）。
 */
data class BookmarkList(
    val pubkey: String,
    val key: BookmarkListKey,
    val path: List<String>,
    val publicItems: List<BookmarkRef>,
    val privateItems: List<BookmarkRef>,
    val otherTags: List<List<String>>,
    val privateOtherTags: List<List<String>> = emptyList(),
    val privateUnreadable: Boolean = false,
    val createdAt: Long,
) {
    val isDefault: Boolean get() = key.kind == KIND_BOOKMARKS

    /** 公開の項目が無く、非公開の項目だけがある（B4）。 */
    val isPrivate: Boolean get() = publicItems.isEmpty() && privateItems.isNotEmpty()

    /** 表示の並び。新しく足したものを先に。公開と非公開の両方にあれば1つにする。 */
    val itemsNewestFirst: List<BookmarkRef>
        get() = (publicItems + privateItems).asReversed().distinctBy { it.key }

    fun contains(key: String): Boolean = publicItems.any { it.key == key } || privateItems.any { it.key == key }

    /** 削除したフォルダ（項目も題も無い kind 30003）。一覧に出さない。 */
    val isDeletedFolder: Boolean
        get() = !isDefault && publicItems.isEmpty() && privateItems.isEmpty() &&
            otherTags.none { it.firstOrNull() == "title" }
}

/**
 * [event] を読む。[privatePlaintext] は `content` を復号したもの（`content` が空なら null）。
 * `content` があって復号できなかったときは [privateUnreadable] を true にする。
 */
internal fun parseBookmarkList(
    event: NostrEvent,
    privatePlaintext: String?,
    privateUnreadable: Boolean = false,
): BookmarkList {
    val (publicItems, otherTags) = splitItems(event.tags)
    val privateTags = privatePlaintext?.let(::decodePrivateTags)
    val (privateItems, privateOther) = splitItems(privateTags.orEmpty())
    val d = if (event.kind == KIND_BOOKMARK_SETS) event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1).orEmpty() else null
    val path = if (event.kind == KIND_BOOKMARK_SETS) {
        val title = event.tags.firstOrNull { it.firstOrNull() == "title" }?.getOrNull(1)
        parseFolderPath(title).ifEmpty { parseFolderPath(d) }.ifEmpty { listOf(UNTITLED_FOLDER) }
    } else {
        emptyList()
    }
    return BookmarkList(
        pubkey = event.pubkey,
        key = BookmarkListKey(event.kind, d),
        path = path,
        publicItems = publicItems,
        privateItems = privateItems,
        otherTags = otherTags,
        privateOtherTags = privateOther,
        privateUnreadable = privateUnreadable || (event.content.isNotBlank() && privatePlaintext != null && privateTags == null),
        createdAt = event.createdAt,
    )
}

internal const val UNTITLED_FOLDER = "無題"

private fun splitItems(tags: List<List<String>>): Pair<List<BookmarkRef>, List<List<String>>> {
    val items = mutableListOf<BookmarkRef>()
    val seen = mutableSetOf<String>()
    val others = mutableListOf<List<String>>()
    tags.forEach { tag ->
        val ref = BookmarkRef.fromTag(tag)
        when {
            ref == null -> others += tag
            seen.add(ref.key) -> items += ref
            else -> Unit // 重複は捨てる
        }
    }
    return items to others
}

/** 非公開の `content`（タグの配列の JSON）を読む。形が違えば null。 */
internal fun decodePrivateTags(plaintext: String): List<List<String>>? = runCatching {
    Json.parseToJsonElement(plaintext).jsonArray.map { tag ->
        tag.jsonArray.map { it.jsonPrimitive.contentOrNull ?: error("null") }
    }
}.getOrNull()

internal fun encodePrivateTags(tags: List<List<String>>): String =
    JsonArray(tags.map { tag -> JsonArray(tag.map(::JsonPrimitive)) }).toString()

/** 書き出す公開のタグ。フォルダは `title` を [BookmarkList.path] に合わせる。 */
internal fun bookmarkPublicTags(list: BookmarkList): List<List<String>> {
    val others = if (list.isDefault) {
        list.otherTags
    } else {
        val title = listOf("title", list.path.joinToString("/"))
        val withD = if (list.otherTags.any { it.firstOrNull() == "d" }) list.otherTags else listOf(listOf("d", list.key.d.orEmpty())) + list.otherTags
        if (withD.any { it.firstOrNull() == "title" }) {
            withD.map { if (it.firstOrNull() == "title") title else it }
        } else {
            val dIndex = withD.indexOfFirst { it.firstOrNull() == "d" }
            withD.take(dIndex + 1) + listOf(title) + withD.drop(dIndex + 1)
        }
    }
    return others + list.publicItems.map { it.tag }
}

/** 書き出す非公開のタグ。無ければ空。 */
internal fun bookmarkPrivateTags(list: BookmarkList): List<List<String>> =
    list.privateOtherTags + list.privateItems.map { it.tag }

/**
 * 「/」で分けたフォルダのパス。前後の空白と空の段を除く。
 * 深さが [MAX_FOLDER_DEPTH] を超える分は、最後の段にまとめる（B2：3段目の下にまとめて出す）。
 */
internal fun parseFolderPath(title: String?): List<String> {
    val segments = title.orEmpty().split('/').map { it.trim() }.filter { it.isNotEmpty() }
    if (segments.size <= MAX_FOLDER_DEPTH) return segments
    return segments.take(MAX_FOLDER_DEPTH - 1) + segments.drop(MAX_FOLDER_DEPTH - 1).joinToString("/")
}

/** フォルダ名として使える文字か。「/」は段の区切りなので入れられない。 */
internal fun isValidFolderName(name: String): Boolean = name.isNotBlank() && '/' !in name

sealed interface BookmarkChange {
    data class Add(val ref: BookmarkRef) : BookmarkChange
    data class Remove(val key: String) : BookmarkChange
}

/**
 * 変更を当てる。変わらなければ null。追加は [toPrivate] なら非公開の末尾、そうでなければ公開の末尾（B4）。
 * 外すときは公開と非公開の両方から外す。
 */
internal fun BookmarkList.applyChange(change: BookmarkChange, toPrivate: Boolean = isPrivate): BookmarkList? = when (change) {
    is BookmarkChange.Add -> when {
        contains(change.ref.key) -> null
        toPrivate -> copy(privateItems = privateItems + change.ref)
        else -> copy(publicItems = publicItems + change.ref)
    }
    is BookmarkChange.Remove -> if (!contains(change.key)) {
        null
    } else {
        copy(
            publicItems = publicItems.filterNot { it.key == change.key },
            privateItems = privateItems.filterNot { it.key == change.key },
        )
    }
}

/** まだ無いリストを書き換えるときの元。 */
internal fun emptyBookmarkList(pubkey: String, key: BookmarkListKey, path: List<String> = emptyList()): BookmarkList =
    BookmarkList(
        pubkey = pubkey,
        key = key,
        path = path,
        publicItems = emptyList(),
        privateItems = emptyList(),
        otherTags = if (key.d != null) listOf(listOf("d", key.d)) else emptyList(),
        createdAt = 0,
    )

/** フォルダの木の1つの段。[lists] はこのパスちょうどのリスト（同じパスが複数あればすべて）。中身の無い仮のフォルダは空。 */
data class BookmarkFolderNode(
    val name: String,
    val path: List<String>,
    val lists: List<BookmarkList>,
    val children: List<BookmarkFolderNode>,
) {
    /** 書き込み先。同じパスが複数あれば `d` の小さいほう。仮のフォルダなら null。 */
    val primaryList: BookmarkList? get() = lists.minByOrNull { it.key.d.orEmpty() }

    /** このフォルダの項目（子は含めない）。新しく足した順。 */
    val itemsNewestFirst: List<BookmarkRef>
        get() = lists.sortedBy { it.key.d.orEmpty() }.flatMap { it.itemsNewestFirst }.distinctBy { it.key }

    /** 子孫も含めたリスト。 */
    val allLists: List<BookmarkList> get() = lists + children.flatMap { it.allLists }

    fun find(path: List<String>): BookmarkFolderNode? {
        if (path == this.path) return this
        val next = children.firstOrNull { path.size > it.path.size - 1 && path.take(it.path.size) == it.path } ?: return null
        return next.find(path)
    }
}

/** フォルダ（kind 30003）から木を組み立てる。根は名前もパスも空。途中の親が無ければ中身の無い仮のフォルダを作る。名前順。 */
internal fun bookmarkFolderTree(lists: List<BookmarkList>): BookmarkFolderNode {
    val folders = lists.filter { !it.isDefault && !it.isDeletedFolder }
    fun build(path: List<String>): BookmarkFolderNode {
        val here = folders.filter { it.path == path }
        val childNames = folders
            .filter { it.path.size > path.size && it.path.take(path.size) == path }
            .map { it.path[path.size] }
            .distinct()
            .sorted()
        return BookmarkFolderNode(
            name = path.lastOrNull().orEmpty(),
            path = path,
            lists = here,
            children = childNames.map { build(path + it) },
        )
    }
    return build(emptyList())
}

/** ボタンをタップしたときの動き（B5、リアクションと同じく押すたびに付け外し）。 */
enum class BookmarkTapAction { Add, Remove }

/** [memberOf] は、その項目が入っているリスト。どこかに入っていれば外す。 */
internal fun bookmarkTapAction(memberOf: Set<BookmarkListKey>): BookmarkTapAction =
    if (memberOf.isEmpty()) BookmarkTapAction.Add else BookmarkTapAction.Remove

/** 「すべて」：全リストの項目を重複なしで。並びは呼び出し側（投稿の新しい順）で決める。 */
internal fun allBookmarkRefs(lists: List<BookmarkList>): List<BookmarkRef> =
    lists.filterNot { it.isDeletedFolder }.flatMap { it.itemsNewestFirst }.distinctBy { it.key }
