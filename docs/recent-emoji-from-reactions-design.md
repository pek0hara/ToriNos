# 自分のリアクションから「最近使った」を作る設計

## 目的

絵文字ピッカーの「最近使った」を、ほかの端末やほかのクライアントで付けたリアクションでも揃うようにする。リレーにある自分の kind 7（リアクション）を読み、端末の中の記録と時刻順に混ぜて作る。新しいイベントは送らない。

## いまの仕組み

- ピッカーで絵文字を選ぶと `recordReactionUse`（`ui/components/CustomEmojiUi.kt`）が呼ばれる。リアクションのほか、投稿欄・チャンネル・グループの選択も同じ入口を通る。
- これが `EmojiPreferences.recordUse`（`emoji/EmojiPreferencesReducer.kt`）で、選んだものを先頭へ移す。最大 `MAX_RECENT_REACTIONS = 24` 件。
- 保存はアカウントごとの `StoredEmojiPreferences.recent`（`emoji/EmojiPreferencesStorage.kt`）で、端末の中だけ。使った時刻は持っていない。
- 同期の対象ではないので `revision` は進めない（kind 10030 とは別物）。

## 決定事項

| ID | 内容 |
| --- | --- |
| K1 | リレーの自分の kind 7 を読み、「最近使った」に混ぜる。リレーへは何も送らない |
| K2 | 端末の記録は残す。表示は端末の分を先に出し、リレーから取れた分を後から混ぜる |
| K3 | 各項目に使った時刻を持たせ、端末の分とリレーの分を時刻の新しい順に並べる |
| K4 | グループ（Buzz）のリアクション（`h` タグつき）は入れない。コミュニティの絵文字はコミュニティごとの「最近」で扱う（docs/buzz-emoji-reaction-design.md 4.7） |
| K5 | いいね（`+`・空）、低評価（`-`）、絵文字でない文字は入れない |
| K6 | 今のデフォルトのリアクションと同じものは、リレーの分からは入れない。デフォルトで送ったリアクションは「最近」に記録しない（docs/default-reaction-design.md R4）ため |
| K7 | リアクションの取り消し（kind 5）は見ない。一度使ったことに変わりはなく、取得も増やさない |
| K8 | 取得の失敗や 0 件で、端末のリストを消さない。リレーに無いことを理由に項目を削除しない |

## データ

### 使った時刻

`EmojiPreferences.recent: List<RecentReaction>` を `recentUses: List<RecentUse>` に置き換える。UI はこれまでどおり `recent` を読めるよう、派生プロパティを残す。

```kotlin
/** 「最近使った」の1件。[usedAt] は秒。時刻が分からない旧データは 0。 */
data class RecentUse(val reaction: RecentReaction, val usedAt: Long)

data class EmojiPreferences(
    // ...
    val recentUses: List<RecentUse> = emptyList(),
    /** リレーから取れた自分の kind 7 のうち、最も新しい created_at（秒）。まだ取れていなければ null。 */
    val reactionsFetchedUntil: Long? = null,
) {
    val recent: List<RecentReaction> get() = recentUses.map { it.reaction }
}
```

- `recordUse(reaction, usedAt = 今)` にする。時刻を引数で受け、テストで固定できるようにする。
- `RecentUse` は時刻の新しい順に並べて持つ。同じ `key` は1件にまとめ、新しいほうの時刻を残す。

### 保存

- `StoredRecentReaction` に任意項目 `usedAt: Long = 0` を加える。読めない・無いときは 0。
- `StoredEmojiPreferences` に任意項目 `reactionsFetchedUntil: Long? = null` を加える。
- 形式は v2 のまま。移行処理はいらない。
- 時刻 0 の項目（今ある記録）は、並び順を保ったまま一番後ろに回る。リレーから取れた分が先に来るが、古い記録も24件に収まる範囲で残る。

## 取得

### フィルター

```
{ "authors": [自分], "kinds": [7], "limit": 100, "since": reactionsFetchedUntil - 600 }
```

- `since` は、前回取れた一番新しい時刻から 10 分戻した値にする。時計のずれや、遅れて届いたイベントを取りこぼさないため。重なった分は混ぜるときに1件にまとまる。
- 初回（`reactionsFetchedUntil == null`）は `since` を付けない。
- 取得先は kind 10030 と同じ `fetchEventsFromRelays`（接続中のリレー）。1つのリレーが落ちていても、答えたリレーの分だけで進める。
- 購読 ID は `recent-reactions-<sessionId 末尾12>-<連番>` にする（50文字以内）。

### タイミング

- kind 10030 の同期（`EmojiPreferenceSync`）と同じタイミング：起動時と、前面に戻ってから `REFRESH_MIN_INTERVAL_MS`（60秒）以上たったとき。
- 処理は `RecentReactionSync` として分ける。10030 の取得が失敗しても止まらないように、逆も同じ。
- `EmojiPreferenceTransport` と同じ形で `RecentReactionTransport.fetchOwnReactions(pubkey, since)` を作り、テストで差し替える。

