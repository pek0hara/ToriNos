package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.RelayMessage
import com.nostr.torinos.model.buildAuthMessage
import com.nostr.torinos.model.buildCloseMessage
import com.nostr.torinos.model.buildCountMessage
import com.nostr.torinos.model.parseRelayMessage
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.logException
import com.nostr.torinos.util.networkTraceLog
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.StartupTrace
import com.nostr.torinos.util.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

enum class RelayConnectionState {
    Connecting,
    Connected,
    Disconnected,
}

class NostrRelay(
    val url: String,
    private val client: HttpClient,
) {
    private val _messages = MutableSharedFlow<RelayMessage>(extraBufferCapacity = 256)
    val messages: SharedFlow<RelayMessage> = _messages.asSharedFlow()

    // 接続完了を後続の購読側が取り逃がすと、REQ 再送が走らずデータ取得が始まらない。
    // 値は接続ごとに一意な世代。購読側は REQ/CLOSE をこの世代付きで送る（[sendControl]）。
    private val _connected = MutableSharedFlow<Long>(replay = 1, extraBufferCapacity = 1)
    val connected: SharedFlow<Long> = _connected.asSharedFlow()

    private val _connectionState = MutableStateFlow(RelayConnectionState.Disconnected)
    val connectionState: StateFlow<RelayConnectionState> = _connectionState.asStateFlow()

    private val healthTracker = RelayConnectionHealth(nowMillis = { Clock.System.now().toEpochMilliseconds() })
    /** 接続できない（つながる前に失敗し、次の再試行を待っている）か。 */
    internal val health: StateFlow<RelayHealth> = healthTracker.state

    // 送信待ち。EVENT は切断中も保持して再接続後に送る。REQ/CLOSE は接続中の世代のものだけを持つ（[RelayOutbox]）。
    private val outbox = RelayOutbox()
    private val outboxLock = SynchronousLock()
    private val okWaiters = mutableMapOf<String, MutableList<CompletableDeferred<RelayMessage.Ok>>>()
    private val okWaitersMutex = Mutex()
    private val countWaiters = mutableMapOf<String, CompletableDeferred<Long?>>()
    private val countWaitersLock = SynchronousLock()
    private val sendSignal = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private val backoff = RelayRetryBackoff()
    /** [job] の付け替え（接続・切断・つなぎ直し）を1つずつ行う。 */
    private val jobLock = SynchronousLock()

    fun connect(scope: CoroutineScope) = jobLock.withLock {
        if (job?.isActive == true) return@withLock
        _connectionState.value = RelayConnectionState.Connecting
        job = scope.launch(relayConnectionDispatcher) {
            try {
                backoff.reset()
                while (isActive) {
                    _connectionState.value = RelayConnectionState.Connecting
                    networkTraceLog { "[Relay] connecting to $url" }
                    var connectedThisAttempt = false
                    healthTracker.onAttemptStarted()
                    runCatching {
                        client.webSocket(urlString = url) {
                            networkTraceLog { "[Relay] connected: $url" }
                            StartupTrace.mark("relay.firstConnected") { url }
                            StartupTrace.mark("relay.connected $url")
                            backoff.reset()
                            val session = outboxLock.withLock { outbox.openSession() }
                            connectedThisAttempt = true
                            healthTracker.onConnected()
                            _connectionState.value = RelayConnectionState.Connected
                            _connected.emit(session)
                            val sender = launch {
                                try {
                                    while (isActive) {
                                        while (isActive) {
                                            val pending = outboxLock.withLock { outbox.next() } ?: break
                                            val msg = pending.text
                                            networkTraceLog { "[Relay] send to $url: $msg" }
                                            try {
                                                outgoing.send(Frame.Text(msg))
                                                pending.completion?.complete(Unit)
                                            } catch (e: Throwable) {
                                                outboxLock.withLock { outbox.requeueFront(pending) }
                                                throw e
                                            }
                                            // 送信に成功した後で計測する。再キューする try の中に置くと、計測の例外で送信済みの
                                            // メッセージが再送されてしまう。
                                            TrafficMetrics.onSend(url, pending.key, msg)
                                        }
                                        sendSignal.receive()
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    logException("Relay", e, "sender error for $url")
                                    throw e
                                }
                            }
                            for (frame in incoming) {
                                if (frame is Frame.Text) {
                                    val text = frame.readText()
                                    networkTraceLog { "[Relay] recv from $url: ${text.take(200)}" }
                                    val message = parseRelayMessage(text)
                                    TrafficMetrics.onReceive(url, message, text.length)
                                    if (message is RelayMessage.Ok) {
                                        okWaitersMutex.withLock {
                                            okWaiters.remove(message.eventId).orEmpty()
                                        }.forEach { it.complete(message) }
                                    }
                                    when (message) {
                                        is RelayMessage.Count -> completeCount(message.subscriptionId, message.count)
                                        is RelayMessage.Closed -> completeCount(message.subscriptionId, null)
                                        else -> Unit
                                    }
                                    _messages.emit(message)
                                }
                            }
                            sender.cancel()
                        }
                    }.onFailure { e ->
                        if (e !is CancellationException) logException("Relay", e, "WebSocket loop failed for $url")
                        if (!connectedThisAttempt) healthTracker.onFailedBeforeConnecting(e)
                    }
                    // 接続が切れたら、この接続で送るはずだった REQ/CLOSE は捨てる。購読側が次の接続で送り直す。
                    outboxLock.withLock { outbox.closeSession() }
                    _connectionState.value = RelayConnectionState.Disconnected
                    if (!isActive) break
                    networkTraceLog { "[Relay] disconnected from $url, retrying in ${backoff.nextDelayMillis / 1000}s" }
                    FetchTrace.disconnected(url, backoff.nextDelayMillis / 1000)
                    backoff.await()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logException("Relay", e, "connect loop crashed for $url")
            } finally {
                outboxLock.withLock { outbox.closeSession() }
                healthTracker.reset()
                _connectionState.value = RelayConnectionState.Disconnected
            }
        }
    }

    /** REQ/CLOSE 以外（EVENT 等）を送る。切断中は保持し、次の接続で送る。 */
    suspend fun send(message: String) {
        enqueue(buildPendingMessage(message))
    }

    /**
     * REQ/CLOSE を [generation]（[connected] で受け取った世代）の接続で送る。
     * 切断中や、すでに別の接続になっているときは送らずに false を返す。購読側は次の接続時に送り直す。
     */
    fun sendControl(message: String, generation: Long): Boolean {
        val accepted = outboxLock.withLock { outbox.offerControl(message, generation) }
        if (accepted) sendSignal.trySend(Unit)
        return accepted
    }

    /** 接続中ならその世代。切断中は null。 */
    fun connectedGeneration(): Long? = outboxLock.withLock { outbox.connectedSession() }

    /** WebSocket へフレームを書き込むまで待つ。投稿結果の判定に使用する。 */
    suspend fun sendAndAwait(message: String) {
        val completion = CompletableDeferred<Unit>()
        val pending = buildPendingMessage(message, completion)
        enqueue(pending)
        try {
            completion.await()
        } catch (e: CancellationException) {
            outboxLock.withLock { outbox.remove(pending) }
            throw e
        }
    }

    /** EVENT を送信し、リレーが同じイベントIDに対する NIP-20 の OK を返すまで待つ。 */
    suspend fun sendEventAndAwaitOk(message: String, eventId: String): RelayMessage.Ok {
        // SharedFlow の子コルーチンを作らず、タイムアウト時に即座に解除できる待機表を使う。
        val response = CompletableDeferred<RelayMessage.Ok>()
        okWaitersMutex.withLock {
            okWaiters.getOrPut(eventId) { mutableListOf() }.add(response)
        }
        try {
            sendAndAwait(message)
            return response.await()
        } finally {
            okWaitersMutex.withLock {
                okWaiters[eventId]?.let { waiters ->
                    waiters.remove(response)
                    if (waiters.isEmpty()) okWaiters.remove(eventId)
                }
            }
        }
    }

    /**
     * NIP-42 の認証イベントを [generation] の接続で送り、OK を待つ。接続が切れた・別の接続になったときは null。
     * 認証は接続に結びつくので、切断中に溜めて次の接続で送ることはしない。
     */
    suspend fun sendAuthAndAwaitOk(event: NostrEvent, generation: Long, timeoutMillis: Long = 15_000): RelayMessage.Ok? {
        val response = CompletableDeferred<RelayMessage.Ok>()
        okWaitersMutex.withLock { okWaiters.getOrPut(event.id) { mutableListOf() }.add(response) }
        val written = CompletableDeferred<Unit>()
        // 待っている REQ より先に送る。REQ が認証前に着いて拒否されるのを減らす。
        val pending = buildPendingMessage(buildAuthMessage(event), written).copy(isPriority = true, session = generation)
        try {
            val accepted = outboxLock.withLock { outbox.offerForSession(pending, generation) }
            if (!accepted) return null
            sendSignal.trySend(Unit)
            return withTimeoutOrNull(timeoutMillis) { response.await() }
                ?.takeIf { connectedGeneration() == generation }
        } finally {
            outboxLock.withLock { outbox.remove(pending) }
            okWaitersMutex.withLock {
                okWaiters[event.id]?.let { waiters ->
                    waiters.remove(response)
                    if (waiters.isEmpty()) okWaiters.remove(event.id)
                }
            }
        }
    }

    /**
     * 今の接続で件数を聞く（NIP-45）。断られた・つながっていないときは null。答えないリレーもあるので、呼び出し側で時間を区切る。
     */
    suspend fun count(id: String, filter: NostrFilter): Long? {
        val generation = connectedGeneration() ?: return null
        val response = CompletableDeferred<Long?>()
        countWaitersLock.withLock { countWaiters[id] = response }
        val pending = buildPendingMessage(buildCountMessage(id, filter)).copy(session = generation)
        var answered = false
        try {
            if (!outboxLock.withLock { outbox.offerForSession(pending, generation) }) return null
            sendSignal.trySend(Unit)
            return response.await().also { answered = true }
        } finally {
            countWaitersLock.withLock { countWaiters.remove(id) }
            if (!answered) {
                outboxLock.withLock { outbox.remove(pending) }
                // 数えるのをやめてもらう。
                sendControl(buildCloseMessage(id), generation)
            }
        }
    }

    private fun completeCount(id: String, count: Long?) {
        countWaitersLock.withLock { countWaiters[id] }?.complete(count)
    }

    private fun enqueue(pending: PendingMessage) {
        val accepted = outboxLock.withLock {
            if (pending.key != null) {
                // REQ/CLOSE は世代を指定する sendControl を使う。誤って来た場合も接続中の世代でだけ送る。
                outbox.connectedSession()?.let { outbox.offerControl(pending.text, it) } ?: false
            } else {
                outbox.offer(pending)
                true
            }
        }
        if (accepted) sendSignal.trySend(Unit)
    }

    /**
     * 今の接続を閉じ終えてから、つなぎ直す。NIP-42 の認証を捨てるときに使う。
     * 閉じ終えるまでに [disconnect] や別の [connect] があった、または [stillWanted] が false なら、つなぎ直さない。
     */
    suspend fun reconnect(scope: CoroutineScope, stillWanted: suspend () -> Boolean = { true }) {
        val previous = jobLock.withLock { job } ?: return
        previous.cancelAndJoin()
        val shouldConnect = jobLock.withLock {
            if (job !== previous) return@withLock false
            job = null
            true
        }
        if (shouldConnect && stillWanted()) connect(scope)
    }

    /**
     * つなぎ直しを待っていたら、待たずにつなぎ直す。前面に戻ったときに呼ぶ。バックグラウンド中は通信できず、
     * 待ちが最大まで延びていることがあり、そのままだと戻ってからしばらくつながらない。
     */
    fun retryNow() {
        // つながっている間の知らせは長く残さない（ずっと後に切れたときに、待たずにつなぎ直してしまう）。
        if (_connectionState.value == RelayConnectionState.Connected) backoff.expectDrop() else backoff.wake()
    }

    fun disconnect() {
        jobLock.withLock {
            job?.cancel()
            job = null
        }
        healthTracker.reset()
        _connectionState.value = RelayConnectionState.Disconnected
    }
}

internal data class PendingMessage(
    val text: String,
    val key: String?,
    val isPriority: Boolean = false,
    val completion: CompletableDeferred<Unit>? = null,
    /** REQ/CLOSE を受け付けた接続の世代。EVENT 等は null で、接続をまたいで保持する。 */
    val session: Long? = null,
)

private data class ControlMessage(
    val type: String,
    val subscriptionId: String?,
)

private val relayMessageJson = Json { ignoreUnknownKeys = true }

private fun parseControlMessage(message: String): ControlMessage? = runCatching {
    val array = relayMessageJson.parseToJsonElement(message).jsonArray
    val type = array.getOrNull(0)?.jsonPrimitive?.content ?: return@runCatching null
    if (type != "REQ" && type != "CLOSE") return@runCatching null
    ControlMessage(type, array.getOrNull(1)?.jsonPrimitive?.content)
}.getOrNull()

internal fun buildPendingMessage(
    message: String,
    completion: CompletableDeferred<Unit>? = null,
): PendingMessage {
    val control = parseControlMessage(message)
    return PendingMessage(
        text = message,
        key = control?.subscriptionId,
        isPriority = control?.type == "CLOSE",
        completion = completion,
    )
}

internal fun MutableList<PendingMessage>.enqueue(pending: PendingMessage) {
    pending.key?.let { key -> removeAll { it.key == key } }
    if (pending.isPriority) add(0, pending) else add(pending)
}

/**
 * 1つのリレー接続の送信待ち。REQ/CLOSE は「どの接続で送るつもりか」を世代で持ち、
 * その接続の間だけ送る。購読状態は購読側（状態機械）だけが持ち、ここでは保持・再送しない。
 *
 * 世代はアプリ全体で一意にし、リレーを作り直しても前の世代と重ならないようにする。
 */
internal class RelayOutbox {
    private val pending = mutableListOf<PendingMessage>()
    private var session: Long? = null

    fun openSession(): Long {
        val next = nextSessionId()
        session = next
        pending.removeAll { it.session != null }
        return next
    }

    fun closeSession() {
        session = null
        pending.removeAll { it.session != null }
    }

    fun connectedSession(): Long? = session

    fun offerControl(message: String, generation: Long): Boolean {
        if (session == null || generation != session) return false
        pending.enqueue(buildPendingMessage(message).copy(session = generation))
        return true
    }

    fun offer(message: PendingMessage) = pending.enqueue(message)

    /** [generation] の接続の間だけ送るメッセージ（NIP-42 の AUTH）。切断で捨てる。 */
    fun offerForSession(message: PendingMessage, generation: Long): Boolean {
        if (session == null || generation != session) return false
        pending.enqueue(message.copy(session = generation))
        return true
    }

    fun next(): PendingMessage? {
        while (pending.isNotEmpty()) {
            val head = pending.removeAt(0)
            if (head.isCurrent()) return head
        }
        return null
    }

    fun requeueFront(message: PendingMessage) {
        if (message.isCurrent()) pending.add(0, message)
    }

    fun remove(message: PendingMessage) {
        pending.remove(message)
    }

    private fun PendingMessage.isCurrent(): Boolean = this.session == null || this.session == session

    private companion object {
        private val sessionLock = SynchronousLock()
        private var lastSessionId = 0L

        fun nextSessionId(): Long = sessionLock.withLock { ++lastSessionId }
    }
}
