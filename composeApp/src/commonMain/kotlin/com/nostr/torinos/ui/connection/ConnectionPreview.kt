package com.nostr.torinos.ui.connection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.profile.rememberCachedProfiles

/** プロフィールの「つながり」の枠に顔を出す人数（docs/connection-map-design.md C13）。 */
internal const val CONNECTION_PREVIEW_COUNT = 3
private const val PREVIEW_BOT_CHECK_POOL = 8
private const val PREVIEW_PROFILE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L

/** [ranked]（送った件数の多い順）から、本人と[muted]と[bots]を除いた上位[count]人。 */
internal fun connectionPreview(
    ranked: List<String>,
    subject: String,
    muted: Set<String> = emptySet(),
    bots: Set<String> = emptySet(),
    count: Int = CONNECTION_PREVIEW_COUNT,
): List<String> = ranked.asSequence()
    .filter { it != subject && it !in muted && it !in bots }
    .take(count)
    .toList()

/**
 * [subject]がよく送っている人（「つながり」の枠の顔、C13）。マップと同じ並び。保存済みの集計を読むだけで、プロフィールを開いただけでは取得しない。
 * 集計がまだなければ空。マップを開いて取得すると、その結果が出る。
 */
@Composable
internal fun rememberConnectionPreview(subject: String): List<String> {
    val store = InteractionStatsStore.connections
    LaunchedEffect(subject) { store.loadSaved(subject) }
    val summary by remember(subject) { store.observe(subject) }.collectAsState(null)
    val muted = LocalAccountSession.current?.muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty()
    val ranked = remember(summary) { sentPartners(summary?.byPerson.orEmpty()).map { it.first } }
    // Bot を除くため、上位の何人かのプロフィールを見る（手元になければ取りに行く）。
    val pool = remember(ranked) { ranked.take(PREVIEW_BOT_CHECK_POOL) }
    val profiles = rememberCachedProfiles(pool)
    LaunchedEffect(pool) {
        if (pool.isNotEmpty()) ProfileRepository.ensureProfiles(pool.toSet(), ProfileFetchPolicy.CacheFirst(PREVIEW_PROFILE_MAX_AGE_MS))
    }
    val bots = remember(profiles) { profiles.filterValues { it.bot }.keys }
    return remember(ranked, muted, bots, subject) { connectionPreview(ranked, subject, muted, bots) }
}
