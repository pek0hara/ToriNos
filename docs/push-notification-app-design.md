# プッシュ通知のアプリ側の設計

## 1. 目的

`server/push/`（`docs/push-notification-free-tier-design.md`、以下「サーバーの設計」）から届く FCM の通知を、Android と iOS のアプリで受けて表示し、タップで該当の画面を開く。

決めたこと（2026-12-07）:

- iOS も Android も Firebase Messaging でトークンを得る。
- 1台で複数のアカウントにログインしているときは、通知をオンにした**すべてのアカウント**の通知を受ける。使っていないアカウント宛ての通知をタップしたら、そのアカウントに切り替えて開く。
- Web 版は対象外。
- リポジトリは公開なので、`google-services.json` と `GoogleService-Info.plist` はコミットしない。

## 2. 今の作り

- アカウントは `AccountSessionManager` で、同時に動くのはアクティブな1つだけ。署名器（`AccountSigner`）もアクティブなアカウントの分しか持たない。NIP-46 の署名器は、署名のたびにリモートの承認が要ることがある。
- 外から来たリンクは `pendingInvites`（`chat/ToriNosInviteLink.kt`）に預け、ログインの後に `AppSessionCoordinator` が取り出して開く。Android は `MainActivity.receiveAppLink`、iOS は `iOSApp.swift` の `onOpenURL` → `handleOpenUrl` から入る。
- スレッドは `ThreadRoute(eventId)` で開ける。通知タブは、リアクションやリポストの対象の投稿を自分で解決する（`docs/notification-target-resolution-design.md`）。
- iOS は Swift Package をまだ使っていない。`iosApp.entitlements` はある。Bundle ID は `com.nostr.torinos.app`。
- Android の `applicationId` は `com.nostr.torinos`。`POST_NOTIFICATIONS` の権限はまだない。

## 3. サーバーに足すもの：端末のトークンでの認証

使っていないアカウントの署名器は手元にないので、次のことが NIP-98 ではできない。

- FCM のトークンが変わったときに、使っていないアカウントの登録を新しいトークンに直す。
- ログアウトやアカウントの削除の後、オフラインだったり NIP-46 の署名器につながらなかったりしたときに、登録を解除する。

そこで、**pubkey と端末の結び付けを作るとき（新しい登録）だけ NIP-98 を求め**、すでにある端末への操作は「その端末に登録されている今の FCM トークンを知っていること」でも認める。FCM トークンを知っているのはその端末と、このサーバーだけである。

```http
DELETE /v1/devices/{deviceId}
X-Push-Token: <登録済みの FCM トークン>

PATCH /v1/devices/{deviceId}/notifications
X-Push-Token: <登録済みの FCM トークン>

PATCH /v1/devices/{deviceId}/token
X-Push-Token: <登録済みの（古い）FCM トークン>
Content-Type: application/json

{"pushToken": "<新しいトークン>"}
```

- `Authorization: Nostr …` があれば、今までどおり NIP-98 で確かめる。なければ `X-Push-Token` と保存済みのトークンを、時間が一定になる比較で照らす。合わなければ 404（端末があるかどうかを漏らさない）。
- 無効になった端末（FCM が `UNREGISTERED` を返した）でも、トークンの差し替えは受け付けて有効に戻す。古いトークンが無効になったのはトークンが変わったからなので。
- `POST /v1/devices`（新しい登録・再登録）は今までどおり NIP-98 だけ。

## 4. 全体の流れ

```text
[Firebase Messaging]
   | トークン（起動時・変更時）
   v
PushTokenSource (expect/actual) ──> PushRegistrar（共通） ──> PushApi ──> server/push
                                         ^      |
               アカウントの開始・設定の変更 |      | 保存
                                         |      v
                                   PushRegistrationStore（端末に保存、アカウントごと）

[OS の通知をタップ] ──> PushOpen.offer(data) ──> AppSessionCoordinator
                                                   ├ target がアクティブ → 画面を開く
                                                   ├ target が保存済みの別アカウント → 切り替えてから開く
                                                   └ それ以外 → 何もしない
```

