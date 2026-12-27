package com.nostr.torinos.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.PollOption
import com.nostr.torinos.model.PollTally
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.profile.AvatarCircle

/** 選択肢と、それを選んだ人。票のない選択肢は出さない。複数選択では同じ人が何度も出る。 */
internal fun pollVoterGroups(poll: PollDetails, tally: PollTally): List<Pair<PollOption, List<String>>> =
    poll.options.map { option -> option to tally.choices.filterValues { option.id in it }.keys.toList() }
        .filter { (_, voters) -> voters.isNotEmpty() }

/** 誰が何に投票したか（docs/poll-design.md V17）。[onUserClick] があれば、押した人のプロフィールを開く。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PollVotersSheet(
    poll: PollDetails,
    tally: PollTally,
    onUserClick: ((String) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val groups = remember(poll, tally) { pollVoterGroups(poll, tally) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            groups.forEachIndexed { index, (option, voters) ->
                item(key = "option-${option.id}") {
                    if (index > 0) HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            option.label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "${voters.size}人",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(voters, key = { "${option.id}-$it" }) { pubkey ->
                    VoterRow(pubkey, onClick = onUserClick?.let { open -> { onDismiss(); open(pubkey) } })
                }
            }
        }
    }
}

@Composable
private fun VoterRow(pubkey: String, onClick: (() -> Unit)?) {
    // 票が多いこともあるので、画面に出た人のプロフィールだけを取る（取得側が短い間の分をまとめる）。
    LaunchedEffect(pubkey) {
        ProfileRepository.ensureProfiles(setOf(pubkey), ProfileFetchPolicy.CacheFirst(maxAgeMillis = 3_600_000))
    }
    val profile by remember(pubkey) { ProfileRepository.observe(pubkey) }
        .collectAsState(initial = ProfileRepository.getCached(pubkey))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarCircle(pubkey = pubkey, name = profile?.bestName, pictureUrl = profile?.picture, size = 36)
        ProfileNameText(
            profile = profile,
            fallback = shortNotePubkey(pubkey),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}
