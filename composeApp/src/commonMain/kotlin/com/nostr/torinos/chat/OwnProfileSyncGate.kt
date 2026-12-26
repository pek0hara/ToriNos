package com.nostr.torinos.chat

import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.withLock

/**
 * Buzz のリレーにある自分の kind 0 を、いま確かめてよいかを決める。
 * 認証・参加・投稿のたびに頼まれるので、同じリレーへの重複と、短い間の繰り返しを省く。
 */
internal class OwnProfileSyncGate(
    private val recheckAfterMillis: Long,
    private val retryAfterMillis: Long,
) {
    private data class Result(val confirmed: Boolean, val at: Long)

    private val lock = SynchronousLock()
    private val running = mutableSetOf<String>()
    private val results = mutableMapOf<String, Result>()

    /** 確かめてよければ、確認中にして true。true のときは必ず [finish] を呼ぶ。 */
    fun tryStart(relayUrl: String, now: Long): Boolean = lock.withLock {
        val last = results[relayUrl]
        val due = last == null || now - last.at >= if (last.confirmed) recheckAfterMillis else retryAfterMillis
        due && running.add(relayUrl)
    }

    fun finish(relayUrl: String, confirmed: Boolean, now: Long) {
        lock.withLock {
            running.remove(relayUrl)
            results[relayUrl] = Result(confirmed, now)
        }
    }

    /** 前の結果を捨て、次に頼まれたらすぐ確かめる。 */
    fun forget(relayUrl: String) {
        lock.withLock { results.remove(relayUrl) }
    }
}

/** 自分の発言として他の人に名前が出るもの。これを Buzz に送ったら、プロフィールも確かめる。 */
internal fun showsAuthorProfile(kind: Int): Boolean =
    kind == GROUP_CHAT_KIND || kind == BUZZ_FORUM_POST_KIND || kind == BUZZ_FORUM_COMMENT_KIND
