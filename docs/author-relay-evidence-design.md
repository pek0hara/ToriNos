# その人の投稿がどこにあるか: 3つの手がかりで選ぶ 設計

作成日: 2026-12-13
状態: 実装済み（2026-12-13、6章を除く）。単体テストのみ、実機での確認はまだ
関連: `feed-outbox-assignment-design.md`（振り分けと観測）、`relay-selection-outbox-design.md`（`AuthorRelayDirectory`）、
`profile-journal-relay-probe-design.md` 6章（リスト外のリレー）、`robust-to-failing-relays`

## 1. 背景

Damus で作ったアカウント（npub1n9r0p7…）で、フォローリストが読めず、プロフィールのジャーナルが空だった。

- kind:10002 は作成時（2025-07-05 10:08、最初の投稿の2時間前）の1つだけ。中身は relay.damus.io・nostr.land・nostr.wine・nos.lol で、**Damus の全体向けの既定と同じ**。
- 投稿は relay-jp.nostr.wirednet.jp・yabu.me・r.kojira.io にだけある。**Damus の日本向けの既定と同じ**。
- kind:3 も日本のリレーと索引リレー（purplepag.es・directory.yabu.me）にだけある。

Damus は日本向けの既定で投稿しながら、全体向けの既定で kind:10002 を公開し、そのまま更新しなかったと見られる。
もともと Damus を使っていた日本の人は同じ形になっている見込みが高い。

ほかのクライアント（Rabbit・nostter・Nostrism・Damus など）は日本語なら日本のリレーを足すが、
「kind:10002 が既定のまま古い」ことを見分けて補うものは見つからなかった（koteitan/nostr-research の調査）。

## 2. 方針

kind:10002 を「正解」ではなく**手がかりの1つ**として扱う。手がかりは3つ。

| 手がかり | 中身 | 今あるもの |
| --- | --- | --- |
| 宣言 | その人の kind:10002 | `writeRelayUrlsOf`、`RelayListEventCache` |
| 観測 | 宣言に無いのに投稿が実際にあったリレー | `OutboxRelayObservations`（フィードが学ぶ、30日） |
| おすすめ | 地域の既定のリレーと索引リレー | `RelayStore.defaults`、`OWN_FOLLOW_LIST_INDEXER_RELAYS` |

証拠の強さで使い分ける。

- 観測は「そこに本当にあった」ので強い。宣言と同じく読む先に入れる。
- 宣言は、**クライアントの既定と同じなら信用を下げる**。「宣言が無い」と同じ扱いにし、振り分けでは全リレーから読む。
- おすすめは、宣言だけでは見つからないときの探し先。探して見つかったら観測として覚える。

Damus の見分けは「宣言の信用を下げる規則」の1つで、ほかのクライアントの既定も表に足すだけで扱える。

## 3. 部品（`network/RelayEvidence.kt`、新設）

### 3.1 既定のままの宣言

```kotlin
/** クライアントが既定のまま公開する kind:10002 のリレーの組。順と末尾の `/` は問わない。 */
internal val CLIENT_DEFAULT_RELAY_LISTS: List<Set<String>>

/** [urls] がどれかのクライアントの既定と同じ組か。 */
internal fun isClientDefaultRelayList(urls: Collection<String>): Boolean

/** 振り分けに使う write リレー。既定のままの宣言なら空（分からない＝全リレーから読む）。 */
internal fun trustedWriteRelayUrlsOf(event: NostrEvent): List<String>
```

- 表に入れるのは、ソースで確かめた組だけ。今は Damus の全体向け（relay.damus.io・nostr.land・nostr.wine・nos.lol）。
- **完全に同じ組のときだけ**。1本でも足したり消したりしていれば、本人が手を入れた宣言として信じる。
- nostter の既定（nos.lol・relay.damus.io）のような2本の組は、本当にそれだけ使っている人と区別できないので入れない。

### 3.2 おすすめ

