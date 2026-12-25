package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.Bitmap
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.crossfade
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.transform.Transformation

/**
 * [NetworkImage] の表示リクエストと同一のキャッシュキーになるよう、プリフェッチ側もこの
 * 関数を共用する（size / precision / scale が異なると別キャッシュエントリになるため）。
 */
fun buildNetworkImageRequest(
    context: PlatformContext,
    url: String,
    contentScale: ContentScale = ContentScale.Fit,
    maxDecodeSizePx: Int? = null,
    animate: Boolean = true,
    headers: Map<String, String> = emptyMap(),
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .crossfade(false)
    .apply {
        if (headers.isNotEmpty()) {
            httpHeaders(NetworkHeaders.Builder().apply { headers.forEach { (name, value) -> set(name, value) } }.build())
        }
        if (maxDecodeSizePx != null) {
            size(maxDecodeSizePx)
            precision(Precision.INEXACT)
            scale(contentScale.toCoilScale())
        }
        if (!animate) {
            // アニメーション用のデコーダーを使わせず、先頭のコマだけを読ませる。Transformation はキャッシュキーを分けるため残す。
            extras[AnimateImagesKey] = false
            transformations(FirstFrameTransformation)
        }
    }
    .build()

@Composable
fun NetworkImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    alignment: Alignment = Alignment.Center,
    maxDecodeSizePx: Int? = null,
    filterQuality: FilterQuality = FilterQuality.Medium,
    animate: Boolean = true,
    blurHash: String? = null,
    /** [url] が届くまで仮に出す軽い画像。[url] を読めなかったときは、そのまま残す。 */
    placeholderUrl: String? = null,
    onSuccessSize: ((androidx.compose.ui.geometry.Size) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null,
    /** 認証が要る画像（Buzz のメディアなど）のヘッダー。 */
    headers: Map<String, String> = emptyMap(),
) {
    val context = LocalPlatformContext.current
    val model = remember(context, url, contentScale, maxDecodeSizePx, animate, headers) {
        buildNetworkImageRequest(context, url, contentScale, maxDecodeSizePx, animate, headers)
    }
    val onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = onSuccessSize?.let { report ->
        { state -> report(state.painter.intrinsicSize) }
    }
    if (blurHash == null && placeholderUrl == null) {
        AsyncImage(
            model = model,
            contentDescription = contentDescription,
            onSuccess = onSuccess,
            onError = onError,
            contentScale = contentScale,
            alignment = alignment,
            filterQuality = filterQuality,
            modifier = modifier,
        )
    } else {
        var showPlaceholder by remember(url, blurHash, placeholderUrl) { mutableStateOf(true) }
        Box(modifier = modifier) {
            if (showPlaceholder) {
                if (blurHash != null) {
                    BlurHashPlaceholder(
                        blurHash = blurHash,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (placeholderUrl != null) {
                    val placeholderModel = remember(context, placeholderUrl, contentScale, maxDecodeSizePx, animate, headers) {
                        buildNetworkImageRequest(context, placeholderUrl, contentScale, maxDecodeSizePx, animate, headers)
                    }
                    AsyncImage(
                        model = placeholderModel,
                        contentDescription = null,
                        contentScale = contentScale,
                        alignment = alignment,
                        filterQuality = filterQuality,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                onSuccess = { state ->
                    showPlaceholder = false
                    onSuccess?.invoke(state)
                },
                onError = onError,
                contentScale = contentScale,
                alignment = alignment,
                filterQuality = filterQuality,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun PreviewImage(
    data: Any,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    maxDecodeSizePx: Int? = null,
) {
    val context = LocalPlatformContext.current
    val model = remember(context, data, contentScale, maxDecodeSizePx) {
        ImageRequest.Builder(context)
            .data(data)
            .crossfade(false)
            .apply {
                if (maxDecodeSizePx != null) {
                    size(maxDecodeSizePx)
                    precision(Precision.INEXACT)
                    scale(contentScale.toCoilScale())
                }
            }
            .build()
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}

@Composable
fun AvatarImage(
    url: String,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    // 表示サイズに合わせてデコードさせ、大きな元画像をそのままフル解像度で保持しないようにする。
    val decodeSizePx = with(density) { size.roundToPx() }
    val model = remember(context, url, decodeSizePx) {
        buildNetworkImageRequest(
            context = context,
            url = url,
            contentScale = ContentScale.Crop,
            maxDecodeSizePx = decodeSizePx,
        )
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(CircleShape),
    )
}

/** アニメーション画像を Bitmap 化し、タイムラインでは先頭フレームだけを描画する。 */
private object FirstFrameTransformation : Transformation() {
    override val cacheKey: String = "first-frame"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap = input
}

private fun ContentScale.toCoilScale(): Scale =
    when (this) {
        ContentScale.Fit, ContentScale.Inside -> Scale.FIT
        else -> Scale.FILL
    }
