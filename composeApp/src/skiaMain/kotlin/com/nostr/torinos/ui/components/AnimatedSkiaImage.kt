package com.nostr.torinos.ui.components

import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * 全コマを持つアニメーション画像（iOS・Web）。docs/gif-support-design.md §3.3。
 *
 * Coil の Compose 版は Bitmap でない Image を `ImagePainter` で描き、[draw] を呼ぶだけで自分からは描き直さない。
 * そこで [draw] の中で Compose の状態 [tick] を読み、次のコマの時刻に [tick] を進めて描き直させる。
 * 予約は描かれたときにしかしないので、画面に出ていない画像は止まる。もう一度描かれたら、最初に描いた時刻からの経過時間で続きのコマを出す。
 *
 * 全コマは不変なので、メモリキャッシュで複数の場所に共有してよい（同じ時刻には同じコマを出し、予約は 1 つだけ）。
 * 回数の決まった GIF は、一度終わると、キャッシュにある間は最後のコマのままになる。
 */
internal class AnimatedSkiaImage(
    val frames: List<Image>,
    val timeline: AnimationTimeline,
) : coil3.Image {

    override val size: Long = frames.sumOf { 4L * it.width * it.height }
    override val width: Int get() = frames.first().width
    override val height: Int get() = frames.first().height
    override val shareable: Boolean get() = true

    private val tick = mutableIntStateOf(0)
    private var startedAt: TimeMark? = null
    private var pendingTick: Job? = null

    override fun draw(canvas: Canvas) {
        // 描画の中で読んだ状態は Compose が見ていて、変わると描き直す。
        tick.intValue
        val start = startedAt ?: TimeSource.Monotonic.markNow().also { startedAt = it }
        val position = timeline.frameAt(start.elapsedNow().inWholeMilliseconds)
        val frame = frames[position.index]
        canvas.drawImageRect(
            frame,
            Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()),
            Rect.makeWH(width.toFloat(), height.toFloat()),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
            null,
            true,
        )
        val wait = position.millisUntilNext ?: return
        if (pendingTick?.isActive == true) return
        pendingTick = AnimationScope.launch {
            delay(wait)
            tick.intValue++
        }
    }
}

private val AnimationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
