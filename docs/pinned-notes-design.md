# 投稿の固定（ピン留め）の設計

## 目的

自分の投稿をプロフィールの先頭に固定できるようにする。ほかの人のプロフィールでも、その人が固定した投稿を先頭に出す。NIP-51 の kind 10001（Pinned notes）を使い、ほかのクライアントと同じリストを読み書きする。

## 決定事項

| ID | 内容 |
| --- | --- |
| P1 | 保存先は NIP-51 kind 10001。公開の `e` タグで持つ。書き換えるときは、知らないタグと `content`（暗号化された非公開項目）を残す |
| P2 | 固定できるのは自分の kind 1 だけ。投稿の「⋯」メニューに「プロフィールに固定」／「固定を解除」を出す |
| P3 | 新しく固定したものはタグの末尾に足す（NIP-51 の「古い順に追加」）。表示は逆順で、最後に固定したものを一番上にする |
| P4 | 固定は5件まで。6件目を固定しようとしたら、固定せずに案内を出す。ほかの人のリストが5件を超えていても、表示は新しい5件まで |
| P5 | 書き換えの前に、リレーから最新の kind 10001 を取り直す。どのリレーからも答えがなければ、書き換えずに失敗として知らせる（答えがないことを「リストが空」とみなさない） |
| P6 | 固定した投稿を削除したら、リストからも外す |
| P7 | 表示はプロフィールのヘッダーの中。1件を2行までのプレビューにし、残りは「ほか n 件」で開く。押すとスレッドを開く（2026-12-01 に「投稿」タブの先頭のカードから変更。`profile-journal-design.md` D5） |
| P8 | 見つからない投稿（削除済み・どのリレーにもない）は表示しない。自分のプロフィールでは「読み込めない固定投稿が n 件あります」と出し、まとめて解除できるようにする |
| P9 | 自分のリストは端末にも保存し、起動直後のメニュー表示（固定済みかどうか）とプロフィールにすぐ使う |

## データ

### kind 10001 の読み書き

純粋関数を `pin/PinnedNotes.kt` に置く。

```kotlin
/** タグから固定した投稿の id を古い順で返す。64桁の16進でないもの・重複は除く。 */
internal fun parsePinnedNoteIds(tags: List<List<String>>): List<String>

/** [previousTags] の `e` だけを [ids] で置き換え、他のタグは順番ごと残す。 */
internal fun buildPinnedNoteTags(previousTags: List<List<String>>, ids: List<String>, relayHint: (String) -> String?): List<List<String>>

internal sealed interface PinChange {
    data class Pin(val id: String) : PinChange
    data class Unpin(val ids: Set<String>) : PinChange
}

internal sealed interface PinChangeResult {
    data class Updated(val ids: List<String>) : PinChangeResult
    data object Unchanged : PinChangeResult        // すでに固定済み・すでに外れている
    data object LimitReached : PinChangeResult     // P4
}

internal fun List<String>.apply(change: PinChange, limit: Int = MAX_PINNED_NOTES): PinChangeResult
```

- `e` タグは `["e", id, relayHint]`。ヒントは投稿を受け取ったリレーが分かれば入れ、なければ2要素にする。
- 表示用の並び（新しい固定が先）は `ids.asReversed().take(MAX_PINNED_NOTES)`。

### 自分のリスト（`PinnedNotesStore`）

`AccountSession` が持つ。kind 10030 の同期（`EmojiPreferenceSync`）と同じく、取得と送信を transport に分けてテストで差し替える。

```kotlin
class PinnedNotesStore {
    /** 固定している id（古い順）。読み込み前は空。 */
    val pinnedIds: StateFlow<List<String>>
    /** 書き換え中の id。メニューを押せないようにする。 */
    val pendingIds: StateFlow<Set<String>>

    fun start()                                   // 端末の保存を読み、リレーから取り直す
    fun onAppForeground()                         // 前回から60秒以上たっていれば取り直す
    suspend fun change(change: PinChange): PinChangeOutcome
}
```

`change` の流れ（P5）：

1. `pendingIds` に入れる。表示は押した時点で切り替える（楽観的に更新）。
2. 自分の kind 10001 を取り直す。答えたリレーが1つもなければ、表示を戻して `Failed` を返す。
3. 取れた最新版（なければ空）に変更を当てる。`Unchanged` ならそのまま終わる。`LimitReached` なら表示を戻して返す。
4. 署名して、書き込みリレーへ送る。1つも受け付けなければ、表示を戻して `Failed` を返す。
5. 送れたら端末に保存し、`pinnedIds` を更新する。

- 同時に2つ押されても、取り直しから送信までを Mutex で1つずつ行う。
- 送信箱（送れなかったリレーへの再送）は作らない。固定は回数が少なく、失敗したら押し直せば足りる。

### 端末の保存

アカウントごとに `pinned_notes_v1_<pubkey>` へ、最後に取れた（または送った）kind 10001 のイベントを JSON で保存する（P9）。起動時はこれを先に出し、リレーの新しいほうで置き換える。

## 画面

### 投稿のメニュー

`NoteCardContent` の「⋯」メニューで、自分の kind 1 のときだけ、「よく使う操作」の末尾に出す。

- 固定していない：「プロフィールに固定」
- 固定している：「固定を解除」
- 書き換え中：押せない
- 結果はスナックバーで知らせる：「プロフィールに固定しました」「固定を解除しました」「固定できるのは5件までです」「固定を保存できませんでした」
  - ストアが結果の知らせ（`PinNotices`）を流し、`AppSessionCoordinator` のスナックバーで出す。リポストの完了表示（`RepostNotices`）と同じ形にする。メニューを閉じても結果が出せる。

