import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.nostr.torinos.App
import com.nostr.torinos.ui.components.addAppImageComponents
import com.nostr.torinos.account.installCrossTabAccountSync
import com.nostr.torinos.ui.components.installDuplicateCompositionCommitGuard
import com.nostr.torinos.ui.components.installRedundantFocusGuard
import com.nostr.torinos.ui.components.installSoftwareKeyboardBridge
import com.nostr.torinos.ui.components.installVisualViewportBridge
import com.nostr.torinos.util.timeZoneDatabase

private const val ComposeViewportContainerId = "compose-root"

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    timeZoneDatabase
    installRedundantFocusGuard()
    installDuplicateCompositionCommitGuard()
    installSoftwareKeyboardBridge()
    installVisualViewportBridge(ComposeViewportContainerId)
    installCrossTabAccountSync()
    // 画像は Coil の既定の設定に、URL の書き直しだけを足す(ディスクキャッシュを置けないため registerAppImageLoader は呼ばない)。
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context).components { addAppImageComponents() }.build()
    }
    ComposeViewport(ComposeViewportContainerId) {
        App()
    }
}
