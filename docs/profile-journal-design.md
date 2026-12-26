# プロフィールにジャーナルを出す設計

作成日: 2026-12-01
状態: S1〜S6 実装済み（2026-12-01、iOS 実機で確認）。実装で設計から変えた点は「実装で変えた点」の章

## 目的

プロフィールの投稿一覧を、カレンダーで日付をたどれるジャーナルに置き換える。
上部のプロフィールは畳めるようにし、その下に今のジャーナル（カレンダー・種類チップ・日ごとの一覧）をほぼそのまま出す。
自分のプロフィールと他人のプロフィールで同じ表示にする。

## 決定事項

| ID | 内容 |
| --- | --- |
| D1 | プロフィールの下半分は `JournalScreen` の中身を切り出した `JournalBody` を使う。行の出し方・取得・日付移動・件数はジャーナルと同じ |
| D2 | 自分・他人とも、プロフィールのジャーナルは「その人1人」のジャーナル（`targetPubkey` = その人）。人の選択（メンバーバーとその開閉ボタン、メンバー追加シート）は出さない |
| D3 | 種類は全部選べる（投稿・リポスト・返信・したいいね・もらったいいね）。他人の「したいいね」も出す。コードは 24d83c9 で制限が外れているので、`journal-refactor-design.md` 0.1・0.2 の記述だけ直す |
| D4 | 取得は今のジャーナルと同じく選択中のリレー1つ（`RelayStore.selectedMemoRelayUrl`）。プロフィールにもリレーの切り替えを置く |
| D5 | 固定した投稿はプロフィールのヘッダーの中に出す。ヘッダーを畳むと一緒に隠れる |
| D6 | 「投稿 / 投稿と返信」のタブはなくす（種類チップで代わりになる）。プロフィール用の `FeedViewModel` も使わない |
| D7 | 他人のプロフィールの「ジャーナル」リンク（`ProfileJournalLink`）と `UserJournalRoute` はなくす |
| D8 | ボトムナビの「ジャーナル」タブは残す。メンバーを足してまとめて見る画面として今のまま使う |

## 画面

```
広げた状態                       畳んだ状態
┌──────────────────────┐        ┌──────────────────────┐
│ バナー        ⚙      │        │ ← (●) ペコ      ⚙   │ ← CompactProfileHeader
│ (●) ペコ   [フォロー] │        ├──────────────────────┤
│ @ぺ · npub…          │        │ ‹ 2026年11月 ›       │ ← 週に畳んだカレンダー
│ 自己紹介              │        │ 日 月 火 水 木 金 土  │   （さらに読み進めると隠れる）
│ 135 / 103 / 6        │        │ 📝29 🔁14 💬3 ♥↗ ♥↙ │
│ 📌 固定した投稿 2件   │        │ 11月30日(月)・5件    │
├──────────────────────┤        │ 一覧                  │
│ リレー ▾  ‹ 2026年11月 › │    │                      │
│ 日 月 火 水 木 金 土  │ ← 開いた直後は週に畳んだ状態（今のジャーナルと同じ）
│ 📝29 🔁14 💬3 ♥↗ ♥↙ │
│ 11月30日(月)・5件    │
│ 一覧                  │
└──────────────────────┘        └──────────────────────┘
```

### 固定した投稿（D5）

固定は最大5件（`pinned-notes-design.md` P4）。全部を投稿カードで出すと、ヘッダーだけで画面が埋まる。
ヘッダーの中では1件を1〜2行のプレビューで出し、押すとスレッドを開く。
2件目以降は「ほか n 件」で開く。読み込めない固定投稿の案内（P8）はこれまでどおり出す。
各行にエンゲージメントは出さない。「投稿タブだけに出す」という P7 は、この設計で「ヘッダーに出す」に変わる。

### リレー（D4）

ジャーナルのタブでは、上のバーに `RelaySelector` を置いている。プロフィールの上のバーはプロフィール用なので、
`JournalBody` のカレンダーの見出しの左に、小さいリレーの切り替えを出す（`showRelaySelector` 引数）。
他人の投稿は、選択中のリレーにないことがある。一覧が空のときは「このリレーには見つかりませんでした」と出し、
リレーの切り替えへ案内する。リレーから答えがないことを「投稿なし」と言い切らない。

## 構造

### `JournalBody` の切り出し（S1）

`JournalScreen` の `Scaffold` と上のバーを除いた部分（カレンダー〜一覧、状態の保持、スクロール位置の調整、
`JournalCalendarCollapseConnection`）を `JournalBody` に移す。`JournalScreen` は上のバーと `JournalBody` を並べるだけにする。