## 5. 共通コード（`com.nostr.torinos.push`）

### 5.1 PushRegistrationStore

アカウント（pubkey）ごとに端末へ保存する。秘密の値はない。

| 項目 | 内容 |
|---|---|
| `enabled` | 利用者がこのアカウントで通知をオンにしたか |
| `deviceId` | このインストール×このアカウントの UUID。最初にオンにしたときに作る |
| `prefs` | mentions / replies / reactions / reposts |
| `registeredToken` | サーバーに登録済みのトークン。未登録なら null |
| `registeredAt` | 最後に `POST /v1/devices` が成功した時刻 |
| `pendingUnregister` | ログアウト・削除の後、まだ解除できていない（`deviceId` と `registeredToken` だけ残す） |

### 5.2 PushRegistrar

すべての操作をこのクラスに集め、1つずつ順に行う（Mutex）。判断の部分は純粋な関数にしてテストする。

| きっかけ | すること |
|---|---|
| アカウントのセッションが始まった | `enabled` なら、`registeredToken` が今のトークンと違うか、`registeredAt` から7日たっていれば `POST /v1/devices`（NIP-98） |
| 設定で通知をオンにした | OS の通知の許可を求める → 許されたら `POST /v1/devices` |
| 設定で通知をオフにした | `DELETE`（`X-Push-Token`）。失敗したら `pendingUnregister` に残す |
| 種類ごとの設定を変えた | `PATCH …/notifications`（`X-Push-Token`） |
| トークンが変わった | `enabled` で `registeredToken` があるアカウントすべてに `PATCH …/token`（古いトークンで認証） |
| ログアウト・アカウントの削除 | `DELETE`（`X-Push-Token`）。失敗したら `pendingUnregister` に残し、次の起動とトークンが変わったときに再試行する |
| 起動時 | `pendingUnregister` の再試行 |

- 再登録を7日おきにするのは、サーバーが90日使われていない端末を消すため。毎回の起動で登録すると、NIP-46 の署名器に毎回承認を求めることになる。
- `POST` が `401 {"error":"replay"}` を返したら、1秒待って署名し直し、1回だけ送り直す（サーバーの設計の15章）。
- `POST` が `409 too_many_devices` を返したら、設定画面に「このアカウントで通知を受ける端末が多すぎます」と出す。
- 署名器が使えないとき（NIP-46 がつながらない・拒否された）は、登録を次のセッション開始まで延ばす。画面は止めない。
- サーバーの URL は `PushServerConfig.baseUrl` の定数で、`https://torinos-push.<アカウントのサブドメイン>.workers.dev`（2026-12-07 に決定。独自ドメインは使わない）。サブドメインはデプロイの後に分かるので、そのときに埋める。NIP-98 の `u` はこの定数から作るので、サーバーが受けた URL と一致する。

### 5.3 PushOpen（タップの受け渡し）

`pendingInvites` と同じ形の、預けて取り出す入れ物。

- 受け取る値は、通知の `data`（`type`, `eventId`, `author`, `target`, `relay`）だけ。形が正しくなければ預からない（64桁の16進など）。
- 10分を過ぎた預かりは捨てる。
- `AppSessionCoordinator` が取り出し、開く先を決める（純粋な関数 `pushOpenDestination` にしてテストする）。

| `type` | 開く先 |
|---|---|
| `mention`, `reply` | `ThreadRoute(eventId)` |
| `reaction`, `repost` | 通知タブ。`eventId` はリアクション・リポストのイベントで、対象の投稿は通知タブの解決の仕組みが探すため |

- `target` がアクティブなアカウントならそのまま開く。保存済みの別のアカウントなら、`switchAccount(target)` の後に開く。どちらでもなければ（ログアウト済みなど）何もしない。
- ゲストのときやログインの途中では、ログインが済むまで預かったままにする。

## 6. Android

