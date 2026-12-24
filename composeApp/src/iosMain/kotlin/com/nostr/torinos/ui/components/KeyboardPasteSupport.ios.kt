package com.nostr.torinos.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.UIKitNativeTextInputContext
import androidx.compose.ui.uikit.LocalNativeTextInputContext
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplication
import platform.UIKit.UIKeyboardDidShowNotification
import platform.UIKit.UIKeyInputProtocol
import platform.UIKit.UIKeyboardWillShowNotification
import platform.UIKit.UIPasteboard
import platform.UIKit.UITextInputProtocol
import platform.UIKit.UIView
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * キーボードの候補欄に出る「〜からペースト」を使えるようにする。
 * 文字はその欄に入れ、画像だけのときは画像を受け付ける欄([KeyboardImagePaste])に渡す。
 *
 * 候補欄のペーストは、キーボードの相手(Compose の隠れた入力ビュー)に `paste:` を送る。
 * Compose 1.12 の iOS では、`ComposeFoundationFlags.isNewContextMenuEnabled` を有効にすると
 * その入力ビューにペーストの処理が渡されなくなり(新しいメニューはネイティブ入力のときしか渡さない)、
 * `paste:` が無視される。長押しメニューは別のビューで出るので影響しない。
 *
 * 入力ビューは入力欄にフォーカスするたびに作り直されるので、キーボードが出るたびに渡し直す。
 * まだ入力が始まっていなければ、Compose が次に入力を始めたときに渡してくれる。
 */
@OptIn(InternalComposeUiApi::class)
@Composable
internal fun KeyboardPasteSupport() {
    val context = LocalNativeTextInputContext.current
    DisposableEffect(context) {
        context.provideKeyboardPaste()
        val center = NSNotificationCenter.defaultCenter
        // queue = null: 通知を出した(メイン)スレッドでその場で呼ぶ。入力の開始と順番が入れ替わらないように。
        val observers = listOf(UIKeyboardWillShowNotification, UIKeyboardDidShowNotification).map { name ->
            center.addObserverForName(name = name, `object` = null, queue = null) { _ ->
                context.provideKeyboardPaste()
            }
        }
        onDispose { observers.forEach(center::removeObserver) }
    }
}

@OptIn(InternalComposeUiApi::class)
private fun UIKitNativeTextInputContext.provideKeyboardPaste() {
    // ネイティブ入力ではメニューの状態を Compose 自身が渡すので、上書きしない。
    if (usingNativeTextInput()) return
    updateNativeTextInputEditMenuState(
        copy = null,
        paste = ::pasteFromKeyboard,
        cut = null,
        selectAll = null,
        customActions = null,
    )
}

/**
 * `paste:` の中から呼ばれるので、ここでクリップボードを読んでも許可の確認は出ない。
 * 入力中の欄(ファーストレスポンダ)に insertText で入れる。キーボードで打ったのと同じ経路で、選択範囲は置き換わる。
 * (宛先 nil の sendAction は、入力ビューの canPerformAction に断られて届かない。)
 */
private fun pasteFromKeyboard() {
    val pasteboard = UIPasteboard.generalPasteboard
    val text = pasteboard.string
    if (text.isNullOrEmpty()) {
        if (pasteboard.hasImages) KeyboardImagePaste.paste()
        return
    }
    val responder = currentFirstResponder() as? UIKeyInputProtocol ?: return
    responder.insertText(text)
}

/**
 * 画像を貼った後、キーボードの入力を始め直す。
 *
 * 画像を貼っても本文は変わらないので、Compose はキーボードに何も知らせない。そのためか、まれに候補欄が
 * 「〜からペースト」のまま固まり、日本語の変換ができなくなる。入力ビューのフォーカスを取り直して防ぐ。
 * `paste:` の途中で外さないよう、次のループで行う。変換中の文字は、
 * フォーカスを外すとキーボードが確定する(こちらで unmarkText すると二重に入る)。
 */
internal fun restartKeyboardInput() {
    dispatch_async(dispatch_get_main_queue()) {
        val responder = currentFirstResponder() ?: return@dispatch_async
        if (responder !is UITextInputProtocol) return@dispatch_async
        responder.resignFirstResponder()
        responder.becomeFirstResponder()
    }
}

private fun currentFirstResponder(): UIView? =
    UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows.filterIsInstance<UIWindow>() }
        .firstNotNullOfOrNull { findFirstResponder(it) }

private fun findFirstResponder(view: UIView): UIView? {
    if (view.isFirstResponder()) return view
    return view.subviews.firstNotNullOfOrNull { findFirstResponder(it as UIView) }
}

/**
 * キーボードからの画像のペーストを受け取る欄。画像を貼れる欄([com.nostr.torinos.ui.post.imagePasteMenuItem])が
 * フォーカスを得たときに登録し、外れたら消す。今フォーカスしている欄だけが受け取る。
 */
internal object KeyboardImagePaste {
    class Target(val paste: () -> Unit)

    private var focused: Target? = null

    fun focus(target: Target) {
        focused = target
    }

    fun release(target: Target) {
        if (focused === target) focused = null
    }

    fun paste() {
        focused?.paste?.invoke()
    }
}
