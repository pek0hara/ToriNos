package com.nostr.torinos.ui.components

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** アプリの ImageLoader に URL の書き直しが組み込まれていること。 */
class AppImageComponentsTest {
    private val context = PlatformContext.INSTANCE

    // 1x1 の PNG
    private val pngDataUri = "data:image/png;base64," +
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=="

    @Test
    fun loadsUrlWithLeadingWhitespace() = runTest {
        val loader = ImageLoader.Builder(context).components { addAppImageComponents() }.build()
        val result = loader.execute(ImageRequest.Builder(context).data(" $pngDataUri\n").build())
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        assertEquals(1, result.image.width)
    }
}