- `com.google.gms.google-services` プラグインと `firebase-messaging`（BOM で版をそろえる）。`google-services.json` は `androidApp/` に手で置き、`.gitignore` に入れる。ファイルがないときはプラグインを使わずにビルドできるようにする（CI やほかの人のビルドが通るように）。そのときはトークンが取れず、設定画面に「この版では通知を使えません」と出す。
- `ToriNosMessagingService : FirebaseMessagingService`
  - `onNewToken` → `PushRegistrar` にトークンの変更を知らせる。
  - `onMessageReceived` はアプリが前面にあるときだけ呼ばれる（`notification` を含むメッセージのため）。そのときは自分で通知を出す。通知の文と `data` はそのまま使う。
- 背面・終了中は OS が通知を出す。タップすると `MainActivity` が開き、`data` が Intent の extras に入る。`receiveAppLink` と同じ場所で `PushOpen.offer` に渡し、受け取ったら extras から消す。
- 通知チャンネルは種類ごとに4つ作る（メンション・返信・リアクション・リポスト）。サーバーの `android.notification.channel_id` を種類に合わせて付ける（サーバーの小さな変更）。チャンネルがない古い通知は既定のチャンネルにする。
- `POST_NOTIFICATIONS`（Android 13 以上）は、設定で通知をオンにしたときに求める。起動時には求めない。

## 7. iOS

- Swift Package で `firebase-ios-sdk` の `FirebaseMessaging` だけを `iosApp` に入れる。`GoogleService-Info.plist` は手で置き、コミットしない。ないときは Firebase を初期化せず、Android と同じく「この版では通知を使えません」とする。
- `iosApp.entitlements` に `aps-environment` を足す。表示する通知だけなので、Background Modes（remote notifications）は使わない（音を出さない裏の通知を送らないため）。
- `iOSApp` に `@UIApplicationDelegateAdaptor` を足し、`AppDelegate` で次を行う。
  - `FirebaseApp.configure()`、`Messaging.messaging().delegate` → トークンを Kotlin の `onPushToken(token)` に渡す。
  - `UNUserNotificationCenter` の delegate。
    - `willPresent`：前面でもバナーと一覧に出す。
    - `didReceive`：`userInfo` から `data` の値を取り出し、Kotlin の `onPushOpened(map)` に渡す。
- 通知の許可（`requestAuthorization`）は、設定で通知をオンにしたときに Kotlin から頼む。`registerForRemoteNotifications` は許可の後に呼ぶ。

## 8. 設定画面

設定画面に「プッシュ通知」の欄を足す（アクティブなアカウントの分）。

- 「このアカウントの通知を受ける」のスイッチと、その下に種類ごとの4つのスイッチ。
- 初めてオンにするときは、次のことを短く出してから OS の許可を求める。
  - 通知のために ToriNos のサーバーとリレー（やぶみ・kojira・wirednet）にあなたの公開鍵を伝えること。
  - 通知に投稿の本文は入らないこと。
- OS で通知が拒否されていたら、スイッチの下に「端末の設定で通知が許可されていません」と OS の設定を開くボタンを出す。
- Firebase の設定ファイルがない版では、この欄に「この版では通知を使えません」と出す。
- プライバシーポリシー（`privacy-policy.html`）に、送る情報（公開鍵、FCM トークン、言語）と保存期間を足す。

## 9. テスト

共通コードの判断を先にテストする（`commonTest`）。

1. `PushRegistrar` の「いつ何を送るか」：トークンの変化、7日、オン・オフ、種類の変更、ログアウト、トークンの変更で全アカウントを直すこと、失敗したときに `pendingUnregister` に残ること、`replay` で1回だけ署名し直すこと。署名器・API・保存先は偽物に差し替える。
2. NIP-98 の認証イベント：`u`・`method`・`payload` が付くこと（`server/push` のテストと同じ値で照らす）。
3. `PushOpen` の受け取り：形の正しくない `data` を捨てること、期限。
4. `pushOpenDestination`：種類と `target` ごとの開く先。

サーバーには3章の追加のテストを先に書く（`test/workers/watcher.test.ts`）。