```kotlin
@Composable
internal fun JournalBody(
    viewModel: JournalViewModel,
    stateKey: Any,                           // rememberSaveable の鍵（今の accountKey, targetPubkey）
    showMemberControls: Boolean,             // false ならメンバーバー・シートを出さない（D2）
    showRelaySelector: Boolean,              // プロフィールでは true（D4）
    headerCollapse: JournalHeaderCollapse?,  // プロフィールのヘッダーを畳む連動（後述）。タブでは null
    onFooterHiddenChange: (Boolean) -> Unit,
    onOpenThread: (String) -> Unit,
    onReply: ((NostrEvent, String) -> Unit)?,
    onUserClick: (String) -> Unit,
    ownPubkey: String?,
    onOpenRelaySettings: () -> Unit,
)
```

上のバーにあるメンバー・フィルターの開閉ボタンは `showKindFilter` / `showMemberBar` を書き換えている。
そのためこの2つの状態は `JournalBody` の外（呼び出し側）で持ち、引数で渡す。
プロフィールでは種類チップを常に出す（開閉ボタンを置かない）。

### ViewModel のキー

今のタブは `"journal-${accountKey}"`（accountKey = 自分の pubkey）、`UserJournalRoute` は `"journal-$targetPubkey"` を使っている。
自分のプロフィールで `targetPubkey` = 自分にすると、タブと同じキーになり、別の設定（タブは `targetPubkey = null`）の ViewModel を取り違える。
そこでプロフィールでは `"profile-journal-$pubkey-$ownerKey"` を使う。

### 画面の組み立て

```
Scaffold
└ Column
   ├ ProfileCollapsibleHeader   … 広げた形（バナー・情報・数・固定）と CompactProfileHeader を、畳み具合で切り替え
   └ JournalBody(headerCollapse = …)
```

ヘッダーは今は `LazyColumn` の item だが、一覧の外に出す。
`ProfileTimelineWithCollapsingHeader` と `calculateProfileCollapseProgress` は、一覧の位置ではなく畳み具合から進み具合を出すように変える。

## 畳み方

畳む対象は2つあり、それぞれの役割を分ける。

| 対象 | 畳み方 | 担当 |
| --- | --- | --- |
| プロフィールのヘッダー | スクロール量に合わせて連続で縮む（よくある「縮む上のバー」） | 新しい `ProfileHeaderCollapseConnection` |
| カレンダー・種類チップ・フッター | 今のまま。24dp 動いたら切り替える | 既存の `JournalCalendarCollapseConnection` |

ヘッダーは高さが大きい（固定を含めると画面の半分を超えることもある）。切り替え式にすると、一覧が一気に数百dp跳ぶので連続にする。
カレンダーは今の動きを変えない。

### スクロールの順番

`nestedScroll` はヘッダー用を外側、カレンダー用を内側に付ける。

- 下へ読み進める（`available.y < 0`）
  1. 外側の `onPreScroll` が、ヘッダーが畳み切るまで量を使う。この間は一覧が動かない。
  2. 畳み切ったら一覧が動く。カレンダー用の `onPostScroll` が今のとおり週の表示にし、さらにチップとフッターを隠す。
- 上へ戻す（`available.y > 0`）
  1. 一覧が動き、カレンダー用が今のとおりカレンダーを出す。
  2. 一覧が先頭に着いて余った量を、外側の `onPostScroll` がヘッダーを広げるのに使う。
- 先頭での引っ張り：今はカレンダー用の `onPreScroll` が「先頭でカレンダーが畳まれていたら広げる」に使っている。
  `onPreScroll` は外側から先に呼ばれるので、広げる順は「ヘッダー → カレンダー → プルで更新」になる。
  ヘッダーを広げ切ってから余りがカレンダーへ届き、カレンダーも広がっているときだけプルで更新が動く。
  （S2 で Compose 1.12 の `NestedScrollNode` の順を確認し、当初の「カレンダーが先」から改めた）
- 慣性：`onPreFling` / `onPostFling` は今の慣性スクロールのまま流す。指を離したときにヘッダーが途中なら、近いほうへ寄せる（途中で止めない）。

### 一覧が短いとき

1画面に収まる一覧や、空のメッセージ（`JournalMessage` の `LazyColumn`）でも、ヘッダーは畳めるようにする。
Compose 1.12 の `Scrollable` はドラッグを受けると、一覧が動けるかに関係なく `dispatchPreScroll` を呼ぶ（`performScroll`、S2 で確認）。
そのため指では畳める。マウスはドラッグを受けず、ホイールは別の経路なので、Web 版のために畳んだ形のバー・広げた形の端を押して切り替える操作も付ける。
`listAtTop` は、一覧・空のメッセージ・スケルトンのどれが出ているかで変わるため、`JournalBody` から渡す（一覧以外は先頭とみなす）。

