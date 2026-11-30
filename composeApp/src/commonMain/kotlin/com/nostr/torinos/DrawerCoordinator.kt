package com.nostr.torinos

import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nostr.torinos.ui.components.CustomEmojiOpenRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal sealed interface ProfileDrawerDestination {
    val stateKey: String

    data class Profile(val pubkey: String) : ProfileDrawerDestination {
        override val stateKey: String = "profile-$pubkey"
    }

    data class Following(val pubkey: String) : ProfileDrawerDestination {
        override val stateKey: String = "following-$pubkey"
    }

    data class Followers(val pubkey: String) : ProfileDrawerDestination {
        override val stateKey: String = "followers-$pubkey"
    }

    data class CustomEmoji(val request: CustomEmojiOpenRequest) : ProfileDrawerDestination {
        override val stateKey: String = "emoji-${request.shortcode}-${request.imageUrl}-${request.setAddress?.value.orEmpty()}"
    }

    data class Thread(
        val eventId: String,
        val initialTab: String = "auto",
        val channelId: String? = null,
    ) : ProfileDrawerDestination {
        override val stateKey: String = "thread-$eventId-${channelId.orEmpty()}-$initialTab"
    }

    /** ドロワーの中の投稿から開いた記事。戻るで元の投稿に戻れるよう、中央の画面ではなくドロワーに積む。 */
    data class Article(val pubkey: String, val identifier: String) : ProfileDrawerDestination {
        override val stateKey: String = "article-$pubkey-$identifier"
    }
}

/** ドロワーを開いているときに、システムの戻るで閉じる・戻る対象。 */
internal enum class DrawerBackTarget { Notifications, Profile }

/** 両方開いている場合は、手前に重なる通知を先に閉じる。どちらも開いていなければ戻るは画面側に任せる。 */
internal fun drawerBackTarget(notificationsOpen: Boolean, profileOpen: Boolean): DrawerBackTarget? = when {
    notificationsOpen -> DrawerBackTarget.Notifications
    profileOpen -> DrawerBackTarget.Profile
    else -> null
}