実機での確認：Android 実機で背面・終了中・前面の3つの状態で受け、タップで開くこと。iOS は TestFlight の版で同じことを確かめる（シミュレーターでも iOS 16 以降の Apple シリコンなら受けられるが、本番の APNs の確認は実機で行う）。

## 10. 段取り

1. サーバー：3章の端末トークンでの認証と、Android の `channel_id`。テストを先に書く。
2. 共通コード：`PushRegistrationStore`・`PushRegistrar`・`PushApi`・`PushOpen`。テストを先に書く。
   - 2026-12-07: `composeApp/src/commonMain/kotlin/com/nostr/torinos/push/` に作った（保存は `PushState`／`LocalPushStateStore`）。テストは `commonTest/.../push/` の23件。まだどこからも呼んでいない。セッション開始・ログアウトへのつなぎ込みと、タップの受け取り（`AppSessionCoordinator`）は、トークンを出す側ができる3でまとめて行う。
   - `PushServerConfig.baseUrl` は空のまま。空のあいだは通知を使えない扱いにする。
   - `onToken` を呼ぶ前に、`currentToken` が新しいトークンを返すようにしておく（トークンを待っていたアカウントの登録に使うため）。
3. Android：Firebase の組み込み、サービス、Intent からの受け取り、設定画面。
   - 2026-12-07: 作った。`./gradlew :androidApp:assembleDebug` が通り、結合後のマニフェストに権限・サービス・既定のアイコンとチャンネルが入ることを確かめた。端末での起動はまだ（`google-services.json` がない版で落ちずに「この版では通知を使えません」と出ることを最初に確かめる）。
   - つなぎ込み：`App` の起動時に `PushNotifications.start()`。セッションの開始は `AccountSessionManager.state`、ログアウト・削除は新しく足した `AccountSessionManager.removedAccounts` で受ける。ログアウトしたアカウントは一覧に残る（`isLoggedOut`）が、通知の登録は解除し、タップしても開かない。
   - 通知はタブではなくドロワーなので、リアクション・リポストのタップは `DrawerCoordinator.openNotifications()` で開く。
   - 別のアカウント宛てのタップは、預け直してから `switchAccount` する。画面はセッションごとに作り直されるので、切り替え後の画面が取り出す。切り替え前の画面が先に取り出して捨てないよう、切り替え待ちのものは宛先のアカウントの画面にだけ渡す。
   - `google-services` プラグイン（4.6.0）は `androidApp/google-services.json` があるときだけ当てる。AGP 9.1 との組み合わせは、ファイルを置いてから確かめる。
   - iOS の APNs 登録（`registerForRemoteNotifications`）は Kotlin/Native から呼べなかったので、5で AppDelegate が起動時に呼ぶ。許可がなくても登録できる。
4. Firebase プロジェクトの用意とサーバーのデプロイ（サーバーの設計の16章）が済んだら、Android 実機で通しで確かめる。
5. iOS：Swift Package、AppDelegate、権限。TestFlight で確かめる。
   - 2026-12-07: 作った。`firebase-ios-sdk` 13.2.0 以上の `FirebaseMessaging` だけを入れた。`GoogleService-Info.plist` はプロジェクトから参照せず、ビルドの最後のスクリプト（Copy GoogleService-Info.plist）が `iosApp/iosApp/` にあるときだけアプリに入れる。参照するとファイルがない環境でビルドが失敗するため。
   - シミュレーター向けにまっさらな状態からビルドでき、設定ファイルがない版が落ちずに起動することを確かめた。
   - APNs への登録は AppDelegate が起動時に行う。通知のタップは `IosPushKt.handlePushOpened` で Kotlin に渡す。
   - 本番で受けるには、Apple Developer で App ID（`com.nostr.torinos.app`）の Push Notifications を有効にし、APNs の認証キー（.p8）を Firebase に登録する。
6. プライバシーポリシー、やぶみの運営者への相談、公開。

## 11. 決めていないこと

- 通知タブに未読の印を付けるか（今回は扱わない）。
- 同じ端末の2つのアカウントが同じイベントで通知を受けたとき、2件出るのをまとめるか（今は2件出る）。
