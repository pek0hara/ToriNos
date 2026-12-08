# プッシュ通知基盤を Cloudflare の無料枠で動かす設計

## 1. 目的

`docs/push-notification-durable-object-design.md`（以下「元の設計」）の通知基盤を、Workers Free プランの範囲で動かす。

方針（2026-12-07 に決定）:

- 元の設計と同じく、Durable Object（以下 DO）1個がリレーに常時接続する。リレーは `wss://yabu.me/v2` から始め、のちに3つにした（17章）。
- iOS も Android も FCM HTTP v1 で送る。iOS へは Firebase が APNs に中継する。サーバーは APNs を直接扱わない。

この文書は元の設計との違いだけを書く。書いていない部分（API、NIP-98 の検証、購読の分割、カーソルの重複区間、接続のローテーション、通知判定、通知の中身に本文を入れないことなど）は元の設計に従う。

## 2. 無料枠の制限（2026-12-07 に Cloudflare のドキュメントで確認）

| 項目 | 無料枠 | この設計での見込み |
|---|---|---|
| DO の稼働時間 | 13,000 GB-s/日 | 常時1個で 86,400秒 × 0.128GB ≈ 11,059 GB-s/日（約85%） |
| DO へのリクエスト | 100,000/日 | API・Alarm・Cron で数百/日。外向き WebSocket の受信が数えられるかは未確認（13章） |
| DO の SQLite 書き込み | 100,000 行/日 | 通知1件あたり約6行（6章）。インデックスの更新も行数に入る |
| DO の SQLite 読み込み | 5,000,000 行/日 | 問題にならない |
| DO の保存容量 | 1 DO あたり 1GB、合計 5GB | 端末数千件なら数 MB |
| Worker のリクエスト | 100,000/日 | 登録 API と Cron |
| Worker・Cron の CPU 時間 | 1回 10ms | NIP-98 の署名検証が収まるか測る |
| 外部への通信 | 1回の呼び出しで 50 件 | FCM への送信は1回40件までに区切る |
| Cron Trigger | 5個 | 1個使う |
| Queues | 10,000 操作/日、保持24時間 | 使わない（5章） |
| KV の書き込み | 1,000/日 | 使わない |

無料枠を超えると、その日の残り（UTC 0時、日本時間 9時まで）はその機能が失敗する。DO の稼働時間を超えると通知がすべて止まる。

## 3. 元の設計から変えること

| 元の設計 | 無料枠での扱い | 理由 |
|---|---|---|
| Queue と Push Delivery Worker | 使わない。DO が SQLite の outbox から FCM に直接送る | Queues の 10,000 操作/日では約3,300通知/日が上限になる。DO はもともと起きているので、送信で稼働時間は増えない |
| APNs と FCM の2系統 | FCM だけ | 方針どおり。APNs の JWT と HTTP/2 が要らなくなる |
| `event_dedup` テーブル | メモリ上の直近イベント ID の集合に置き換える | 書き込み行数を減らす。DO が作り直されても、送った行を10分残すので outbox の主キーで二重送信を防げる |
| `delivery_dedup` テーブル | outbox の主キー `(event_id, device_id)` で兼ねる | 同上 |
| カーソルをイベントごとに更新 | 30秒に1回までにまとめて書く | 同上。重複区間120秒があるので、30秒の遅れは問題ない |
| 必要に応じてシャードを増やす | 無料枠ではできない | DO を2個常時動かすと 22,118 GB-s/日で枠を超える。必要になったら Workers Paid に移り、元の設計に戻す |

DO の稼働時間は**アカウント全体で** 13,000 GB-s/日なので、このアカウントでほかの DO を動かさない。テスト用の環境は `wrangler dev` のローカルで動かし、Cloudflare 上に2個目の Watcher を置かない。

## 4. 全体構成

