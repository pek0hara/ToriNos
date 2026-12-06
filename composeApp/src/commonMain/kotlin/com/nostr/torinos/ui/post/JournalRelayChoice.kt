package com.nostr.torinos.ui.post

import com.nostr.torinos.journal.JournalClock
import com.nostr.torinos.journal.JournalRelayProbeResult
import com.nostr.torinos.journal.JournalRelayProbeState

/**
 * プロフィールのジャーナルで読む、その人のリレーリスト（kind:10002 の `r` タグの順）。
 * [isResolved]が false の間はまだ探している（届くのを待つ）。true で空なら、リストが無いので自分のリレー設定から選ぶ。
 * [readOnly]は受信用（`read` の印）だけのリレー。
 */
internal data class JournalProfileRelays(
    val urls: List<String>,
    val isResolved: Boolean,
    val readOnly: Set<String> = emptySet(),
)

/** ジャーナルが読むリレー。[menuRelays]はリレーの切り替えメニューに並べるもの。 */
internal data class JournalRelayChoice(
    val menuRelays: List<String>,
    val active: String,
    /** その人のリレーリストから選んでいるか。false なら自分のリレー設定（全体で共有する選択）。 */
    val isProfileList: Boolean,
)

/**
 * 読むリレーを決める。まだ決められない（その人のリストを待っている、自分のリレーが未読み込み、
 * リストから自動で選ぶ前に問い合わせの結果を待っている（[awaitingAutoRelay]））なら null。
 * - その人のリストがあれば、その中で選んだもの（[chosenProfileRelay]）、なければ1個目。
 * - リストが無ければ、自分のリレー設定で選んでいるもの、なければ1個目。
 */
internal fun journalRelayChoice(
    profileRelays: JournalProfileRelays?,
    chosenProfileRelay: String?,
    ownRelays: List<String>,
    ownSelected: String?,
    awaitingAutoRelay: Boolean = false,
): JournalRelayChoice? {
    if (profileRelays != null) {
        val urls = profileRelays.urls
        if (urls.isNotEmpty()) {
            if (awaitingAutoRelay && chosenProfileRelay !in urls) return null
            return JournalRelayChoice(urls, chosenProfileRelay?.takeIf { it in urls } ?: urls.first(), isProfileList = true)
        }
        if (!profileRelays.isResolved) return null
    }
    val active = ownSelected?.takeIf { it in ownRelays } ?: ownRelays.firstOrNull() ?: return null
    return JournalRelayChoice(ownRelays, active, isProfileList = false)
}

/**
 * その人のリストから自分で選んでいないときに読むリレー。リストの1個目が読めない人もいるため、
 * - 避けるもの（つながらない[failed]、問い合わせ[probe]で投稿が無い・断られた・ほかより古いと分かったもの）は読まない。
 * - 読んでいるもの（[current]）が避けるものでなければ移らない（読んでいる途中で切り替えない）。
 * - 選び直すときは、投稿があると分かったもの（新しい順）、受信用（[readOnly]）でないもの、受信用の順。
 *   それぞれの中では、つながっているもの（[connected]）を先に、あとはリストの順。
 * - 全部避けるものなら、今のまま（無ければ受信用でない1個目）。
 * 答えの無いリレー（時間切れなど）は[probe]に入らず、避けるものにしない。
 */
internal fun autoProfileRelay(
    urls: List<String>,
    current: String?,
    connected: Set<String>,
    failed: Set<String>,
    readOnly: Set<String> = emptySet(),
    probe: Map<String, JournalRelayProbeResult> = emptyMap(),
): String? {
    val newestAt = probe.values.filterIsInstance<JournalRelayProbeResult.HasPosts>().maxOfOrNull { it.newestAt }
    fun avoided(url: String): Boolean = url in failed || when (val result = probe[url]) {
        JournalRelayProbeResult.Empty, JournalRelayProbeResult.Refused -> true
        is JournalRelayProbeResult.HasPosts -> newestAt != null && newestAt - result.newestAt >= STALE_SECONDS
        null -> false
    }
    if (current != null && current in urls && !avoided(current)) return current
    val candidates = urls.filterNot(::avoided)
    val withPosts = candidates
        .mapNotNull { url -> (probe[url] as? JournalRelayProbeResult.HasPosts)?.let { url to it.newestAt } }
        .sortedByDescending { it.second }
        .map { it.first }
    fun List<String>.connectedFirst() = firstOrNull { it in connected } ?: firstOrNull()
    return withPosts.firstOrNull()
        ?: candidates.filter { it !in readOnly }.connectedFirst()
        ?: candidates.connectedFirst()
        ?: current?.takeIf { it in urls }
        ?: urls.firstOrNull { it !in readOnly }
        ?: urls.firstOrNull()
}

/** 自動で最初の1個を選んでよいか。投稿のあるリレーが見つかった、全部答えた、または待ちきった（[waitedOut]）。 */
internal fun isAutoRelayProbeSettled(probe: JournalRelayProbeState?, waitedOut: Boolean): Boolean =
    waitedOut || probe != null && (
        probe.isComplete || probe.results.values.any { it is JournalRelayProbeResult.HasPosts }
    )

/** 同じ投稿は書き込み用リレーに同時に送られるため、最新が1日もずれるリレーは取りこぼしている。 */
private const val STALE_SECONDS = 86_400L

/**
 * リレーのメニューで、その人のリストの各リレーに添える説明。問い合わせの結果（最新の投稿の日付・投稿なし・読めない）、
 * 結果が無い受信用のリレーは「受信用」。今年でない日付には年を付ける。
 */
internal fun journalRelayNotes(
    urls: List<String>,
    readOnly: Set<String>,
    probe: Map<String, JournalRelayProbeResult>,
    clock: JournalClock = JournalClock(),
): Map<String, String> = urls.mapNotNull { url ->
    val note = when (val result = probe[url]) {
        is JournalRelayProbeResult.HasPosts -> {
            val date = clock.dateOf(result.newestAt)
            val day = "${date.month.ordinal + 1}/${date.day}"
            "最新 " + if (date.year == clock.today().year) day else "${date.year}/$day"
        }
        JournalRelayProbeResult.Empty -> "投稿なし"
        JournalRelayProbeResult.Refused -> "読めません"
        null -> "受信用".takeIf { url in readOnly }
    }
    note?.let { url to it }
}.toMap()
