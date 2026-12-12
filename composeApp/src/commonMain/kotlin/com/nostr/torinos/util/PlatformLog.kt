package com.nostr.torinos.util

expect fun platformLog(message: String)

fun appLog(message: String) {
    platformLog(message)
}

private const val ENABLE_NETWORK_TRACE_LOGS = false

internal inline fun networkTraceLog(message: () -> String) {
    if (ENABLE_NETWORK_TRACE_LOGS) {
        platformLog(message())
    }
}

/** trueにすると各プロセスメモリキャッシュのhit/miss/evictionをログ出力する。動作確認用。 */
private const val ENABLE_CACHE_TRACE_LOGS = false

internal inline fun cacheTraceLog(message: () -> String) {
    if (ENABLE_CACHE_TRACE_LOGS) {
        platformLog(message())
    }
}

/**
 * trueにすると端末保存のキャッシュ(プロフィール・バッジ)の読み込み・書き込み・利用状況を、
 * プロセス起動からの経過ミリ秒つきでログ出力する。実機確認用。
 */
private const val ENABLE_PERSISTENT_CACHE_LOGS = true

internal inline fun persistentCacheLog(message: () -> String) {
    if (ENABLE_PERSISTENT_CACHE_LOGS) {
        platformLog("[PersistCache] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}

/** trueにするとジャーナルの取得計画・取得結果・状態の変化をログ出力する。動作確認用。 */
private const val ENABLE_JOURNAL_TRACE_LOGS = true

internal inline fun journalTraceLog(message: () -> String) {
    if (ENABLE_JOURNAL_TRACE_LOGS) {
        platformLog("[Journal] ${message()}")
    }
}

/**
 * trueにすると署名器の動き（セッションの署名方式、署名・暗号化の kind と所要時間と失敗の種類、
 * NIP-46 の要求と応答、パスキーの解錠、署名器の状態の変化）をログ出力する。動作確認用。
 * 鍵・本文・暗号文は出さない。
 */
internal const val isSignerTraceEnabled = false

internal inline fun signerTraceLog(message: () -> String) {
    if (isSignerTraceEnabled) {
        platformLog("[Signer] ${message()}")
    }
}

/**
 * trueにすると Buzz の入力中（kind 20002）の送受信をログ出力する。動作確認用。
 * 送らなかった理由、リレーの応答、受け取った入力中と表示したかを出す。鍵・本文は出さない。
 */
internal const val isTypingTraceEnabled = false

/**
 * trueにすると Buzz の検索（docs/buzz-search-design.md）をログ出力する。動作確認・計測用。
 * 控えの読み込みの件数と時間、手元の照合の時間、リレーの返事の件数と時間を出す。入力の文字列・本文は出さない。
 */
internal const val isBuzzSearchTraceEnabled = false

internal inline fun typingTraceLog(message: () -> String) {
    if (isTypingTraceEnabled) {
        platformLog("[Typing] ${message()}")
    }
}

/** trueにすると購読ごと・リレーごとの通信の流れ（REQ/件数/EOSE/CLOSED/完了）をログ出力する。動作確認用。 */
internal const val isFetchTraceEnabled = false

internal inline fun fetchTraceLog(message: () -> String) {
    if (isFetchTraceEnabled) {
        platformLog("[Fetch] ${message()}")
    }
}

/**
 * trueにするとブックマーク（docs/bookmark-design.md）の読み込みと書き換えの所要時間をログ出力する。計測用。
 * タブを開いてからリスト・項目が出るまで、追加・削除のタップから取り直し・署名・送信の各区間を出す。鍵・本文は出さない。
 */
internal const val isBookmarkTraceEnabled = false

internal inline fun bookmarkTraceLog(message: () -> String) {
    if (isBookmarkTraceEnabled) {
        platformLog("[Bookmark] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}

/**
 * trueにするとやりとりの集計（docs/interaction-ranking-design.md）の取得件数・作者の確かめ・所要時間と、
 * 2人のやりとりの画面の取得結果をログ出力する。計測用。
 */
internal const val isInteractionTraceEnabled = false

internal inline fun interactionTraceLog(message: () -> String) {
    if (isInteractionTraceEnabled) {
        platformLog("[Interaction] ${message()}")
    }
}

/** 経過ミリ秒を測る。計測ログ用。 */
internal class TraceStopwatch {
    private val mark = kotlin.time.TimeSource.Monotonic.markNow()
    val ms: Long get() = mark.elapsedNow().inWholeMilliseconds
}

/** trueにするとフィードとポスト詳細のリアクション等の取得計画・結果・合算をログ出力する。動作確認用。 */
internal const val isEngagementTraceEnabled = false

internal inline fun engagementTraceLog(message: () -> String) {
    if (isEngagementTraceEnabled) {
        platformLog("[Engagement] ${message()}")
    }
}

/**
 * trueにするとフィードの読み込みのきっかけ（初回・更新・復帰・もっと読む・追いつき・再試行）と、
 * ページごとの受信件数・新規件数・重複件数、引用・リポスト元・プロフィールの追加取得をログ出力する。
 * 無駄な通信の調査用。購読IDを出すので、[Fetch] と並べると REQ と対応づけられる。
 */
internal const val isFeedTraceEnabled = false

internal inline fun feedTraceLog(message: () -> String) {
    if (isFeedTraceEnabled) {
        platformLog("[Feed] ${message()}")
    }
}

/**
 * trueにすると起動からフィード表示までの節目（アカウント・フォロー一覧・リレー接続・REQ・初受信・
 * 一覧への反映・画面への表示）を、起動からの経過ミリ秒つきでログ出力する。表示までの時間の調査用。
 */
internal const val isStartupTraceEnabled = false

/**
 * trueにするとチャットタブのタイムライン（参加中グループ）の読み込みを、プロセス起動からの経過ミリ秒つきでログ出力する。
 * 一覧の読み直し・リレーごとの各往復の所要時間と件数・画面への反映を出す。表示までの時間の調査用。
 */
internal const val isTimelineTraceEnabled = false

internal inline fun timelineTraceLog(message: () -> String) {
    if (isTimelineTraceEnabled) {
        platformLog("[Timeline] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}

/**
 * trueにすると記事下書きの読み込み・保存・削除を、プロセス起動からの経過ミリ秒つきでログ出力する。
 * リレーごとのEOSE・時間切れ、復号・署名・暗号化・送信の所要時間、ストアのロック待ちを出す。もたつきの調査用。
 * 鍵・本文・暗号文は出さない。
 */
internal const val isArticleDraftTraceEnabled = false

internal inline fun articleDraftTraceLog(message: () -> String) {
    if (isArticleDraftTraceEnabled) {
        platformLog("[ArticleDraft] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}

/** trueにするとトピック（チャンネル）の履歴の取り直し（取り終えなかったリレー・結果・諦め）をログ出力する。動作確認用。 */
internal const val isChannelTraceEnabled = false

internal inline fun channelTraceLog(message: () -> String) {
    if (isChannelTraceEnabled) {
        platformLog("[Channel] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}

/**
 * trueにするとつながりマップ（docs/connection-map-design.md）の広げる・閉じる・足す・外す・検索の件数と所要時間を
 * ログ出力する。試作の確認用。pubkey は先頭8文字だけ、検索語は長さだけ出す。
 */
private const val ENABLE_CONNECTION_MAP_TRACE_LOGS = false

internal inline fun connectionMapTraceLog(message: () -> String) {
    if (ENABLE_CONNECTION_MAP_TRACE_LOGS) {
        platformLog("[ConnMap] +${StartupTrace.elapsedMillis()}ms ${message()}")
    }
}
