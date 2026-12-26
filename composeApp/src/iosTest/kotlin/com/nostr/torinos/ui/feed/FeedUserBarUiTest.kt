package com.nostr.torinos.ui.feed

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.components.NoteTimeline
import com.nostr.torinos.ui.theme.NostrTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import platform.Foundation.NSData
import platform.Foundation.NSProcessInfo
import platform.Foundation.create
import platform.Foundation.writeToFile

/** ユーザーの列の操作（docs/feed-user-bar-design.md U5〜U8・U15）。 */
@OptIn(ExperimentalTestApi::class)
class FeedUserBarUiTest {
    private val names = listOf("Aki", "Ben", "Cho", "Dan", "Emi", "Fay", "Gen", "Hal")
    private val keys = names.indices.map { it.toString().repeat(64) }
    private val profiles = keys.zip(names).associate { (key, name) -> key to NostrProfile(name = name) }

    private class Calls {
        val people = mutableListOf<String>()
        val favorites = mutableListOf<Pair<String, Boolean>>()
        val pins = mutableListOf<Pair<String, Boolean>>()
        var star = 0
        var hidden = 0
        var edits = 0
    }

    private fun bar(filter: () -> FollowingFilter, calls: Calls, favoritesOnly: List<String>? = null): @androidx.compose.runtime.Composable () -> Unit = {
        NostrTheme {
            FeedUserBar(
                order = FeedUserBarOrder(keys.take(2), keys.drop(2)),
                onRecentReorder = { _, _ -> },
                shownRecent = keys.drop(2),
                profiles = profiles,
                filter = filter(),
                favorites = setOf(keys[0], keys[2]),
                favoritesOnly = favoritesOnly,
                unread = setOf(keys[1], keys[2]),
                onSelectFavorites = { calls.star++ },
                onSelectPerson = { calls.people += it },
                onSetFavorite = { key, value -> calls.favorites += key to value },
                onSetPinned = { key, value -> calls.pins += key to value },
                onOpenProfile = {},
                onEditFavorites = { calls.edits++ },
                onReorderFavorites = {},
                onReorderPinned = {},
                onHide = { calls.hidden++ },
                modifier = Modifier.size(390.dp, FeedUserBarHeight),
            )
        }
    }

    @Test
    fun tapSelectsAndLongPressOpensTheMenu() = runComposeUiTest {
        val calls = Calls()
        var filter by mutableStateOf<FollowingFilter>(FollowingFilter.All)
        setContent(bar({ filter }, calls))
        saveImage("all")
        onNodeWithContentDescription("お気に入りを追加").assertDoesNotExist()

        onNodeWithContentDescription("Choの投稿").performClick()
        onNodeWithContentDescription("お気に入りユーザーの投稿").performClick()
        assertEquals(listOf(keys[2]), calls.people)
        assertEquals(1, calls.star)

        filter = FollowingFilter.Person(keys[2])
        onNodeWithContentDescription("Choの投稿").assertIsSelected()
        saveImage("person")

        onNodeWithContentDescription("Danの投稿").performTouchInput { longClick() }
        onNodeWithText("お気に入りに追加").performClick()
        onNodeWithContentDescription("Akiの投稿").performTouchInput { longClick() }
        onNodeWithText("固定を外す").performClick()
        onNodeWithContentDescription("お気に入りユーザーの投稿").performTouchInput { longClick() }
        onNodeWithText("列を隠す").performClick()

        assertEquals(listOf(keys[3] to true), calls.favorites)
        assertEquals(listOf(keys[0] to false), calls.pins)
        assertEquals(1, calls.hidden)
        // 長押しで絞り込みは動かない。
        assertEquals(listOf(keys[2]), calls.people)
        assertEquals(1, calls.star)
    }

    @Test
    fun editorTogglesFavoriteAndPinSeparately() = runComposeUiTest {
        val calls = Calls()
        setContent {
            NostrTheme {
                FavoriteUserList(
                    shown = keys.take(4),
                    profiles = profiles,
                    favorites = setOf(keys[0]),
                    pinned = setOf(keys[1]),
                    emptyText = "",
                    onSetFavorite = { key, value -> calls.favorites += key to value },
                    onSetPinned = { key, value -> calls.pins += key to value },
                )
            }
        }
        saveImage("editor")
        onNodeWithContentDescription("Akiをお気に入りから外す").performClick()
        onNodeWithContentDescription("Akiを列に固定").performClick()
        onNodeWithContentDescription("Benの固定を外す").performClick()

        assertEquals(listOf(keys[0] to false), calls.favorites)
        assertEquals(listOf(keys[0] to true, keys[1] to false), calls.pins)
    }

    @Test
    fun favoritesModeShowsOnlyFavoritesInTheirOrder() = runComposeUiTest {
        val calls = Calls()
        setContent(bar({ FollowingFilter.Favorites(fromMenu = false) }, calls, favoritesOnly = listOf(keys[2], keys[0])))
        saveImage("favorites")
        onNodeWithContentDescription("お気に入りユーザーの投稿").assertIsSelected()
        onNodeWithContentDescription("Benの投稿").assertDoesNotExist()
        val cho = onNodeWithContentDescription("Choの投稿").fetchSemanticsNode().positionInRoot.x
        val aki = onNodeWithContentDescription("Akiの投稿").fetchSemanticsNode().positionInRoot.x
        val add = onNodeWithContentDescription("お気に入りを追加")
        assertEquals(true, cho < aki && aki < add.fetchSemanticsNode().positionInRoot.x)
        add.performClick()
        assertEquals(1, calls.edits)
    }

