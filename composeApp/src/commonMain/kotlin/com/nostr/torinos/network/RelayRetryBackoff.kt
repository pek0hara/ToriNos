package com.nostr.torinos.network

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/**
 * リレーへのつなぎ直しの待ち。失敗するたびに間隔を倍にし、[maxMillis] で止める。
 * バックグラウンド中は通信できずに待ちが延びるので、前面に戻ったら [wake] で待ちを切り上げ、間隔を最初に戻す。
 */
internal class RelayRetryBackoff(
    private val initialMillis: Long = 2_000L,
    private val maxMillis: Long = 30_000L,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    // 試行中に来た知らせも残し、その試行が失敗した後の待ちを切り上げる。
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private var nextMillis = initialMillis
    /** 接続中に [expectDrop] を受けた時刻。1回使ったら消す。 */
    private val dropExpectedAt = MutableStateFlow<Long?>(null)

    /** 次に待つ時間（ログ用）。 */
    val nextDelayMillis: Long get() = nextMillis

    /** つながった（または試行を始める）。次に切れたら最初の間隔から待つ。それまでに来た [wake] は捨てる。 */
    fun reset() {
        nextMillis = initialMillis
        // 残すと、ずっと後に切れたときに待たずにつなぎ直してしまう。
        wakeSignal.tryReceive()
    }

    /** 次の試行まで待つ。[wake] が来たら切り上げ、間隔を最初に戻す。 */
    suspend fun await() {
        val expectedAt = dropExpectedAt.getAndUpdate { null }
        if (expectedAt != null && nowMillis() - expectedAt in 0..DROP_WINDOW_MILLIS) {
            nextMillis = initialMillis
            return
        }
        val millis = nextMillis
        nextMillis = (nextMillis * 2).coerceAtMost(maxMillis)
        val woken = withTimeoutOrNull(millis) { wakeSignal.receive() } != null
        if (woken) nextMillis = initialMillis
    }

    /**
     * 前面に戻ったが、まだ接続中に見える。背面にいた間に切れていても、切断が分かるのは戻った直後（数十ミリ秒後）なので、
     * このあとすぐ切れたら1回だけ待たずにつなぎ直す（iOS 実機、2026-12-27）。
     */
    fun expectDrop() {
        dropExpectedAt.value = nowMillis()
    }

    /** 待ちを切り上げる（前面に戻った・通信が戻ったとき）。 */
    fun wake() {
        wakeSignal.trySend(Unit)
    }

    private companion object {
        /** これより後の切断は、背面にいた間に切れたものとはみなさない。 */
        const val DROP_WINDOW_MILLIS = 5_000L
    }
}