### 状態の保持

ヘッダーの畳み具合（px）は `rememberSaveable(pubkey)` で持つ。スレッドから戻ったときに、見ていた状態のまま戻す。

## ほかの画面との関係

### プロフィールのドロワー

プロフィールは左から出るドロワーで開くことが多い。開いている間は、左へのスワイプでドロワーが閉じる。
`JournalBody` の `journalHorizontalSwipe`（左右スワイプで日付・月の移動）を一覧全体に付けると、左へのスワイプがドロワーより先に使われ、閉じられなくなる。
そこでプロフィールでは、横スワイプでの日付移動をカレンダーの部分だけにする（`swipeArea` 引数）。一覧の上の左スワイプはドロワーに届く。
（その後変えた。「実装で変えた点」の横スワイプ）
ジャーナルのタブは今のまま一覧全体で受ける。

### フッター

`onFooterHiddenChange` はジャーナルタブのときだけフッターを隠している（`AppSessionCoordinator` の `journalFooterHidden`）。
プロフィールはフッターと連動させない（何もしない関数を渡す）。

### 長くバックグラウンドにいたとき

今のプロフィールは `longBackgroundResetRequest` でフィードを最新に戻している。
プロフィールのジャーナルは、この合図で選択日を今日に戻して取り直す（`goToToday` + `refresh`）。

### まとめ選択（Matometr）

`ProfileTimelineWithCollapsingHeader` には、選択中だけ畳んだヘッダーと選択バーを固定で出す分岐がある。これは残す。
選択中はヘッダーを畳んだ形に固定する。

## 消すもの

- `ProfileTimelineTab` と、プロフィールのタブ行。
- `UserProfileScreen` / `MyProfileScreen` の `FeedViewModel`（`user-feed-*` のキー）と `NoteTimeline` の呼び出し。
- `UserJournalRoute`、`onOpenJournal`（`UserProfileScreen`・`ProfileHeader`・`AppSessionCoordinator` の2か所）、`ProfileJournalLink`。
- `pinnedNotesItems`（`LazyListScope` 用）。ヘッダー用の固定表示に置き換える。

## 段階

各段階でビルドとテストが通る状態にする。挙動の変更は S3 以降に集める。

| 段階 | 内容 | 挙動 |
| --- | --- | --- |
| S1 | `JournalBody` を切り出す。`showMemberControls`・`showRelaySelector`・`swipeArea`・開閉状態を引数にする | 変えない |
| S2 | `ProfileHeaderCollapseConnection` と畳み具合の純粋な計算（`ProfileHeaderCollapse`）を作り、テストで固める。動かない一覧で `dispatchPreScroll` が呼ばれるかを確かめる | 変えない（まだ使わない） |
| S3 | 固定した投稿のヘッダー用表示を作る | 変えない（まだ使わない） |
| S4 | `UserProfileScreen` をヘッダーと `JournalBody` の構成に置き換える。タブ・`FeedViewModel`・`onOpenJournal`・`UserJournalRoute` を消す | 変わる |
| S5 | `MyProfileScreen` を同じ構成にする | 変わる |
| S6 | `journal-refactor-design.md` の「したいいね」の記述、`pinned-notes-design.md` P7、`app-requirements.md` のプロフィールの節を直す | 文書だけ |

## テスト

純粋処理は commonTest で固める。

- `ProfileHeaderCollapse`
  - 下向きの量は、畳み切るまでヘッダーが使い、残りを返す。
  - 上向きの量は、一覧が先頭のときだけヘッダーが使う。先頭でなければ使わない。
  - ヘッダーの高さが変わったとき（固定の読み込み・自己紹介の展開）に、畳み具合を範囲内に収める。
  - 指を離したときに、近いほうへ寄せる。
- 先頭の引っ張りの順番：ヘッダーが先、次にカレンダー、最後にプルで更新。
  ヘッダー側の判定は `ProfileHeaderCollapseMath` に出してテストする（`JournalCalendarCollapseTracker` と同じやり方）。
- 固定のヘッダー表示：0件・1件・5件・読み込めないものがあるときの行の組み立て。
- ViewModel のキー：自分のプロフィールとジャーナルタブで別のインスタンスになる。
- `JournalController` を `targetPubkey` = 自分で作ったとき、メンバーを読み込まず、全種類を取得できる。

