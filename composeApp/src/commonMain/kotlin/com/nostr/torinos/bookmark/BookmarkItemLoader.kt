package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.EventByIdFetcher
import com.nostr.torinos.network.EventByIdResult
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.TargetLoadState
import com.nostr.torinos.ui.article.fetchArticleEventPage
import com.nostr.torinos.util.TraceStopwatch
import com.nostr.torinos.util.bookmarkTraceLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 1つの項目の読み込みの状態（docs/bookmark-design.md「項目の読み込み」・B10）。 */
sealed interface BookmarkItemState {
    data object Loading : BookmarkItemState
    data class Loaded(val event: NostrEvent) : BookmarkItemState

    /** 全部のリレーが答え、どこにも無かった。 */
    data object Missing : BookmarkItemState

    /** 答えのそろわないリレーがあった。無いとは決めない。 */
    data object Failed : BookmarkItemState
}

/** 投稿を id でまとめて取る。[relays] が null なら自分のリレー、あればそのリレーに聞く。 */
internal fun interface NoteByIdFetcher {
    suspend fun fetch(ids: Set<String>, relays: Set<String>?, onEvent: (NostrEvent) -> Unit): EventByIdResult
}

internal val RelayNoteByIdFetcher = NoteByIdFetcher { ids, relays, onEvent ->
    val fetcher = EventByIdFetcher()
    if (relays == null) fetcher.fetch(ids, onEvent) else fetcher.fetch(ids, RelayTarget.Explicit(relays), onEvent)
}

/** 記事を座標でまとめて取る。[onEvent] で届いたものを渡し、全部のリレーが答えたかを返す。 */
internal fun interface ArticleByAddressFetcher {
    suspend fun fetch(addresses: List<BookmarkRef.Address>, onEvent: (NostrEvent) -> Unit): Boolean
}

internal val RelayArticleByAddressFetcher = ArticleByAddressFetcher { addresses, onEvent ->
    val page = fetchArticleEventPage(
        NostrFilter(
            kinds = listOf(KIND_LONG_FORM),
            authors = addresses.map { it.pubkey }.distinct(),
            dTags = addresses.map { it.identifier }.distinct(),
        ),
    )
    page.events.forEach(onEvent)
    page.allAnswered
}

/**
 * ブックマークの項目（投稿・記事）を、表示する分だけまとめて取る。
 * 取れたもの・無いと確かめたものは取り直さない。[retryFailed] で答えのそろわなかった分だけ取り直す。
 *
 * 投稿は、まず自分のリレーに聞き、無かったものをタグのリレーヒントとブックマークの持ち主の書き込みリレー
 * （[extraRelays]）に聞き直す。古い投稿やほかの人のブックマークは、自分のリレーに無いことが多いため。
 * どちらの問い合わせでも全部のリレーが「無い」と答えたときだけ、無い（Missing）とする。
 */
