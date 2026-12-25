# GIF（アニメーション画像）対応 設計書

## 1. 目的

- 受け取った GIF（とアニメーション WebP）を動かして表示する
- 投稿・アイコン設定で選んだ動く GIF を、JPEG にせずそのままアップロードする

## 2. 現状（2026-12-11 時点）

| | Android | iOS | Web |
|---|---|---|---|
| 表示 | 先頭のコマだけ。`coil-gif` を入れていない | 先頭のコマだけ。Coil の Skia 版にアニメーション用のデコーダーがない（`coil-gif` は Android 専用） | iOS と同じ |
| 投稿 | `loadImageBytesForUpload` が必ず JPEG にする | `createOptimizedImageData` が必ず JPEG にする | `openOptimizedImageFilePicker` が必ず JPEG にする |

`NetworkImage` にはすでに `animate` 引数がある。タイムラインの画像（`NoteMedia`・バッジ・リレーのアイコンなど）は
`animate = false`（`FirstFrameTransformation`）で、全画面表示・カスタム絵文字・アイコンなどは既定の `true`。
**どこで動かすかはこの区分をそのまま使う**（タイムラインの画像はスクロールの重さとメモリを考えて先頭のコマのまま）。

## 3. 表示

### 3.1 動かすかどうかをデコーダーへ伝える

`buildNetworkImageRequest(animate = false)` のとき、リクエストの extras に `AnimateImagesKey = false` を入れる。
アニメーション用のデコーダーの Factory はこれを見て `null` を返し、Coil の標準のデコーダー（静止画として先頭のコマを
表示サイズまで縮めて読む）に任せる。全コマを読んでから先頭だけ使う無駄を避けるため。`FirstFrameTransformation` は
キャッシュキーを分けるために残す。

共通部品 `AnimatedOnlyDecoderFactory(delegate)`（commonMain）で、extras が false なら `null`、そうでなければ delegate に任せる。

### 3.2 Android

`coil-gif` を androidMain に入れる。API 28 以降は `AnimatedImageDecoder.Factory()`、それより前は `GifDecoder.Factory()`
（minSdk 24）。どちらも 3.1 の `AnimatedOnlyDecoderFactory` で包む。

### 3.3 iOS・Web（Skia）

iOS と Web で同じコードを使うため、新しいソースセット `skiaMain`（commonMain の下、iosMain・wasmJsMain の上）を作る。

**判定（Factory）**: 先頭のバイト列だけ見る。

- `GIF87a` / `GIF89a`
- WebP の `RIFF....WEBPVP8X` で、VP8X の flags にアニメーションのビット（0x02）が立っているもの

**デコード（`AnimatedSkiaDecoder`）**:

1. `org.jetbrains.skia.Codec` で開く。コマが 1 つしかなければ、そのコマを縮めた静止画（`BitmapImage`）を返す
2. 表示サイズは `ImageIoDecoder` と同じく `DecodeUtils.computeDstSize` / `computeSizeMultiplier` で決める
3. さらに **1 枚あたりのメモリ上限（16MB）** に収まるよう縮める（`幅×高さ×4×コマ数 ≤ 16MB`）。
   全コマを先に読んで持つ方式なので、大きく長い GIF は解像度を下げて上限に収める。カスタム絵文字のような小さいものは影響なし
4. 作業用のビットマップ（元の大きさ）に `readPixels(bitmap, i, priorFrame)` で順にコマを描き
   （前のコマを使えるときは priorFrame を渡す。使えないときは -1 にして Skia に必要なコマから描かせる）、
   決めた大きさに縮めて `org.jetbrains.skia.Image` にして持つ。Web は 1 スレッドなのでコマごとに `yield()` する
5. 途中で切れた GIF は、Skia が一部だけ描けたコマ（`Incomplete input`）までで止める。2 コマ目以降が読めないときも、
   読めたコマだけで動かす（全体を失敗にしない）。先頭のコマが読めないときだけ失敗にする
6. `AnimatedSkiaImage(frames, timeline)` を返す。`size` は全コマの合計バイト数（メモリキャッシュの計算に使われる）

**再生（`AnimatedSkiaImage.draw`）**:

- Coil の Compose 版は、Bitmap でない Image を `ImagePainter` で描き、`image.draw(canvas)` を呼ぶだけで、自分からは描き直さない
- そこで `draw` の中で Compose の状態 `tick` を読む。描画の中で読んだ状態は Compose が見ているので、`tick` を変えると描き直される
- `draw` は「最初に描いた時刻からの経過時間」で表示するコマを決め（3.4）、次のコマの時刻に `tick` を進める処理を
  Main で 1 つだけ予約する
- 描かれなくなれば予約が続かないので、画面外や閉じた画像は自然に止まる。もう一度描かれたときは経過時間から続きのコマを出す
- 同じ Image を複数の場所で描いても（メモリキャッシュで共有）、予約は 1 つなので速さは変わらない。全コマは不変なので `shareable = true`
- 回数の決まった GIF は、一度終わるとメモリキャッシュにある間は最後のコマのまま（共有している Image の時計は 1 つ）
- Coil の Transformation（タイムラインの `FirstFrameTransformation`）は Image を Canvas に描いて Bitmap にするので、
  そのときは先頭のコマになる（3.1 によりそもそもここには来ないが、来ても壊れない）

### 3.4 コマの時間（`AnimationTimeline`、commonMain の純粋な関数）

- 各コマの表示時間は GIF の値を使う。**10ms 以下は 100ms**（ブラウザと同じ扱い。0 の GIF が多い）
- 繰り返し回数は Skia の `repetitionCount`: `-1` は無限、`n` は最初の 1 回の後に n 回（合計 n+1 回）。
  再生が終わったら最後のコマで止める
- `frameAt(elapsedMs)` → `(index, 次のコマまでのミリ秒 または null=止まる)`

## 4. 投稿

共通の判定 `isAnimatedImage(bytes)`（commonMain）を作る。

- GIF: ブロックをたどって画像ブロック（0x2C）を数え、2 つ以上なら true（壊れていたら false）
- WebP: VP8X のアニメーションのビット

動く画像は**元のバイト列をそのまま**、MIME は `image/gif` / `image/webp` でアップロードする。プレビュー（投稿欄の小さい画像）は
今までどおり先頭のコマの JPEG。動かない GIF は今までどおり JPEG にする。大きさの上限は設けない（サーバーが断れば今までどおり失敗を表示する）。

- Android: `loadImageBytesForUpload` の最初で元のバイト列を読み、動く画像ならそれを返す（ピッカー・クリップボードとも通る）
- iOS: `loadFileRepresentationForTypeIdentifier` で得たファイルを読み、動く画像ならそれを返す。
  クリップボードは `UIPasteboard` の `com.compuserve.gif` を先に見る（`image` で取ると先頭のコマだけになる）
- Web: JS から元のバイト列と MIME も Kotlin へ渡し、動く画像なら JPEG の代わりにそれを使う

## 5. テスト

- commonTest: `AnimationTimeline`（短いコマの扱い、無限・有限の繰り返し、終わったら止まる）、`isAnimatedImage`（静止 GIF・動く GIF・壊れた GIF・WebP）、
  `AnimatedOnlyDecoderFactory`（extras が false なら null）
- iosTest（シミュレーター）: 2 コマの GIF を `AnimatedSkiaDecoder` で読み、コマ数・時間・縮小・メモリ上限を確かめる。1 コマの GIF は BitmapImage になる
- 実機・シミュレーター: カスタム絵文字の GIF と全画面表示で動くこと、タイムラインでは止まっていること、GIF を投稿して動くこと