```text
[ToriNos iOS / Android]  ← Firebase Messaging で FCM トークンを得る
          |
          | POST /v1/devices など（NIP-98）
          v
[API Worker]  ─ Cron（5分ごと）: Watcher に ensureRunning() を呼ぶ
          |
          | RPC
          v
[RelayWatcher DO: 1個だけ]
          |-- SQLite: devices / preferences / relay_cursors / auth_dedup / delivery_outbox
          |-- メモリ: 直近のイベント ID、FCM のアクセストークン
          |
          |-- 外向き WebSocket（リレーごとに通常1本、切り替え中のみ2本） → RELAY_URLS の各リレー（17章）
          |
          `-- fetch → FCM HTTP v1 → (Android) / APNs 経由 (iOS)
```

Cron は見張り役で、DO がデプロイや障害で止まったあとに Alarm が残っていなかった場合でも、5分以内に接続を戻す。`ensureRunning()` はつながっていれば何もしない。

## 5. 送信（outbox から FCM へ）

### 5.1 流れ

1. WebSocket で EVENT を受けたら、メモリ上の集合で重複を除き、通知先の端末を求める（元の設計の10章）。
2. 端末ごとに `delivery_outbox` へ `INSERT OR IGNORE` する（1回のトランザクション）。
3. 送信処理を起こす。送信処理は同時に1つだけ動かし、すでに動いていれば印だけ付けて戻る。
4. 送信処理は `sent_at IS NULL AND next_attempt_at <= now` の行を最大40件読み、FCM に並列で送る。
5. 結果で行を更新する（5.3）。まだ送る行が残っていれば Alarm を「今」に設定して、次の呼び出しで続ける。

1回の呼び出しで外部への通信は 50 件までなので、40件で区切り、WebSocket の作り直しなどに残りを使えるようにする。

### 5.2 FCM のメッセージ

```json
{
  "message": {
    "token": "<FCM トークン>",
    "notification": { "title": "ToriNos", "body": "投稿にリアクションがありました" },
    "data": {
      "type": "reaction",
      "eventId": "hex-event-id",
      "author": "hex-pubkey",
      "target": "hex-pubkey",
      "relay": "wss://yabu.me/v2"
    },
    "android": { "collapse_key": "<eventId>" },
    "apns": { "headers": { "apns-collapse-id": "<eventId の先頭64文字>" } }
  }
}
```

- 文言は種別と `locale` から固定の文で作る（元の設計の11章）。本文・名前・画像は入れない。
- `target` は通知を受けたアカウントの pubkey。複数アカウントでログインしているときに、アプリがどのアカウントの通知か分かるようにする。
- `apns-collapse-id` は64バイトまでなので、イベント ID（64文字）がそのまま入る。

### 5.3 応答ごとの扱い

| FCM の応答 | 扱い |
|---|---|
| 200 | `sent_at` を入れる。行は10分後の掃除で消す |
| 404 `UNREGISTERED`、400 `INVALID_ARGUMENT` でトークンが原因のもの | 端末を無効にし、その端末の送信待ちの outbox 行を削除する |
| 429、5xx、タイムアウト | `attempts` を増やし、`next_attempt_at` を 30秒・2分・10分・30分の順に延ばす。5回失敗したら削除して数だけ記録する |
| 401 | アクセストークンを捨てて作り直し、1回だけすぐに送り直す |
| それ以外の 4xx | 削除して数だけ記録する |

古い通知は意味が薄いので、`created_at` から1時間を過ぎた行は送らずに削除する。

### 5.4 FCM のアクセストークン

サービスアカウントの JSON を Worker Secret `FCM_SERVICE_ACCOUNT` に置く。RS256 の JWT を WebCrypto で署名し、`https://oauth2.googleapis.com/token` でアクセストークンに換える。トークンは DO のメモリに持ち、期限の5分前に作り直す。DO が作り直されたときだけ取り直しになる。

## 6. SQLite

元の設計の7章から、次のように変える（実装は `server/push/src/watcher.ts` の `SCHEMA`）。

