# タップ時の触覚フィードバックの設計

## 目的

状態が切り替わる操作（いいね・リポスト・ブックマーク・フォロー・ミュート）と、送信の確定（投稿・メッセージ・Zap）で、押したことを手に返す。

これまで触覚は長押しだけだった（投稿カード・ハートの長押し・絵文字シート・ヘッダーのアカウント）。普通のタップには一つもなかった。

## 考え方

すべてのタップで鳴らすと、うるさいうえに大事な操作の手応えが埋もれる（Apple の HIG も意味のある操作に絞るよう勧めている）。鳴らすのは **状態が切り替わる操作** と **送信の確定** だけにする。

## 決定事項

| ID | 内容 |
| --- | --- |
| H1 | 呼ぶ側は「切り替えてオン」「切り替えてオフ」「確定」の **意味**（`HapticCue`）で指定し、どの `HapticFeedbackType` にするかは `AppHaptics.kt` の1か所で決める |
| H2 | アプリ内に設定は置かない。端末の設定（Android の「タップ時の振動」、iOS の「システムの触覚」）に任せる（2026-12-12 決定） |
| H3 | 鳴らすのはタップを受け付けた瞬間。リレーの返事は待たない（返事は遅いことがあり、一部のリレーが落ちていても動かす方針のため） |
| H4 | 何も起きないタップでは鳴らさない（`HeartTapAction.None`、無効なボタン、送信中で無視されるブックマークのタップ） |
| H5 | 長押しで `LongPress` を鳴らしたら、同じ操作で重ねて鳴らさない。長押しで開いたメニューから選ぶのは別のタップなので鳴らしてよい |
| H6 | スクロール・画面の移動・文字の入力・フッターのタブの切り替えでは鳴らさない（タブは iOS 標準のタブバーに合わせる。2026-12-12 決定） |
| H7 | 送信の失敗では鳴らさない（全リレーの失敗が分かるのは遅れてからで、押したことと結びつかない。2026-12-12 決定） |

## 操作と合図

| 操作 | 合図 | 種類 |
| --- | --- | --- |
| ハートのタップでいいね・既定の絵文字を送る | 切り替えてオン | `ToggleOn` |
| ハートのタップで取り消す | 切り替えてオフ | `ToggleOff` |
| リアクションのチップのタップ（付ける／外す） | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| 長押しメニュー・絵文字シートで絵文字を選んで送る | 確定 | `Confirm` |
| リポスト（する／取り消す） | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| ブックマーク（入れる／外す） | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| フォロー／フォロー解除 | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| ミュート／ミュート解除 | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| 投稿（ポスト）・返信・フィードの投稿欄・DM・チャットの送信 | 確定 | `Confirm` |
| Zap の送信（大きい額は確認ダイアログで「送る」を押したとき） | 確定 | `Confirm` |
| つながりマップで人をタップして広げる（広げた人を選ぶだけ・取得中は鳴らさない） | 切り替えてオン | `ToggleOn` |
| つながりマップのカードの「広げる」／「閉じる」 | 切り替えてオン／オフ | `ToggleOn` / `ToggleOff` |
| つながりマップのカードの「外す」 | 切り替えてオフ | `ToggleOff` |
| つながりマップの検索で、まだ図にいない人を足す | 切り替えてオン | `ToggleOn` |

## 仕組み

- `ui/components/AppHaptics.kt`
  - `HapticCue`（`ToggleOn` / `ToggleOff` / `Confirm`）と、`HapticFeedbackType` への対応
  - 操作から合図を決める純粋な関数：`toggleCue(turningOn)`、`HeartTapAction.hapticCue()`、`BookmarkTapAction.hapticCue()`、`pickedReactionCue(alreadySelected)`
  - `HapticFeedback.perform(cue: HapticCue?)`：`null` なら何もしない
- `BookmarkStore.tap` は、送信中で無視したとき `null` を返す（H4）。
- 各画面は `LocalHapticFeedback.current.perform(...)` を、操作を呼ぶ直前に呼ぶ。
- 既存の長押しの触覚はそのまま（H2 で設定を置かないので、まとめる必要がない）。

## 影響する場所

- `ui/components/NoteCardContent.kt`：ハート、リポスト（ボタン・メニュー）、長押しメニューの絵文字、絵文字シート、ミュートの項目
- `ui/components/NoteEngagement.kt`：リアクションのチップ（いいね・カスタム絵文字・Unicode 絵文字）
- `ui/article/ArticleEngagementBar.kt`：記事のハート
- `ui/bookmark/BookmarkAction.kt`、`bookmark/BookmarkStore.kt`
- `ui/profile/ProfileComponents.kt`：フォロー、ミュート
- `ui/components/AppControls.kt`：`AppMessageComposer` の送信ボタン（DM・チャット・チャンネル・フィードの投稿欄）
- `ui/post/PostSheet.kt`：「ポスト」ボタン
- `ui/zap/ZapSheet.kt`：送信
- `ui/connection/ConnectionMapScreen.kt`・`ConnectionHaptics.kt`：つながりマップ（長押しでプロフィールを開くときは `LongPress`。拡大・移動・全体を表示は画面の移動なので鳴らさない、H6）。2026-12-13

## 確認

- 単体テスト（`commonTest`）
  - 操作 → 合図の対応（`None` は鳴らさない、取り消しはオフ、など）
  - 合図 → `HapticFeedbackType` の対応
  - 送信中のブックマークのタップは `null` を返す
- 実機（シミュレーターは振動しない）
  - iOS・Android で上の表の操作が振動する
  - 端末の触覚を切ると鳴らない
  - スクロール・画面の移動・タブの切り替えでは鳴らない
- Web：エラーにならず何も起きない
