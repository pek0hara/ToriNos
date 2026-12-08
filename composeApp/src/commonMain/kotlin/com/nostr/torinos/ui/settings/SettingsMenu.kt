package com.nostr.torinos.ui.settings

/** 設定トップの目次から開く、分類ごとの設定画面。[key] は画面遷移の引数に使う。 */
enum class SettingsPage(val key: String, val title: String) {
    Account("account", "アカウント"),
    Display("display", "表示"),
    Navigation("navigation", "画面の切り替え"),
    Posting("posting", "投稿"),
    Notifications("notifications", "通知"),
    Chat("chat", "チャット"),
    Mute("mute", "ミュート"),
    ;

    companion object {
        fun fromKey(key: String?): SettingsPage? = entries.firstOrNull { it.key == key }
    }
}

/** 目次の行を押したときの行き先。絵文字とリレーは既存の画面をそのまま開く。 */
sealed interface SettingsMenuTarget {
    data class Page(val page: SettingsPage) : SettingsMenuTarget
    data object CustomEmoji : SettingsMenuTarget
    data object Relays : SettingsMenuTarget
}

/** 目次の1行。[startsGroup] の行の上には区切り線を引く。 */
data class SettingsMenuEntry(
    val target: SettingsMenuTarget,
    val title: String,
    val summary: String?,
    val startsGroup: Boolean = false,
)

/**
 * 設定トップの目次に並べる行（アカウントの行は別に先頭へ出すので含めない）。
 * アプリ自体の設定を先に、ミュート・絵文字・リレーのように Nostr 上のリストを編集するものを区切りの下に置く。
 *
 * @param isSignedIn アカウントでログインしている（npub だけのときも含む）
 * @param canSign 署名できるアカウントである
 * @param canPush プッシュ通知を設定できる（署名できて、Web 版でない）
 */
internal fun settingsMenuEntries(
    isSignedIn: Boolean,
    canSign: Boolean,
    canPush: Boolean,
): List<SettingsMenuEntry> = buildList {
    add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Display), "表示", "文字サイズ・プレビュー・⚡"))
    add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Navigation), "画面の切り替え", "フッター・メニューの並び"))
    add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Posting), "投稿", "入力欄・返信・リアクション・画像"))
    if (canPush) {
        add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Notifications), "通知", "プッシュ通知"))
    }
    if (isSignedIn && canSign) {
        add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Chat), "チャット", null))
    }
    add(SettingsMenuEntry(SettingsMenuTarget.Page(SettingsPage.Mute), "ミュート", "ミュートリスト・NGワード", startsGroup = true))
    add(SettingsMenuEntry(SettingsMenuTarget.CustomEmoji, "絵文字", "カスタム絵文字"))
    add(SettingsMenuEntry(SettingsMenuTarget.Relays, "リレー", "投稿先リレー"))
}
