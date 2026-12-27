package com.nostr.torinos.yo

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.crypto.isValidEvent
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Yo を送る操作の状態。 */
sealed interface YoSendState {
    /** 押したが、まだ送っていない（取り消せる）。 */
    data object Waiting : YoSendState
    data object Sending : YoSendState
    data object Sent : YoSendState
    data class Failed(val message: String) : YoSendState
}

/** 相手の最新の kind 0 を取り直してから、自分の書き込みリレーと渡されたリレーに送る。 */
internal fun defaultYoSender(signer: AccountSigner) = YoSender(
    signer = signer,
    fetchLatestProfile = { pubkey ->
        ProfileRepository.awaitFresh(pubkey, maxAgeMillis = YO_PROFILE_MAX_AGE_MS)
        ProfileRepository.latestEvent(pubkey)?.takeIf { withContext(Dispatchers.Default) { isValidEvent(it) } }
    },
    relayHint = NostrRepository::observedEventRelay,
    publish = { event, extraRelays ->
        NostrRepository.publishToRelaysUntilFirstSuccess(event, RelayStore.writableRelayUrlsSnapshot() + extraRelays)
    },
)

private const val YO_PROFILE_MAX_AGE_MS = 60_000L

/** 押してから実際に送るまでの、取り消せる時間。 */
internal const val YO_UNDO_WINDOW_MS = 4_000L

/**
 * 押してから [windowMillis] 待って Yo を送る。待っている間なら [cancel] で何も送らずにやめられる。
 * 送り始めたら取り消せない。状態は相手ごとに [onState] で知らせ、取り消したときは null にする。
 */
class PendingYoSends(
    private val scope: CoroutineScope,
    private val send: suspend (recipient: String, extraRelays: Set<String>) -> Result<NostrEvent>,
    private val windowMillis: Long = YO_UNDO_WINDOW_MS,
    private val onState: (recipient: String, state: YoSendState?) -> Unit,
) {
    private val waiting = mutableMapOf<String, Job>()
    private val sending = mutableSetOf<String>()

    fun start(recipient: String, extraRelays: Set<String> = emptySet()) {
        if (recipient in waiting || recipient in sending) return
        onState(recipient, YoSendState.Waiting)
        waiting[recipient] = scope.launch {
            delay(windowMillis)
            waiting.remove(recipient)
            sending += recipient
            onState(recipient, YoSendState.Sending)
            try {
                val result = send(recipient, extraRelays)
                onState(
                    recipient,
                    result.fold(
                        onSuccess = { YoSendState.Sent },
                        onFailure = { YoSendState.Failed(it.message ?: "Yo を送れませんでした") },
                    ),
                )
            } finally {
                sending -= recipient
            }
        }
    }

    /** 待っている間だけ取り消せる。取り消せたら true。 */
    fun cancel(recipient: String): Boolean {
        val job = waiting.remove(recipient) ?: return false
        job.cancel()
        onState(recipient, null)
        return true
    }
}