ストアは `LocalAccountSession.current?.pinnedNotes` から取る。「まとめに追加」と同じく、画面ごとに callback を通さない。

削除（P6）：投稿の削除はどの画面でも `NoteDeletionService` を通り、成功すると `NoteDeletionSync.updates` に流れる。ストアがこれを購読し、固定している id なら `Unpin` を投げる。画面ごとの削除処理には手を入れない。

### プロフィール

（2026-12-01 改定）`UserProfileScreen` と `MyProfileScreen` のヘッダーの中（数の行の下）に `PinnedNotesHeaderSection` で出す。
以下の「返信数・リアクション」「カードの上の目印」は改定前のもの。ヘッダーでは本文のプレビューだけを出すため、
`PinnedNotesViewModel` は返信数・リアクション・作者のプロフィールを取らない。

- 自分のプロフィールは `PinnedNotesStore.pinnedIds` を使う。ほかの人のプロフィールは、その人の kind 10001 を取る。取得先は有効なリレーと、その人の kind 10002 の write リレー。
- 投稿本体は `EventByIdFetcher` でまとめて取る。kind 1 で、作者がそのプロフィールの人のものだけを出す（他人の投稿の id が入っていても出さない）。
- 返信数・リアクションは、検索結果と同じ `SearchResultEnricher` の仕組みで取る（共有の `EngagementStore` を使う）。
- カードの上に、リポストの「〜がリポスト」と同じ形で、ピンのアイコンと「固定された投稿」を出す。`NoteReferencePresentation` に `pinned: Boolean` を足す。
- 取得中は何も出さない（スケルトンも出さない）。取れた分から順に出す。

### 表示の速さとキャッシュ（2026-11-30 追加）

実機で、固定した投稿が遅れて出た。全部のリレーの応答（最長およそ9秒）を待ってから次へ進んでいたため。

- ほかの人の kind 10001 は、届いた版からすぐ使う。より新しい版が届いたら差し替える（`streamNewestPinList`）。
- 投稿本体は、届いたものから順に出す。「読み込めない」と数えるのは、全部のリレーが答え終わって無いと確かめられた分だけ（P8 のまま）。
- 固定リストと投稿本体を端末にキャッシュする（`PinnedNotesCache`）。リレーには何も送らない。
  - 人ごとに別のキーで保存し、最近保存した30人を超えたら古い人から捨てる。ログイン中のアカウントの分は捨てない。
  - プロフィールを開いた瞬間はキャッシュを出し、リレーから取れたリストで差し替える。最新のリストに無い投稿は、その時点で表示から消える。
  - 保存するのは、リレーからリストを取れたあとだけ。キャッシュを読んだだけの状態では上書きしない。
  - 返信数・リアクションは保存しない。キャッシュから出した投稿も、開いたあとで取る。

## 影響する場所

- `pin/PinnedNotes.kt`（新規）：タグの読み書きと変更の純粋関数
- `pin/PinnedNotesStore.kt`（新規）：自分のリストの取得・変更・保存、transport
- `account/AccountSession.kt`：ストアの起動・前面復帰・終了
- `ui/components/NoteCardContent.kt`：メニュー項目と「固定された投稿」の表示
- `ui/components/NoteCardModel.kt`：`pinned` を足す
- `ui/profile/PinnedNotesViewModel.kt`・`ui/profile/PinnedNotesSection.kt`（新規）：プロフィールの人のリストと投稿・反応の取得と表示
- `pin/PinnedNotesCache.kt`（新規）：固定リストと投稿本体の端末キャッシュ
- `ui/profile/UserProfileScreen.kt`、`ui/profile/MyProfileScreen.kt`：header に固定した投稿を足す
- `AppSessionCoordinator.kt`：固定の結果をスナックバーで出す
- 削除の後始末：ストアが `NoteDeletionSync.updates` を購読して解除する（削除の処理側は変えない）

## テスト（先に書く）

- タグ（`parsePinnedNoteIds`・`buildPinnedNoteTags`）：順番、重複、壊れた id、`e` 以外のタグと順番が残る、リレーヒントの有無。
- 変更（`apply`）：末尾に足す、すでに固定済み、解除、まとめて解除、5件の上限、上限ちょうどで解除はできる。
- 表示順：新しい固定が先、5件まで。
- ストア（偽の transport）：
  - 取り直した最新版に変更を当てる（端末の古い版で上書きしない）
  - どのリレーも答えないと送らずに失敗し、表示が戻る
  - 送信が全部失敗すると表示が戻る
  - `content` と知らないタグが残る
  - 2つ同時に押しても両方とも反映される
  - 起動時に端末の保存を先に出す
  - 固定している投稿の削除が流れてきたら解除する。固定していない投稿の削除では何も送らない
- プロフィールの読み込み：作者が違う投稿・kind 1 以外を出さない、見つからない id を数える。
- 実機：ほかのクライアント（kind 10001 に対応したもの）で固定した投稿が出ること、Torinos で固定したものがほかのクライアントに出ること。

## 実装で狭めたところ（2026-11-30）

- ほかの人の kind 10001 は、有効なリレーからだけ取っている。その人の kind 10002 の write リレーはまだ足していない。そこにしかないリストは出ない。
- 固定した投稿のカードは、検索結果と同じく、いいね・リポストのボタンを付けていない。タップでスレッドを開き、そこで操作する。

## 決めていないこと

- 5件という上限が妥当か（ほかのクライアントの上限は見ていない）。
- 「投稿と返信」タブにも出すか（今回は出さない）。