```sql
-- 削除: preferences（devices の列にまとめる）, event_dedup, delivery_dedup

CREATE TABLE devices (
    device_id         TEXT PRIMARY KEY,
    pubkey            TEXT NOT NULL,
    platform          TEXT NOT NULL CHECK (platform IN ('ios', 'android')),
    push_token        TEXT NOT NULL,          -- UNIQUE にしない（下の注を参照）
    locale            TEXT NOT NULL DEFAULT 'ja-JP',
    notify_mentions   INTEGER NOT NULL DEFAULT 1,
    notify_replies    INTEGER NOT NULL DEFAULT 1,
    notify_reactions  INTEGER NOT NULL DEFAULT 1,
    notify_reposts    INTEGER NOT NULL DEFAULT 1,
    enabled           INTEGER NOT NULL DEFAULT 1,
    created_at        INTEGER NOT NULL,
    updated_at        INTEGER NOT NULL,
    last_seen_at      INTEGER NOT NULL
) WITHOUT ROWID;
CREATE INDEX devices_pubkey_idx ON devices(pubkey);
CREATE INDEX devices_token_idx ON devices(push_token);

CREATE TABLE relay_cursors (
    relay_url      TEXT PRIMARY KEY,
    covered_until  INTEGER NOT NULL,          -- 15章を参照
    updated_at     INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE auth_dedup (
    event_id    TEXT PRIMARY KEY,
    expires_at  INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE delivery_outbox (
    event_id         TEXT NOT NULL,
    device_id        TEXT NOT NULL,
    payload_json     TEXT NOT NULL,   -- FCM トークンは入れない。送るときに devices から読む
    attempts         INTEGER NOT NULL DEFAULT 0,
    next_attempt_at  INTEGER NOT NULL,
    sent_at          INTEGER,         -- 送れたら入れる。NULL の行だけが送信待ち
    created_at       INTEGER NOT NULL,
    PRIMARY KEY(event_id, device_id)
) WITHOUT ROWID;

CREATE INDEX delivery_outbox_due_idx ON delivery_outbox(next_attempt_at)
    WHERE sent_at IS NULL;
```

- `devices.platform` の値は `ios` / `android` のまま残す。送り方は同じだが、数を分けて見たいのと、将来 APNs に直接送る場合に使う。
- outbox に `state` を持たず、`sent_at` で送ったかどうかを表す。
- 送った行は10分残してから消す。再接続のときはカーソルの120秒前から購読し直し、カーソルの保存も最大30秒遅れるので、送ったイベントがもう一度届くことがある。そのときに主キーで弾くため。10分は余裕を持たせた値。
- `devices.last_seen_at` は再登録のときだけ更新する。送るたびには更新しない。アプリは起動時などに定期的に登録し直す（90日で消えるため）。
- 通知設定は `devices` の列にした。表を分けると、登録のたびに書き込みが2行になるため。
- `(platform, push_token)` を UNIQUE にしない。1台の端末で複数のアカウントにログインすると、同じ FCM トークンが pubkey ごとに登録されるため（15章）。

書き込み行数の見込み（インデックスの更新を含む）:

| 処理 | 行数 |
|---|---:|
| outbox への追加（表 + インデックス） | 2 |
| 送れたときの `sent_at` の更新（表 + 部分インデックスから外す） | 2 |
| 10分後の削除（表） | 1 |
| 通知1件あたり | 約5〜6 |
| カーソル（30秒に1回） | 約2,900/日 |
| Alarm での掃除・端末登録 | 数百/日 |

100,000 行/日から固定分を引くと、通知は**1日あたり約1.5万件**が上限の目安になる。送るのに失敗して再試行すると、1回につき2行増える。

## 7. Alarm

DO の Alarm は1つしか持てないので、次の予定のうち一番早いものに設定する。

- 接続のローテーション（8分ごと、元の設計の9.2）
- outbox の次の送信時刻
- 掃除（10分ごと）: 期限切れの `auth_dedup`、送ってから10分たった outbox、送れないまま1時間を過ぎた outbox、90日使われていない端末

Alarm の中でも外部への通信の 50 件制限は同じなので、ローテーションと送信は同じ呼び出しで合計が50件を超えないようにする。