```kotlin
/** 宣言の外を探すときに足すリレー。ToriNos の既定のリレー（日本のリレーを含む）。 */
internal fun recommendedRelayUrls(): List<String>   // = RelayStore.defaults の URL

/** kind 0/3/10002 を集めている索引リレー。 */
internal val INDEXER_RELAYS = listOf("wss://purplepag.es", "wss://directory.yabu.me")
```

今の `ownFollowListQueryRelayUrls`（設定中＋既定＋purplepag.es）と `journalOutsideRelays` の既定は、これを使うよう置き換える。

## 4. 使うところ

### 4.1 振り分け（フォロー中フィード・ジャーナル・記事など）

`FollowedRelayDiscovery` の write リレーのキャッシュと `AuthorRelayDirectory.writeRelays` で、`writeRelayUrlsOf` を `trustedWriteRelayUrlsOf` に替える。
既定のままの人は候補が空になり、`assignAuthorsToRelays` の今の規則（3.2 の 2）で使用中の全リレーから読む。
自分の設定に nos.lol などを足している人でも、その人を nos.lol だけに割り当てて日本のリレーの投稿を落とすことがなくなる。

`FollowedRelayDiscovery` のキャッシュは取得時に計算済みの write リレーを持つので、キャッシュの版を上げて取り直す。

### 4.2 プロフィールのジャーナル

`profile-journal-relay-probe-design.md` 6章のとおり、リスト外（自分の読むリレー＋おすすめ）も尋ねる。加えて:

- **観測として覚える**: 問い合わせが終わり（`isComplete`）、自動で選んだのがリスト外のリレーなら、`OutboxRelayObservations` にその人とそのリレーを覚える（ログイン中だけ）。
  リスト外を選ぶのは、投稿があり、リストのどれよりも新しいか、リストのものが避けるものだったときだけ（同じならリストが先）なので、宣言とずれている確かな証拠になる。
  フォロー中フィードなどの振り分けが次から使う。

### 4.3 自分のアカウントのリレー設定（ログイン時の同期）

`RelayListSynchronizer.syncFromRelays` は、自分の kind:10002 を端末の設定へ反映し、リストに無いリレーを無効にする（`mergeRelayEntriesFromPublishedList`）。
既定のままの宣言でこれをすると、日本のリレーが無効になり、自分の投稿やフォローリストが見えなくなる（今回の不具合の入口）。

- 既定のままの宣言なら、リストのリレーを有効にするが、**今有効なリレーは無効にしない**。
- 公開済みの kind:10002 は書き換えない（勝手に書き換えない）。直すよう提案するのは 6章。

### 4.4 自分のフォローリスト

今の `ownFollowListQueryRelayUrls`（`FollowEventEditor.kt`）を、設定中＋`recommendedRelayUrls()`＋`INDEXER_RELAYS` にする（directory.yabu.me が増える）。

## 5. テスト

| 対象 | テスト |
| --- | --- |
| `isClientDefaultRelayList` | 順や末尾の `/` が違っても同じ組なら真。1本でも多い・少ないなら偽。空は偽 |
| `trustedWriteRelayUrlsOf` | 既定のままなら空。`read` の印だけを足した組は、write が既定と同じなので空。そうでなければ `writeRelayUrlsOf` と同じ |
| 振り分け | 既定のままの人は全リレー、ほかの人は今どおり（`AuthorRelayDirectory` の既存テストに足す） |
| ジャーナル | 覚えるのはリスト外を選び、問い合わせが終わったときだけ（`journalObservedOutsideRelay`） |
| 同期 | 既定のままの宣言では今有効なリレーを残す。ほかの宣言では今どおりリスト外を無効にする（`RelayStoreTest`） |

## 6. この先（今回はしない）

- **自分の kind:10002 を直す提案**: ログイン時に既定のままと分かり、おすすめのリレーに自分の投稿があれば「リレーリストを更新しますか」と聞く。
  承認されたら、投稿のあったリレーを足した kind:10002 を公開する（`updatePublishedRelayList`）。
- **他人の投稿に付いた場所の手がかり**（返信・引用のタグ、nprofile のリレー）を観測に入れる。付いていないことも多いので補助。
- 表に入れるほかのクライアントの既定。ソースで確かめてから足す。
