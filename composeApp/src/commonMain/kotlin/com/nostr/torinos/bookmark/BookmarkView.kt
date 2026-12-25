package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent

/**
 * タブで開いている場所（docs/bookmark-design.md「ブックマークのタブ」）。
 * フォルダに入れないブックマーク（kind 10003）はトップに直接並べる（2026-12-03 改訂：「未分類」の段をやめた）。
 */
sealed interface BookmarkLocation {
    /** トップ。フォルダがあれば「すべて」とフォルダの行、その下にフォルダに入れないブックマーク。 */
    data object Root : BookmarkLocation

    /** ブックマークした全部（B9）。 */
    data object All : BookmarkLocation

    data class Folder(val path: List<String>) : BookmarkLocation

    /** パンくずの段。 */
    val trail: List<BookmarkLocation>
        get() = when (this) {
            Root -> listOf(Root)
            All -> listOf(Root, this)
            is Folder -> listOf(Root) + path.indices.map { Folder(path.take(it + 1)) }
        }

    val label: String
        get() = when (this) {
            Root -> "トップ"
            All -> "すべて"
            is Folder -> path.last()
        }

    /** 1つ上。トップなら null。 */
    val parent: BookmarkLocation?
        get() = when (this) {
            Root -> null
            All -> Root
            is Folder -> if (path.size == 1) Root else Folder(path.dropLast(1))
        }
}

/** [location] に出す項目（子フォルダの中身は含めない）。新しく足した順。「すべて」の並びは呼び出し側で投稿の時刻順にする。 */
internal fun bookmarkRefsAt(lists: List<BookmarkList>, location: BookmarkLocation): List<BookmarkRef> = when (location) {
    BookmarkLocation.Root -> lists.firstOrNull { it.isDefault }?.itemsNewestFirst.orEmpty()
    BookmarkLocation.All -> allBookmarkRefs(lists)
    is BookmarkLocation.Folder -> bookmarkFolderTree(lists).find(location.path)?.itemsNewestFirst.orEmpty()
}

/**
 * [location] に並べる子フォルダ。トップでは最上位のフォルダ。
 * [includeEmpty] が false なら、項目の無いフォルダ（人のリストなど、投稿・記事以外だけを入れたもの）を出さない。
 */
internal fun bookmarkChildFolders(
    lists: List<BookmarkList>,
    location: BookmarkLocation,
    includeEmpty: Boolean = true,
): List<BookmarkFolderNode> {
    val children = when (location) {
        BookmarkLocation.Root -> bookmarkFolderTree(lists).children
        is BookmarkLocation.Folder -> bookmarkFolderTree(lists).find(location.path)?.children.orEmpty()
        BookmarkLocation.All -> emptyList()
    }
    return if (includeEmpty) children else children.filter { it.totalItemCount() > 0 }
}

/** フォルダの項目数（子孫を含む、重複なし）。 */
internal fun BookmarkFolderNode.totalItemCount(): Int =
    allLists.flatMap { it.itemsNewestFirst }.distinctBy { it.key }.size

/**
 * 一覧の表示で、外したブックマークをその場に残す（2026-12-03：外してもすぐ消さず、画面の更新で消す）。
 * [previous] は前に出していた並び。新しく入ったものは先頭に、前からあるもの（外したものを含む）は前の順のまま。
 */
internal fun retainRemovedBookmarks(previous: List<BookmarkRef>?, current: List<BookmarkRef>): List<BookmarkRef> {
    if (previous == null) return current
    val previousKeys = previous.map { it.key }.toSet()
    return (current.filter { it.key !in previousKeys } + previous).distinctBy { it.key }
}

/** 「すべて」の並び：投稿の新しい順。まだ読めていない項目は末尾に元の順で。 */
internal fun sortAllByCreatedAt(refs: List<BookmarkRef>, createdAtOf: (BookmarkRef) -> Long?): List<BookmarkRef> {
    val (known, unknown) = refs.partition { createdAtOf(it) != null }
    return known.sortedByDescending { createdAtOf(it) } + unknown
}

/**
 * 「すべて」に出す [visibleCount] 件。投稿の時刻は取るまで分からないので、[blockSize] 件ずつ区切って取り、その中で新しい順に並べる。
 * 前の区切りの並びは、続きを読んでも変わらない。
 */
internal fun visibleAllRefs(
    refs: List<BookmarkRef>,
    visibleCount: Int,
    blockSize: Int,
    createdAtOf: (BookmarkRef) -> Long?,
): List<BookmarkRef> =
    refs.take(allFetchCount(visibleCount, blockSize))
        .chunked(blockSize)
        .flatMap { sortAllByCreatedAt(it, createdAtOf) }
        .take(visibleCount)

/** 「すべて」で [visibleCount] 件を出すために取る件数（区切りの単位に切り上げる）。 */
internal fun allFetchCount(visibleCount: Int, blockSize: Int): Int = (visibleCount + blockSize - 1) / blockSize * blockSize

/** ほかの人の kind 10003 / 30003 を、公開の項目だけで読む（B14）。リストごとに最も新しい版。 */
internal fun publicBookmarkLists(events: List<NostrEvent>, pubkey: String): List<BookmarkList> =
    newestPerList(events.filter { it.pubkey == pubkey && (it.kind == KIND_BOOKMARKS || it.kind == KIND_BOOKMARK_SETS) })
        .map { parseBookmarkList(it, privatePlaintext = null) }
        .filterNot { it.isDeletedFolder }

/** 「フォロー中」の1行（B15）。 */
data class UserBookmarkSummary(
    val pubkey: String,
    val folderCount: Int,
    val itemCount: Int,
    val updatedAt: Long,
)

/**
 * フォロー中の人の一覧。公開の項目が1件も無い人と、ミュート中の人は出さない。最終更新の新しい順。
 * [events] は複数の人の kind 10003 / 30003 が混ざっていてよい。
 */
internal fun followedBookmarkSummaries(
    events: List<NostrEvent>,
    follows: Set<String>,
    muted: Set<String>,
): List<UserBookmarkSummary> =
    events.filter { it.pubkey in follows && it.pubkey !in muted }
        .groupBy { it.pubkey }
        .mapNotNull { (pubkey, own) ->
            val lists = publicBookmarkLists(own, pubkey).filter { it.publicItems.isNotEmpty() }
            if (lists.isEmpty()) return@mapNotNull null
            UserBookmarkSummary(
                pubkey = pubkey,
                folderCount = lists.count { !it.isDefault },
                itemCount = lists.flatMap { it.publicItems }.distinctBy { it.key }.size,
                updatedAt = lists.maxOf { it.createdAt },
            )
        }
        .sortedWith(compareByDescending<UserBookmarkSummary> { it.updatedAt }.thenBy { it.pubkey })