internal class BookmarkItemLoader(
    private val fetchNotes: NoteByIdFetcher = RelayNoteByIdFetcher,
    private val fetchArticles: ArticleByAddressFetcher = RelayArticleByAddressFetcher,
    private val extraRelays: suspend () -> Set<String> = { emptySet() },
) {
    private val _states = MutableStateFlow<Map<String, BookmarkItemState>>(emptyMap())
    val states: StateFlow<Map<String, BookmarkItemState>> = _states.asStateFlow()

    /** 手元にあるもの（キャッシュなど）を先に入れる。 */
    fun prefill(events: Map<String, NostrEvent>) {
        if (events.isEmpty()) return
        _states.update { current ->
            current + events.filterKeys { current[it] !is BookmarkItemState.Loaded }.mapValues { BookmarkItemState.Loaded(it.value) }
        }
    }

    suspend fun load(refs: List<BookmarkRef>) {
        val wanted = claim(refs) ?: return
        val notes = wanted.filterIsInstance<BookmarkRef.Note>()
        val articles = wanted.filterIsInstance<BookmarkRef.Address>()
        if (notes.isNotEmpty()) loadNotes(notes)
        if (articles.isNotEmpty()) loadArticles(articles)
    }

    suspend fun retryFailed(refs: List<BookmarkRef>) {
        _states.update { current -> current - refs.filter { current[it.key] == BookmarkItemState.Failed }.map { it.key }.toSet() }
        load(refs)
    }

    /** まだ状態の無い項目を読み込み中にして返す。無ければ null。 */
    private fun claim(refs: List<BookmarkRef>): List<BookmarkRef>? {
        var claimed: List<BookmarkRef> = emptyList()
        _states.update { current ->
            claimed = refs.filter { it.key !in current }.distinctBy { it.key }
            current + claimed.associate { it.key to BookmarkItemState.Loading }
        }
        return claimed.takeIf { it.isNotEmpty() }
    }

    private suspend fun loadNotes(notes: List<BookmarkRef.Note>) {
        val ids = notes.map { it.id }.toSet()
        try {
            val firstWatch = TraceStopwatch()
            val first = fetchNotes.fetch(ids, null) { event -> if (event.id in ids) setLoaded(event.id, event) }
            val firstConfirmed = first.missingState is TargetLoadState.NotFoundInQueriedRelays
            val remaining = notes.filter { _states.value[it.id] == BookmarkItemState.Loading }
            bookmarkTraceLog {
                "items.notes own-relays ms=${firstWatch.ms} requested=${ids.size} found=${ids.size - remaining.size} " +
                    "missingState=${first.missingState::class.simpleName}"
            }
            if (remaining.isEmpty()) return
            val hints = remaining.mapNotNull { it.tag.getOrNull(2) }.filter(::isRelayUrl).toSet() + extraRelays()
            if (hints.isEmpty()) {
                finishUnresolved(ids, confirmedMissing = firstConfirmed)
                return
            }
            val remainingIds = remaining.map { it.id }.toSet()
            val secondWatch = TraceStopwatch()
            val second = fetchNotes.fetch(remainingIds, hints) { event -> if (event.id in remainingIds) setLoaded(event.id, event) }
            bookmarkTraceLog {
                "items.notes hint-relays ms=${secondWatch.ms} relays=${hints.size} requested=${remainingIds.size} " +
                    "found=${remainingIds.count { _states.value[it] is BookmarkItemState.Loaded }} missingState=${second.missingState::class.simpleName}"
            }
            finishUnresolved(ids, confirmedMissing = firstConfirmed && second.missingState is TargetLoadState.NotFoundInQueriedRelays)
        } catch (error: Throwable) {
            finishUnresolved(ids, confirmedMissing = false)
            throw error
        }
    }

    private suspend fun loadArticles(articles: List<BookmarkRef.Address>) {
        val keys = articles.map { it.key }.toSet()
        val newest = mutableMapOf<String, NostrEvent>()
        val watch = TraceStopwatch()
        val answeredAll = try {
            fetchArticles.fetch(articles) { event ->
                val d = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1) ?: return@fetch
                val key = "$KIND_LONG_FORM:${event.pubkey}:$d"
                if (key !in keys) return@fetch
                val current = newest[key]
                if (current == null || event.createdAt > current.createdAt) {
                    newest[key] = event
                    setLoaded(key, event)
                }
            }
        } catch (error: Throwable) {
            finishUnresolved(keys, confirmedMissing = false)
            throw error
        }
        bookmarkTraceLog { "items.articles ms=${watch.ms} requested=${keys.size} found=${newest.size} answeredAll=$answeredAll" }
        finishUnresolved(keys, confirmedMissing = answeredAll)
    }

    private fun setLoaded(key: String, event: NostrEvent) {
        _states.update { it + (key to BookmarkItemState.Loaded(event)) }
    }

    private fun finishUnresolved(keys: Set<String>, confirmedMissing: Boolean) {
        val state = if (confirmedMissing) BookmarkItemState.Missing else BookmarkItemState.Failed
        _states.update { current ->
            current + keys.filter { current[it] == BookmarkItemState.Loading }.associateWith { state }
        }
    }
}

private fun isRelayUrl(value: String): Boolean = value.startsWith("wss://") || value.startsWith("ws://")