## 8. CPU 時間

- Worker（登録 API）: 1回 10ms。NIP-98 の検証は、SHA-256（WebCrypto）とシュノア署名の検証1回。純粋な JavaScript の secp256k1 で収まるかをフェーズ1で測る。収まらなければ、署名検証を DO の RPC 側に移す（DO の CPU 制限は Worker より長い。13章で確かめる）。
- DO の EVENT 処理: JSON の解析、`p` タグの照合、イベント ID の再計算、シュノア署名の検証。署名検証は通知先が見つかったイベントだけに行う。リレー側で `#p` で絞っているので、ほとんどのイベントは通知先がある。
- 通知の中身には本文を入れず、アプリがイベントを取り直して表示するので、署名検証を省いても偽の通知が1件届くだけで済む。CPU が足りないときは検証を外せる設定にしておく。

## 9. 無料枠を超えないための見張り

- `GET /health` は API Worker だけで返す（元の設計の6.4）。
- 管理用の `GET /v1/admin/stats`（Secret `ADMIN_TOKEN` で保護）で、Watcher の接続状態、最後の EVENT・EOSE の時刻、カーソル、端末数、通知対象の pubkey 数、outbox の件数と一番古い行の時刻、DO が起動してからの件数（受信、署名不正、FCM の結果ごと）を返す。
- DO の稼働時間とリクエスト数は Cloudflare の GraphQL Analytics API で日に1回確かめる。最初の1週間は毎日見て、13章の未確認事項を埋める。
- 1日の通知が1万件を超えたら、Workers Paid に移ることを考える。

## 10. アプリ側

アプリ側の詳しい設計は別の文書にする。ここでは必要なものだけ挙げる。

- Firebase プロジェクトを作り、Android アプリ（`com.nostr.torinos`）と iOS アプリを登録する。Firebase に APNs の認証キー（.p8）を登録する。
- Android: `firebase-messaging` と google-services プラグイン。`FirebaseMessagingService` でトークンの更新を受ける。Android 13 以上は通知の許可を求める。
- iOS: Firebase Messaging を Swift Package で `iosApp` に入れる。Push Notifications と Background Modes（remote notifications）の権限を付ける。
- 共通コード: 端末 ID の生成と保存、NIP-98 で署名した登録・解除・設定変更の送信、アカウントの切り替え・ログアウトでの解除、通知をタップしたときの画面の開き方。
- Web 版は対象外。

## 11. リポジトリの置き場所と作り方

- `server/push/` に置く。TypeScript、`wrangler`、テストは `vitest` と `@cloudflare/vitest-plugin`（`@cloudflare/vitest-pool-workers` は名前が変わって非推奨になった）。
- テストは2種類。`test/*.test.ts` は Node で動く純粋な処理のテスト。`test/workers/*.test.ts` は workerd の中で Worker と DO を動かし、リレー・Google のトークン・FCM を `FakeNetwork` に差し替えて、登録から FCM への送信までを通す。
- 依存は `@noble/curves`（シュノア署名）と `@noble/hashes` だけにする。
- テストを先に書く。最初に書くもの:
  1. NIP-98 の検証（`u`・`method`・`payload`・時刻・再利用）
  2. EVENT から通知先と種別を求める処理
  3. outbox の重複防止と、FCM の応答ごとの扱い（`fetch` を差し替える）
  4. Alarm の次の時刻の求め方
- Cloudflare 上の Worker は1個（`torinos-push`）。DO クラスは `RelayWatcher`、`new_sqlite_classes` で作る（無料枠は SQLite の DO だけ使える）。

## 12. 段取り

1. **試作（ローカル）**: `wrangler dev` で Watcher を動かし、テスト用のアカウントにメンションを送って、FCM に送る直前までのログが出ることを確かめる。
   - 2026-12-07: 使い捨ての鍵で登録し、本物の yabu.me に接続して購読・EOSE・カーソルの更新までを確かめた。メンションを受けての確認はまだ（FCM の資格情報がないため）。
