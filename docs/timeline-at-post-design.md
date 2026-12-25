# 当時のタイムラインを見る 設計

## 目的

過去の投稿のカードのメニュー（「⋯」）から、その投稿が出たころのフォローのタイムラインを開く。
その投稿の前後に、フォロー中の人が何を話していたかを見られるようにする。

## 決定事項

| ID | 内容 |
| --- | --- |
| T1 | 「⋯」と長押しのメニューの両方に「当時のタイムライン」を足す（2026-12-03 実機を見て長押しにも追加） |
| T2 | 開くのはフォローのタイムライン（ホームの「フォロー」タブと同じ著者：フォロー中の人＋自分、リポストを含む、ミュート・NG ワードを除く）。どのタブ・画面のカードから開いても同じ |
| T3 | 投稿の時刻の少しあと（[TIMELINE_AT_AFTER_SECONDS] = 10分）から過去へ読む。投稿の直後のやりとりも上に少し見える |
| T4 | 開いたら、その投稿の位置までスクロールする（届くまで待つ。既存の `ShowPostRequest` を使う）。フォローが多く最初のページに入らないときは、一覧の一番古い投稿がその投稿より古くなるまで、続きを自動で読む（10ページまで。`FeedTimelinePane(loadOlderThan)`）。スクロールは投稿が表示されてから始める。スケルトンだけの一覧で始めると、その短い一覧の端で止まり、続く先頭への移動で対象まで届かない。また消えていくスケルトンの絵が投稿の後ろに残る（2026-12-04 に実機で確認） |
| T5 | ライブ購読・復帰時の差分取得はしない。新着は出さない。引っ張って更新は、止まっているリレーに問い合わせ直すだけ |
| T6 | 取得・表示・カード・リアクション操作はフィードと同じもの（`FeedController`・`NoteTimeline`）を使う。`FeedController` に「この時刻から過去へ読む」入口（`historyUntil`）を足す |
| T7 | 画面は独立したルート（`TimelineAtRoute(eventId, createdAt)`）。上のバーに戻ると見出し「当時のタイムライン」、その下に日時 |
| T8 | メニューの項目はどの画面のカードにも出す。開く処理はカードに引数で渡さず、`LocalOpenTimelineAt`（CompositionLocal）で受ける。渡されていない所（ナビゲーションの外のプレビューなど）では出さない |
| T9 | 当時のタイムラインの画面のカードから、さらに「当時のタイムライン」を開いてもよい（別の時刻へ移れる）|

## FeedController の変更

- 引数 `historyUntil: Long?` を足す。null ならこれまでどおり（今から過去へ、ライブあり）。
- `historyUntil` があるとき
  - `startRelayHistory`：`historyFloor` を `historyUntil` にする。`subscribeLiveFeed` を呼ばない。
  - `startSubscriptions` の再開の枝：`relayHistoryCoordinator.resume()`（手動更新なら `retryStalledRelays()` も）だけを行い、ライブ購読と `startFeedSync` をしない。
  - `resetToLatest`（長いバックグラウンドからの復帰）は何もしない（false）。時刻を決めて開いた画面なので、最新に戻す意味がない。

## 画面

- `ui/feed/TimelineAtScreen.kt`
  - `FeedViewModel(authorPubkeys = フォロー＋自分, includeRepostsInFeed = true, historyUntil = createdAt + 10分)`。
  - 一覧はホームと同じ `FeedTimelinePane` を使う（`historyUntil` を受け取れるようにし、`internal` にする）。
  - フォロー一覧の読み込み中はスケルトン。
  - ~~一覧を作ったあとに `ShowPostRequest(1, eventId)` を出す~~（2026-12-12 に第2版へ置き換え。下記）。

### 第2版：対象の位置で一覧を出す（2026-12-12）

第1版は、最初のページで一覧を先頭から出し、対象が届いてから先頭→対象へアニメーションでスクロールしていた。
フォローが多いと続きのページを読む間ずっと先頭が見えていて、「投稿に飛ぶまでの時差」が目に見えた。

- `NoteTimeline(initialPostId, initialPostSearchDone)` を足す。段階表示（`stageInitialEvents`）のとき、対象が一覧に入るまで
  スケルトンのまま一覧を出さない。入ったら、透明な組み立ての段で対象の行へ `scrollToItem`（アニメーションなし）してから見せる。