/** プロフィール／通知ドロワー間の排他的な遷移を管理する。 */
internal class DrawerCoordinator(
    val notificationsState: DrawerState,
    val profileState: DrawerState,
    private val scope: CoroutineScope,
) {
    var profileDestination by mutableStateOf<ProfileDrawerDestination?>(null)
        private set
    var isProfileContentReady by mutableStateOf(false)
        private set
    var notificationsScrollToTopRequest by mutableStateOf(0)
        private set
    var profileNavigationSessionId by mutableStateOf(0)
        private set

    /** PCブラウザの横長画面で、プロフィールをドロワーではなく左パネルに固定表示している。 */
    var isProfileDocked by mutableStateOf(false)
        private set

    private var hasProfileOpened = false
    private val profileHistory = mutableListOf<ProfileDrawerDestination>()
    private val transitionMutex = Mutex()

    fun openProfile(pubkey: String) {
        scope.launch {
            transitionMutex.withLock {
                val currentDestination = profileDestination
                val isProfileActive = currentDestination != null &&
                    (isProfileDocked ||
                        profileState.currentValue == DrawerValue.Open ||
                        profileState.targetValue == DrawerValue.Open)
                if (
                    currentDestination == ProfileDrawerDestination.Profile(pubkey) &&
                    isProfileActive
                ) {
                    // 開くアニメーションが中断されていても、同じプロフィールの再要求で
                    // ローディング表示に留まらないよう内容を表示可能に戻す。
                    isProfileContentReady = true
                    return@withLock
                }

                if (isProfileActive) {
                    profileHistory.add(checkNotNull(currentDestination))
                    profileDestination = ProfileDrawerDestination.Profile(pubkey)
                    isProfileContentReady = true
                    return@withLock
                }

                profileHistory.clear()
                // 前回開いた記録が残っていると、前回の「閉じ切った」通知が遅れて処理されたときに
                // ここで開き直したプロフィールまで消され、中身のないドロワーが開いてしまう。
                hasProfileOpened = false
                if (isProfileDocked) {
                    // 左パネルは中央の画面と同時に見えるので、通知ドロワーも閉じない。
                    profileDestination = ProfileDrawerDestination.Profile(pubkey)
                    profileNavigationSessionId++
                    isProfileContentReady = true
                    return@withLock
                }
                isProfileContentReady = false
                notificationsState.close()
                profileState.close()
                profileDestination = ProfileDrawerDestination.Profile(pubkey)
                profileNavigationSessionId++
                // DrawerState.open() はアニメーション完了まで suspend し、ジェスチャー等で
                // 中断され得るため、内容の表示開始をその完了に依存させない。
                isProfileContentReady = true
                profileState.open()
            }
        }
    }

    fun openFollowing(pubkey: String) {
        openFollowList(
            source = ProfileDrawerDestination.Profile(pubkey),
            destination = ProfileDrawerDestination.Following(pubkey),
        )
    }

    fun openFollowers(pubkey: String) {
        openFollowList(
            source = ProfileDrawerDestination.Profile(pubkey),
            destination = ProfileDrawerDestination.Followers(pubkey),
        )
    }

    private fun openFollowList(
        source: ProfileDrawerDestination.Profile,
        destination: ProfileDrawerDestination,
    ) {
        scope.launch {
            transitionMutex.withLock {
                if (profileDestination != source) return@withLock
                profileHistory.add(source)
                profileDestination = destination
                isProfileContentReady = true
            }
        }
    }

    fun openThread(
        source: ProfileDrawerDestination,
        eventId: String,
        initialTab: String = "auto",
        channelId: String? = null,
    ) {
        scope.launch {
            transitionMutex.withLock {
                if (profileDestination != source) return@withLock
                profileHistory.add(source)
                profileDestination = ProfileDrawerDestination.Thread(
                    eventId = eventId,
                    initialTab = initialTab,
                    channelId = channelId,
                )
                isProfileContentReady = true
            }
        }
    }

    fun openCustomEmoji(source: ProfileDrawerDestination, request: CustomEmojiOpenRequest) {
        scope.launch {
            transitionMutex.withLock {
                if (profileDestination != source) return@withLock
                val destination = ProfileDrawerDestination.CustomEmoji(request)
                if (destination == source) return@withLock
                profileHistory.add(source)
                profileDestination = destination
                isProfileContentReady = true
            }
        }
    }

    fun openArticle(source: ProfileDrawerDestination, pubkey: String, identifier: String) {
        scope.launch {
            transitionMutex.withLock {
                if (profileDestination != source) return@withLock
                val destination = ProfileDrawerDestination.Article(pubkey, identifier)
                if (destination == source) return@withLock
                profileHistory.add(source)
                profileDestination = destination
                isProfileContentReady = true
            }
        }
    }

    fun navigateBackOrCloseProfile() {
        scope.launch {
            transitionMutex.withLock {
                if (profileHistory.isNotEmpty()) {
                    profileDestination = profileHistory.removeAt(profileHistory.lastIndex)
                    isProfileContentReady = true
                } else if (isProfileDocked) {
                    clearProfile()
                } else {
                    profileState.close()
                }
            }
        }
    }

    /** 開いている（開きかけを含む）ドロワーがシステムの戻るを受けるか。左パネルに固定したプロフィールは受けない。 */
    val systemBackTarget: DrawerBackTarget?
        get() = drawerBackTarget(
            notificationsOpen = notificationsState.isOpenOrOpening,
            profileOpen = !isProfileDocked && profileState.isOpenOrOpening,
        )

    /** システムの戻る。プロフィールは中の履歴を1つ戻り、履歴がなければ閉じる。 */
    fun handleSystemBack() {
        when (systemBackTarget) {
            DrawerBackTarget.Notifications -> scope.launch { notificationsState.close() }
            DrawerBackTarget.Profile -> navigateBackOrCloseProfile()
            null -> Unit
        }
    }

    fun openNotifications() {
        scope.launch {
            transitionMutex.withLock {
                if (!isProfileDocked) profileState.close()
                notificationsState.open()
            }
        }
    }

    fun closeProfileAndThen(action: () -> Unit) {
        scope.launch {
            transitionMutex.withLock {
                // 左パネルは中央の操作の邪魔にならないので、開いたまま操作を続ける。
                if (!isProfileDocked) profileState.close()
                action()
            }
        }
    }

    /** 中央の画面で開く操作の前に、中央を覆うドロワーをすべて閉じる。左パネルのプロフィールは覆わないので残す。 */
    fun closeDrawersAndThen(action: () -> Unit) {
        scope.launch {
            transitionMutex.withLock {
                notificationsState.close()
                if (!isProfileDocked) profileState.close()
                action()
            }
        }
    }

    fun onProfileStateChanged() {
        scope.launch {
            transitionMutex.withLock {
                when {
                    profileState.currentValue == DrawerValue.Open && profileDestination == null -> {
                        // 表示先のないドロワーは白い画面になるだけなので閉じる。
                        if (!isProfileDocked) profileState.close()
                    }
                    profileState.currentValue == DrawerValue.Open -> hasProfileOpened = true
                    profileState.currentValue == DrawerValue.Closed &&
                        profileState.targetValue == DrawerValue.Closed &&
                        hasProfileOpened -> {
                        hasProfileOpened = false
                        clearProfile()
                    }
                }
            }
        }
    }

    /**
     * 左パネルへの固定表示を切り替える。表示中のプロフィールと履歴は引き継ぎ、
     * 固定表示に入るときはドロワーを閉じ、外れるときはドロワーとして開き直す。
     */
    fun updateProfileDocking(docked: Boolean) {
        scope.launch {
            transitionMutex.withLock {
                if (isProfileDocked == docked) return@withLock
                isProfileDocked = docked
                if (docked) {
                    // ドロワーを閉じても onProfileStateChanged で表示先を消さない。
                    hasProfileOpened = false
                    profileState.snapTo(DrawerValue.Closed)
                } else if (profileDestination != null) {
                    isProfileContentReady = true
                    profileState.open()
                }
            }
        }
    }

    private fun clearProfile() {
        isProfileContentReady = false
        profileDestination = null
        profileHistory.clear()
    }

    fun onNotificationsOpened() {
        notificationsScrollToTopRequest++
    }
}

@Composable
internal fun rememberDrawerCoordinator(scope: CoroutineScope): DrawerCoordinator {
    val notificationsState = rememberDrawerState(DrawerValue.Closed)
    val profileState = rememberDrawerState(DrawerValue.Closed)
    return remember(notificationsState, profileState, scope) {
        DrawerCoordinator(notificationsState, profileState, scope)
    }
}

private val DrawerState.isOpenOrOpening: Boolean
    get() = currentValue == DrawerValue.Open || targetValue == DrawerValue.Open