2. **フェーズ1（Cloudflare 上、端末は自分のものだけ）**: デプロイし、Android 実機で通知を受ける。CPU 時間・稼働時間・リクエスト数を1週間測り、13章を埋める。
3. **フェーズ2**: iOS（TestFlight）でも受ける。無効トークンの削除、接続のローテーション、やぶみの切断を試す。
4. **フェーズ3**: アプリの設定画面からのオプトイン、プライバシーポリシーへの追記、やぶみの運営者への相談（元の設計の14章）を済ませて公開する。

## 13. 確かめること

- 外向き WebSocket で受け取ったメッセージが、DO のリクエスト数（100,000/日）に数えられるか。数えられる場合、やぶみから届く EVENT の数が上限を決める。
- 無料プランで、DO の1回の処理の CPU 時間の上限がいくつか（Worker と同じ 10ms か）。
- 外向き WebSocket を持ったまま、DO が本当に1日中動き続けるか。稼働時間が見込みの 11,059 GB-s/日に近いか。
- Worker で NIP-98 のシュノア署名の検証が 10ms に収まるか。
- やぶみが許す1フィルターあたりの `#p` の数（元の設計の21章と同じ）。

## 14. 参照

- [Durable Objects の制限](https://developers.cloudflare.com/durable-objects/platform/limits/)
- [Durable Objects の料金](https://developers.cloudflare.com/durable-objects/platform/pricing/)
- [Workers の制限](https://developers.cloudflare.com/workers/platform/limits/)
- [Queues が無料プランで使えるようになった（2026-02-04）](https://developers.cloudflare.com/changelog/post/2026-02-04-queues-free-plan/)
- [Queues の制限](https://developers.cloudflare.com/queues/platform/limits/)
- [FCM HTTP v1 API](https://firebase.google.com/docs/reference/fcm/rest/v1/projects.messages)

## 15. 実装で決めたこと

- **カーソルは「見落としがないと言える時刻」にする。** 元の設計の「最後に受けたイベントの `created_at`」だと、イベントが来ない時間が長いと、再接続のたびに長い区間を読み直してしまう。そこで、購読が EOSE まで追いついていて接続が生きている間は、そのときの時刻を `covered_until` とする。再接続の `since` は `covered_until - 120秒` で、1時間より前には戻らない。
- **1時間より古いイベントは通知しない。** 長く止まったあとに古い通知がまとめて届くのを避ける。
- **リアクションとリポストは最後の `p` だけに通知する。** NIP-25 では最後の `p` が元の投稿の作者で、それより前の `p` はスレッドの参加者。kind 1 は `p` の全員に通知し、`mention` 以外の `e` タグがあれば返信とする。
- **端末 ID はアプリの「インストール×アカウント」ごとに作る。** 同じ端末でアカウントを2つ使うと、同じ FCM トークンが2つの pubkey に登録される。通知の `data.target` で、どのアカウント宛てかが分かる。同じ pubkey・同じトークンで別の端末 ID が登録されたら、古い方は再インストールの残りとして消す。
- **同じリクエストを同じ秒に2回署名すると、NIP-98 のイベント ID が同じになり、2回目は `401 {"error":"replay"}` になる。** アプリは再送するとき、1秒以上あけて署名し直す。
- **通知の対象が1人もいないときは、リレーにつながない。** DO が退避されて、稼働時間を使わない。
- **署名が不正なイベントは、重複除外の記録に入れない。** 偽物が先に届いても、本物が弾かれないようにする。
- **すでにある端末への操作は、登録済みの FCM トークンでも認める。** `DELETE /v1/devices/{id}`・`PATCH /v1/devices/{id}/notifications`・`PATCH /v1/devices/{id}/token` は、`Authorization: Nostr …` の代わりに `X-Push-Token` を付けてもよい。新しい登録（`POST`）は NIP-98 だけ。理由と使い方は `docs/push-notification-app-design.md` の3章。
- **Android の通知チャンネルは種類ごと。** FCM のメッセージに `android.notification.channel_id = push_<type>` を付ける。アプリは同じ名前のチャンネルを4つ作る。
- Worker のメインモジュールからは、ハンドラーと DO のクラスしか export できない（`wrangler deploy --dry-run` では見つからず、`wrangler dev` で起動に失敗した）。定数は `src/names.ts` に置く。

## 16. デプロイ手順

`server/push/` で行う。

1. `npm install`。npm 11 はインストール時のスクリプトを止めるので、`npm approve-scripts workerd esbuild` で許可する。
2. `npx wrangler login`。このアカウントでほかの DO を動かしていないことを確かめる（2章）。
3. `npx wrangler secret put FCM_SERVICE_ACCOUNT` に Firebase のサービスアカウントの JSON を、`npx wrangler secret put ADMIN_TOKEN` に十分長いランダムな文字列を入れる。
4. `npm test` と `npm run typecheck` が通ることを確かめてから `npx wrangler deploy`。
5. `GET /health` を確かめる。端末を登録するまでリレーにはつながない。
6. 手で試すときは `node scripts/nip98-request.mjs POST https://<ホスト>/v1/devices '<JSON>'`。`NOSTR_SECRET_HEX` を渡さなければ使い捨ての鍵で署名する。
7. `curl -H "authorization: Bearer <ADMIN_TOKEN>" https://<ホスト>/v1/admin/stats` で状態を見る。

## 17. 複数のリレーを見る（2026-12-07 に決定）

`wss://yabu.me/v2`・`wss://r.kojira.io`・`wss://relay-jp.nostr.wirednet.jp` の3つを見る。一覧は `wrangler.jsonc` の `RELAY_URLS`（カンマ区切り）で変えられる。利用者は多くて10人、ふだんは5人ほどの見込み。

- **DO は1個のまま、接続をリレーの数だけ持つ。** DO の料金は起きている時間で決まり、接続の数では決まらないので、稼働時間は1つのときと同じ。元の設計の「リレーごとに DO を分ける」は、無料枠では稼働時間が3倍になって上限を超えるので採らない。
- **リレーごとに独立させる。** 接続・張り替え・つなぎ直しの待ち時間・カーソル（`relay_cursors` の行）を `RelaySlot`（`src/relay-slot.ts`）がリレーごとに持つ。1つが落ちても、ほかのリレーの接続には触れない。
- **重複。** 同じイベントは、たいてい3つのリレーから届く。メモリ上のイベント ID で先に弾くので、署名の確認は1回で済む。遅れて届くもの（落ちていたリレーが戻って取り直した分）は、送信記録の主キーで弾く。そのため、送った行は10分ではなく**70分**残す。1時間より古いイベントはどのリレーから来ても送らないので、70分残せば必ず弾ける。
- **通知の `relay`。** 最初に届いたリレーを入れる。アプリはそこからイベントを取る。
- **張り替え。** 張り替えの間も古い接続は生きているので、新しい接続の `since` は30秒前で足りる（つなぎ直しのときは今までどおりカーソルの120秒前）。最初の接続のあと、リレーごとに40秒ずつ張り替えの時刻をずらす。1回の Alarm では、リレーを1つずつ順に張り替える。
- **カーソルの保存は60秒に1回。** リレーが3つになっても、書き込みは1つのときと同じくらいに抑える。
- **人数が少ないので省いたこと。** リレーに断られたとき（`CLOSED`）に、1つの購読に入れる pubkey の数を自動で小さくしてやり直す仕組みは作らない。10人分なら、どのリレーでも問題にならない。
- **確かめたこと。** 2026-12-07 に Mac から `wrangler dev` で、3つとも接続して EOSE を受けた。**Cloudflare 上から接続できるか（データセンターの IP を断るリレーがないか）は、デプロイの後に `/v1/admin/stats` の `relays` で確かめる。**
- 公開鍵は3つのリレーの運営者に見える。設定画面の説明とプライバシーポリシーに3つとも書き、相談も3か所にする。
