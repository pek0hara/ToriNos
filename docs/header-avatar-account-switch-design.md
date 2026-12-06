# ヘッダーのアバター長押しでアカウントを切り替える設計

## 目的

今、アカウントを切り替えるには「アバター → プロフィール → 切り替えボタン」（または設定）と2段たどる必要がある。各タブのヘッダーのアバターを長押ししたら、すぐにアカウント切り替えシートを開けるようにする。タップ（プロフィールを開く）は今のまま変えない。

## 今の作り

- 切り替えシート `AccountSwitcherSheet` は `AppSessionCoordinator` が持っていて、`showAccountSwitcher = true` で開く。プロフィールの `AccountSwitcherButton` からは `onOpenAccountSwitcher` を通してこの値を立てている。切り替え・アカウント追加（鍵の設定を開く）・処理中は閉じない、はシートの側で済んでいる。
- ヘッダーのアバターは、各タブの画面がそれぞれ `AppTopBar` の `navigationIcon` に `IconButton { AvatarCircle }` を書いている。未ログインのときは `GuestAccountButton` になる。

| 画面 | ファイル | タップしたとき |
| --- | --- | --- |
| フィード | `ui/feed/FeedScreen.kt` | `onOpenProfile` |
| ジャーナル | `ui/post/JournalScreen.kt` | `onUserClick(ownPubkey)`（自分のジャーナルのときだけ。他人のジャーナルは戻るボタン） |
| チャット | `ui/chat/ChatTabScreen.kt` | `onOpenProfile` |
| チャンネル | `ui/channel/ChannelListScreen.kt` | `onOpenProfile` |
| ステータス | `ui/status/StatusScreen.kt` | `onOpenProfile` |
| 記事 | `ui/article/ArticleHubScreen.kt` | `onOpenProfile` |
| 絵文字 | `ui/service/EmojiServiceHeader.kt` | `onOpenProfile` |

アバターの大きさは 32dp（ジャーナルだけ 34dp）。

## 設計

### 共通のアバターボタン

`ui/components/HeaderAccountButton.kt` に `HeaderAccountButton(onClick) { 中身 }` を作り、上の7か所の `IconButton` をこれに置き換える。中身（`AvatarCircle`、チャットだけ `ChatAvatar`、大きさ）は各画面のまま渡す。

- 見た目と押せる範囲は `IconButton` と同じにする（48dp の円、押したときの波紋も円）。`IconButton` は長押しを受けられないので、`Box` に `combinedClickable(onClick, onLongClick, role = Role.Button, onClickLabel = "プロフィール", onLongClickLabel = "アカウント切り替え")` と `minimumInteractiveComponentSize()` を付け、波紋は `ripple(bounded = false, radius = 20.dp)` にする。
- 長押しで開くときは `LocalHapticFeedback` で `HapticFeedbackType.LongPress` を鳴らす。
- 長押しの処理は引数でなく `CompositionLocal` で受け取る（下）。各画面の引数を増やさずに済み、7か所すべてで同じ動きになる。

### 長押しの処理を渡す

`LocalOpenAccountSwitcher: (() -> Unit)?`（既定は `null`）を足し、`AppSessionCoordinator` で NavHost の外側から `{ showAccountSwitcher = true }` を渡す。

- `null` のとき（プレビュー・テストや、渡していない画面）は `onLongClick = null` にする。`combinedClickable` は長押しの指定が無いと、長押しして離したときもふつうのタップとして動くので、今の `IconButton` と同じ動きになる。
- フッター非表示の設計（[footer-visibility-design.md](footer-visibility-design.md)）の≡ボタンも、アバターの右に出す。共通のボタンをこの部品にまとめておけば、`AppTopBar` が≡を足すときの位置の基準にもなる。

### 長押しで開かない場合

- 未ログイン（`GuestAccountButton`）: 長押しは今のまま何もしない。切り替える先のアカウントが無いので。
- 他人のジャーナル・詳細画面の戻るボタン: アバターではないので対象外。
- プロフィールのドロワーを開いている最中: ドロワーの外のヘッダーには触れないので考えなくてよい。広い画面でプロフィールを右側のパネルに開いているときは、ヘッダーを長押しするとシートが開く。シートで切り替えたら、今と同じく `onAccountChanged` でシートを閉じ、`ownPubkey` が変わったことで画面が作り直される（プロフィールのボタンから切り替えたときと同じ流れ）。

### アカウントが1つだけのとき

それでもシートを開く。シートには「アカウントを追加」があるので、2つ目を足す入口になる。

### 切り替えたあと

切り替えの処理そのもの（`switchAccount`、データの保護、画面の作り直し）は今のシートのままで変えない（[account-switch-data-safety-design.md](account-switch-data-safety-design.md)）。開いていた投稿欄の下書きなどの扱いも今と同じ。

## テスト

アバターボタンは見た目と入力だけで、純粋な処理は無いので、Compose の UI テスト（`runComposeUiTest`）を `iosTest` に足す（`compose.uiTest` は `iosTest` だけに入れ、Wasm のテストには持ち込まない）。

- タップで `onClick` が呼ばれ、シートを開く処理は呼ばれない
- 長押しでシートを開く処理が呼ばれ、`onClick` は呼ばれない
- `LocalOpenAccountSwitcher` が無いとき、長押しして離すとタップとして `onClick` が呼ばれる（今と同じ）
- 読み上げ用の長押しの説明「アカウント切り替え」が付いている

画面の動作は iOS シミュレータ・Android・Web 版で確かめる。

- 7つのタブのヘッダーで、タップはプロフィール、長押しは切り替えシートが開く。見た目（大きさ・位置・押したときの波紋）が今と変わらない
- 長押しで端末が震える（Android・iOS）
- シートから別アカウントへ切り替えると、今いるタブのまま新しいアカウントの内容に変わる
- 未ログインのゲストボタンは長押ししても何も起きない
- Web 版でマウスの長押し・タッチの長押しの両方で開く。長押しでブラウザの画像メニューなどが出ない

## 決めたこと

- 操作は長押しだけにする。上下スワイプなど、ほかの操作は足さない。
- アバターに「長押しで切り替えられる」ことを示す印（▼など）は付けない。ヘッダーを混ませないため。
