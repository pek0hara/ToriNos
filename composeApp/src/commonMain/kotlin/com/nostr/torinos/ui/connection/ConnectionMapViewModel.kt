package com.nostr.torinos.ui.connection

import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.interaction.NostrInteractionSource
import com.nostr.torinos.interaction.loadInteractionsAmong
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.search.SearchConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Clock

/**
 * つながりマップ1つ分（docs/connection-map-design.md C14）。マップのルートが持ち、戻るでルートを外すと捨てる。
 * プロフィールのドロワーを上に重ねても、別の画面を上に積んでも、図・配置・拡大と位置は残る。
 */
internal class ConnectionMapViewModel(
    val root: String,
    accountSession: AccountSession?,
) : ViewModel() {
    private val linkSource = NostrInteractionSource()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val controller = ConnectionMapController(
        root = root,
        scope = scope,
        // その人が出した直近500件から数える置き場（docs/connection-map-design.md C17）。
        observe = InteractionStatsStore.connections::observe,
        request = { InteractionStatsStore.connections.request(it) },
        muted = accountSession?.muteStore?.mutedPubkeys ?: MutableStateFlow(emptySet()),
        searchUsers = { query ->
            val config = SearchConfig()
            ProfileRepository.searchProfiles(query, config.searchRelayUrl, config.userSearchLimit).map { it.first }
        },
        // Bot はプロフィールの `bot` で見分ける（C2）。来ない人は待ちすぎず、Bot ではないとみなす。
        findBots = { pubkeys ->
            ProfileRepository.awaitProfiles(
                pubkeys = pubkeys.toSet(),
                policy = ProfileFetchPolicy.CacheFirst(BOT_PROFILE_MAX_AGE_MS),
                timeoutMillis = BOT_PROFILE_TIMEOUT_MS,
            ).filterValues { it.bot }.keys
        },
        // 開いた時点で知人どうしの仲が見えるように、5人の間の分だけを1回で取る（C23）。
        fetchLinks = { people ->
            linkSource.loadInteractionsAmong(people, Clock.System.now().epochSeconds - InteractionStatsStore.LOOKBACK_SECONDS)
        },
    )
    val layout = ConnectionLayout()

    /** 拡大と位置（位置は px）。画面を離れて戻ったときに続きから見せる。 */
    var zoom: Float = 1f
    var pan: Offset = Offset.Zero

    /** 図全体が収まるように合わせ続けるか（C18）。指で動かしたら false。 */
    var autoFit: Boolean = true

    /** 最後に合わせたときの点の並び。戻ってきたとき、図が変わっていなければ合わせ直さない。 */
    var fittedNodes: List<String>? = null

    override fun onCleared() {
        scope.cancel()
    }
}

private const val BOT_PROFILE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L
private const val BOT_PROFILE_TIMEOUT_MS = 3_000L