- 待つのをやめて先頭から出すのは、`FeedTimelinePane` の自動読み込みが終わったとき（`loadOlderThan` より前まで届いた・
  10ページ読んだ・続きがない）か、開いてから8秒（`InitialPostHoldMillis`）たったとき。そのあと15秒以内に対象が届けば、そこへ飛ぶ。
- 済んだかどうかは `rememberSaveable` で持ち、カードから戻ってきたときに動かさない。
- `TimelineAtScreen` は `ShowPostRequest` を出さない（出すと先頭へのスクロールが挟まる）。
- テスト：`iosTest/.../NoteTimelineInitialPostTest`（届くまでスケルトン・先頭を見せずに対象で開く・届かないと決まれば先頭から）。

### 第2版の読み方：対象の時刻から読む（2026-12-12）

表示を待つだけでは、対象が数ページ先にあるとき、続きのページの遅さがそのまま待ち時間になった
（iPhone 実機：最初のページは0.9秒で届いたが、続きのページが7〜10秒止まり、対象まで約11秒）。
対象が最初のページに入れば約1秒で開けた。

- 過去へは対象の時刻から読む（`historyUntil = createdAt`。`until` は含むので対象が先頭に来る）。
- そのあとの10分は、`FeedController(historyNewerUntil = createdAt + 10分)` で、`startFeedSync(since = createdAt, until = createdAt + 10分)`
  を一度だけ行って上に足す。取得の順番待ち（`fetchArbiter`）で、対象のページのあとに取る。
  - 上に足した分は新着と数えない（`newPostCount` を増やさない）。一覧は表示中の行のキーで位置を保つので、対象は動かない。
  - 止めて再開したときは、残っていればその続きだけを行う。新しく取り直さない。
  - 件数の上限（500件）を超えたら、最新から読み直さず、そこで取得を終える。
- `loadOlderThan = createdAt` はそのまま（対象がフォロー外の投稿のときに、最初のページで探し終わる）。
- 上の分が先に届くと、対象が一覧の末尾になる。末尾の行は先頭まで上げられないので、手前で止まる（iPhone 実機で3行ずれた）。
  飛んだあと15秒（`InitialPostFollowMillis`）は、下の投稿が届くたびに対象へ寄せ直す。利用者が一覧をドラッグしたらやめる。
  テスト：`NoteTimelineInitialPostTest.keepsTargetAtTopWhenOlderPostsArriveAfterIt`。
- T3 の「10分あとから読む」は、この形に置き換える。
- テスト：`FeedControllerAsyncRegressionTest.anchoredTimelineFetchesTheNewerWindowSeparatelyAndPutsItAbove`・
  `anchoredTimelineDoesNotRefetchTheNewerWindowWhenResumed`。
- `AppSessionCoordinator`：`composable<TimelineAtRoute>` を足し、`LocalOpenTimelineAt` で `nav.navigate(TimelineAtRoute(...))` を配る。
  NavHost の内側だけでなく、プロフィール・通知のドロワーと PC の左右パネルにも届くよう、いちばん外側の `CompositionLocalProvider`（中央・左・右）で配る。ドロワーの中から開いたときは、ドロワーを閉じてから中央に出す（`closeDrawersAndThen`）。

## 制限（今回はしない）

- 開いた時刻より新しい方向へは読まない（10分ぶんだけ）。
- 対象の投稿がフォロー中の人の投稿でなければ、一覧には出ない（その時刻の位置までは読む）。スクロールは待ち時間（8秒＋15秒）で諦める。
- 自動で読み進めるのは10ページまで。それでも届かなければ、スクロールせずに一覧の先頭のまま。

## テスト

`FeedControllerAsyncRegressionTest`：
- `historyUntil` を渡すと、最初の履歴の取得の `until` がその時刻になり、ライブ購読を開かない。
- 止めて再開しても（手動更新を含む）、ライブ購読と差分取得を開かない。
- `resetToLatest` が false を返し、一覧を消さない。

## 確認

- 実機：フォローのタブ・プロフィール・スレッドのカードの「⋯」から開き、その投稿の位置までスクロールすること、上に少し新しい投稿が出ること、下へ読み進められること。
