package com.nostr.torinos.engagement

import com.nostr.torinos.network.RelayPublishResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** 送ったリポストなどの全リレーの結果。[authorPubkey] は送ったアカウント、[subject] は何を送ったか。 */
data class RepostNotice(val authorPubkey: String, val result: RelayPublishResult, val subject: String = "リポスト")

/**
 * リポストの送信完了の知らせ。リポストはどの画面からでも1タップで送れて誤操作しやすいので、
 * 投稿と同じ完了表示をアプリ全体のスナックバーで出す。送ると画面が閉じる記事の削除要求の、届かなかった知らせにも使う。
 */
object RepostNotices {
    private val notices = MutableSharedFlow<RepostNotice>(extraBufferCapacity = 16)
    val results: SharedFlow<RepostNotice> = notices.asSharedFlow()

    fun report(notice: RepostNotice) {
        notices.tryEmit(notice)
    }
}