    @Test
    fun reorderButtonAsksOnlyWhenBothCanBeReordered() = runComposeUiTest {
        val opened = mutableListOf<String>()
        var hasPinned by mutableStateOf(false)
        setContent {
            NostrTheme {
                ReorderButton({ opened += "favorites" }, { opened += "pinned"; Unit }.takeIf { hasPinned })
            }
        }
        onNodeWithContentDescription("並べ替え").performClick()
        assertEquals(listOf("favorites"), opened)

        hasPinned = true
        onNodeWithContentDescription("並べ替え").performClick()
        assertEquals(listOf("favorites"), opened)
        onNodeWithText("固定の並べ替え").performClick()
        assertEquals(listOf("favorites", "pinned"), opened)
    }

    @Test
    fun draggingTheHandleReordersOnce() = runComposeUiTest {
        val results = mutableListOf<List<String>>()
        var users by mutableStateOf(keys.take(4))
        setContent {
            NostrTheme {
                androidx.compose.foundation.layout.Box(Modifier.size(390.dp, 300.dp).testTag("list")) {
                    ReorderUserList(users, profiles, onReorder = { results += it; users = it })
                }
            }
        }
        val row = with(density) { 56.dp.toPx() }
        // 取っ手の外を動かしても並べ替えない。
        onNodeWithTag("list").performTouchInput { swipe(Offset(100f, row / 2), Offset(100f, row * 2.5f), 300) }
        assertEquals(0, results.size)
        // 1番目を3番目へ。
        onNodeWithTag("list").performTouchInput {
            swipe(Offset(width - 30f, row / 2), Offset(width - 30f, row * 2.6f), 300)
        }
        waitForIdle()
        assertEquals(listOf(listOf(keys[1], keys[2], keys[0], keys[3])), results)
        saveImage("reorder")
    }

    @Test
    fun timelineKeepsItsPositionAfterBeingHidden() = runComposeUiTest {
        val listState = LazyListState()
        var shown by mutableStateOf(true)
        val state = FeedViewModel.UiState(
            events = (0 until 40).map {
                NostrEvent(it.toString().padStart(64, '0'), "a".repeat(64), 10_000L - it, 1, emptyList(), "note $it", "")
            },
            isInitialLoad = false,
            initialFeedState = FeedViewModel.InitialFeedState.ContentReady,
        )
        setContent {
            if (shown) {
                NoteTimeline(
                    state = state, ownPubkey = null, onUserClick = {}, onLoadMore = {},
                    onLike = { _, _ -> }, onUnlike = {}, onEmojiReact = { _, _, _ -> }, onEmojiUnreact = { _, _ -> },
                    onDelete = {}, onRepost = {}, onUnrepost = {}, onReport = { _, _, _ -> },
                    modifier = Modifier.size(390.dp, 700.dp), listState = listState,
                )
            }
        }
        runOnIdle { kotlinx.coroutines.runBlocking { listState.scrollToItem(20) } }
        shown = false
        waitForIdle()
        shown = true
        waitForIdle()

        assertEquals(20, listState.firstVisibleItemIndex)
    }

    /** 先頭で届いた新着は上に隠れるので、ボタンで知らせる。隠れていなければ数を消してもらう。 */
    @Test
    fun postArrivingAtTopShowsTheButton() = runComposeUiTest {
        fun post(i: Int) = NostrEvent(i.toString().padStart(64, '0'), keys[i % 4], 10_000L + i, 1, emptyList(), "note $i", "")
        val listState = LazyListState()
        val reports = mutableListOf<Boolean>()
        var state by mutableStateOf(
            FeedViewModel.UiState(
                events = (20 downTo 1).map(::post), profiles = profiles, isInitialLoad = false,
                initialFeedState = FeedViewModel.InitialFeedState.ContentReady,
            ),
        )
        setContent {
            NostrTheme {
                NoteTimeline(
                    state = state, ownPubkey = null, onUserClick = {}, onLoadMore = {},
                    onLike = { _, _ -> }, onUnlike = {}, onEmojiReact = { _, _, _ -> }, onEmojiUnreact = { _, _ -> },
                    onDelete = {}, onRepost = {}, onUnrepost = {}, onReport = { _, _, _ -> },
                    modifier = Modifier.size(390.dp, 700.dp), listState = listState,
                    onAtTopChanged = {
                        reports += it
                        if (it) state = state.copy(newPostCount = 0)
                    },
                )
            }
        }
        waitForIdle()
        state = state.copy(
            events = listOf(post(22), post(21)) + state.events,
            newPostCount = 2,
        )
        waitForIdle()
        mainClock.advanceTimeBy(1_000)

        assertEquals(2, listState.firstVisibleItemIndex)
        onNodeWithText("新しい投稿 2件").assertExists()
        saveImage("newposts")
        onNodeWithText("新しい投稿 2件").performClick()
        waitForIdle()
        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals(0, state.newPostCount)

        // 一覧が動かず、先頭が見えたままなら、もう一度知らせて数を消す。
        reports.clear()
        state = state.copy(newPostCount = 1)
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(listOf(true), reports)
        assertEquals(0, state.newPostCount)
    }

    /** 見た目の確認用。環境変数 FEED_USER_BAR_SHOTS に置き場所を渡したときだけ書き出す。 */
    @OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
    private fun androidx.compose.ui.test.ComposeUiTest.saveImage(name: String) {
        val dir = NSProcessInfo.processInfo.environment["FEED_USER_BAR_SHOTS"] as? String ?: return
        val bytes = Image.makeFromBitmap(onRoot().captureToImage().asSkiaBitmap())
            .encodeToData(EncodedImageFormat.PNG)!!.bytes
        bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
            .writeToFile("$dir/$name.png", atomically = true)
    }
}