### 本文から絵文字を読む

純粋関数 `NostrEvent.toRecentReactionOrNull(): RecentReaction?` を作る。

| kind 7 の中身 | 結果 |
| --- | --- |
| `+`、空、`-` | 入れない（K5） |
| `h` タグがある | 入れない（K4） |
| `:shortcode:` で、同じ shortcode の `emoji` タグがある | `Custom(shortcode, url)`。既存の `toCustomReaction()` で読む |
| `:shortcode:` だが `emoji` タグが無い | 入れない（画像が分からない） |
| 絵文字を含む短い文字列 | `Unicode`。既存の `isUnicodeEmojiReactionContent()` で判定する |
| 絵文字を含まない文字列（「わかる」など） | 入れない（K5） |

- 「わかる😀」のような文字と絵文字の混在や、長い文字列も入れない。どこまで許すかは、実際のイベントを集めた結果（「テスト」参照）で決める。
- 画像 URL は `CustomEmoji.normalizedOrNull()` を通し、正規化できないものは捨てる。

### 混ぜ方

純粋関数 `mergeRecentUses(local, remote, defaultReaction, limit = 24)` を作る。

1. リレーの分から、今のデフォルトのリアクションと同じ `key` のものを除く（K6）。
2. 端末の分と合わせ、同じ `key` は時刻の新しいほうを残す。
3. 時刻の新しい順（同じ時刻なら端末の分を先）に並べ、上位 `limit` 件を残す。
4. `reactionsFetchedUntil` を、取れた分の最大の `created_at` と今の値の大きいほうに進める。取れなかったときは変えない。

- 取り込みは `CustomEmojiRepository` の端末側の更新として行い、`revision` は進めない。kind 10030 の取り込み（`applyRemote`）とは別の関数にする。
- 端末の分は消さない（K8）。端末の記録が24件で埋まっていても、時刻の新しい順で選び直すだけにする。

## 影響する場所

- `emoji/EmojiPreferences.kt`：`RecentUse`、`recentUses`、`reactionsFetchedUntil`
- `emoji/EmojiPreferencesReducer.kt`：`recordUse` に時刻、`mergeRecentUses`
- `emoji/EmojiPreferencesStorage.kt`：`usedAt` と `reactionsFetchedUntil` の保存
- `emoji/RecentReactionSync.kt`（新規）：取得・読み取り・取り込み
- `account/AccountSession.kt`：`RecentReactionSync` の起動と前面復帰
- `recent` を読んでいる UI（`EmojiPickerSheet`、`NoteEngagement`、`GroupChatScreen`）は派生プロパティのまま変えない

## テスト（先に書く）

- 読み取り（`toRecentReactionOrNull`）：`+`・空・`-`、`:code:` とタグの組み合わせ（タグなし・別の shortcode・壊れた URL）、Unicode 絵文字、結合絵文字（肌色・ZWJ・国旗）、文字だけ、文字と絵文字の混在、`h` タグつき。
- 混ぜ方（`mergeRecentUses`）：時刻順、同じ絵文字の重複、時刻 0 の項目の位置、24件の上限、デフォルトと同じものを除く、0件のときに端末の分が残る、`reactionsFetchedUntil` の進め方。
- 保存：`usedAt` が無い旧データを読める、保存して読み直すと時刻と取得位置が残る。
- 同期（`RecentReactionSync`、偽の transport）：初回は `since` なし、2回目は `since` つき、取得失敗で何も変えない、10030 の失敗と独立して動く。コルーチンのテストは `runCurrent` で進める。
- 実際のイベント：公開リレーから kind 7 を集めて `toRecentReactionOrNull` に通し、他のクライアントの形式（Damus の 🤙、文字のリアクション、`emoji` タグの書き方）で取りこぼしや誤判定がないか確かめる。混在文字列をどこまで許すかもここで決める。
- 実機：起動時の通信量と時間を測る（100件の kind 7 でどれくらい増えるか）。

## 実際のイベントでの確認（2026-11-30）

公開リレー（relay-jp.nostr.wirednet.jp、r.kojira.io、relay.primal.net）の kind 7 を 913 件集めて `toRecentReactionOrNull` に通した。

- 例外は 0 件。
- カスタム絵文字は、`emoji` タグのあるものがすべて `Custom` になった。
- Unicode 絵文字（⭐、🤙、🎖️、❤️、😵‍💫 など）はすべて `Unicode` になった。
- 入らなかったのは `+`（391 件）、空、`::eyes::`（壊れた shortcode）、🙂‍↕️ を数百個並べたもの。いずれも意図どおり。
- 文字だけのリアクションや、文字と絵文字の混在は、今回の標本には無かった。

これを受けて、混在文字列は入れず、長さは 16 文字（UTF-16）までとする今の判定のままにする。

## 決めていないこと

- ピッカーの「最近」ボタン（改善案1）は別の作業にする。この設計はデータの作り方だけを扱う。