実機で確かめること（Android・iOS シミュ・Web）

- ドロワーで開いたプロフィールで、一覧の上の左スワイプでドロワーが閉じ、カレンダーの上の左右スワイプで日付が動く。
- ヘッダーを畳み・広げる途中で一覧が跳ばない。スレッドから戻ったときに畳み具合と一覧の位置が保たれる。
- 他人のプロフィールで、選択中のリレーにない人を開いたときに空の案内とリレーの切り替えが出る。
- iOS では、ヘッダーの縮みとアクセシビリティの同期で重くならないか（`ios-compose-a11y-keepfocus-scroll-lag` の計測方法で比べる）。

## 実装で変えた点（2026-12-01、iOS 実機で確認しながら）

| 項目 | 設計 | 実装 |
| --- | --- | --- |
| ヘッダーの上のドラッグ | 一覧の nested scroll だけで畳む | ヘッダーが長いと一覧が画面の外に出て畳めなかった。プロフィール全体に「自分では動かない縦スクロール」（`rememberScrollableState { 0f }`）を付け、ヘッダー・カレンダー・チップの上のドラッグも同じ connection へ渡す。慣性も同じ経路で効く |
| 先頭での引っ張りの順 | カレンダー → ヘッダー → プルで更新 | `onPreScroll` は外側から先に呼ばれるので、ヘッダー → プルで更新。プロフィールではカレンダーを引っ張りで広げない（下記） |
| カレンダー・チップの畳み（プロフィール） | ジャーナルのタブと同じ（上へ戻すと全部出す） | `JournalBody(expandOnScroll = false)`。下へ読み進めるとカレンダーを週にしチップを隠すが、上へ戻しても出さない。チップはヘッダーを広げたときに出し直す。カレンダーは押したときだけ広げる。ヘッダーを畳み切ったらカレンダーも週にする（`collapseCalendarRequest`）。空の月でも月全体に広げない（`expandCalendarWhenEmpty = false`） |
| リレーの切り替え（D4） | カレンダーの見出しの左 | 名前を常に出すほどの場所がないので、一覧の見出し（「この月・n件」）の右にアイコンのボタン（`RelayMenuButton`）。押すと `RelaySelector` と同じプルダウン（`RelaySelectorMenu` に切り出した）を出す |
| 開く月 | 今月 | 今月を取り終えて空なら、一度だけ選択中のリレーで最後に書いた月へ移る（`JournalController(openLatestActiveMonthWhenEmpty = true)`、`JournalFetchPlanner.latestBefore`）。取り終えなかったら空と決めつけず移らない。探している間に利用者が月を動かしたらそちらを優先する |
| 固定した投稿（D5） | 1件を1〜2行、「ほか n 件」 | 2行まで。「ほか n 件」はその場で広げ、「閉じる」で戻す。`PinnedNotesViewModel` は返信数・リアクション・作者のプロフィールを取らない（表示に使わないため） |
| 月の一覧が出るまで（ジャーナル全体） | 範囲外 | 計測で、選択中のリレーにない参照先を1件探すために遅いリレーを待ち、月の一覧が5秒出ないことがあった。参照先の取得を `fetch`（選択中のリレー）と `fetchElsewhere`（ほかのリレー）に分け、一覧は前者だけ待つ。後者は裏で続け、届いたものからプレビューを埋める。問い合わせ中の ID は重ねて聞かない |
| 読み進めたときのカレンダー（2026-12-27、ジャーナルのタブも同じ） | 週の行を残す | 週の行も隠し、年月の見出しだけにする（`JournalChromeState.isCalendarVisible`）。タブは上へ戻すと広がり、プロフィールはヘッダーを広げると週の行が戻る。週の行にあった取っ手も隠れるので、その間は見出しを押すと広がる（ふだんの日・月の切り替えはしない） |
| 横スワイプ（プロフィール、`74bd95f`） | カレンダーの部分だけで受ける（`swipeArea`） | ジャーナルのタブと同じく一覧の上でも受け、`swipeArea` はなくした。次の日・月へ移れないとき（今日・今月）の左スワイプだけは受けずに渡すので、ドロワーが閉じる。過去の日・月を見ている間の左スワイプは、次の日・月へ移る |

## 残っていること

- プロフィールを開くたびにバッジを有効なリレー全部へ取りに行っている件は、`badge-feature-design.md` 15章で削除の確認を中心に減らした。
- 投稿カードが本文1行でも縦に長い、種類チップが画面幅からはみ出す、など見た目の手入れ。
