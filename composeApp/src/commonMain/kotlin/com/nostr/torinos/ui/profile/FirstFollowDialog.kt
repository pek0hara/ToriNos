package com.nostr.torinos.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 既存のフォロー一覧を確かめられないときに、最初のフォローかどうかを聞く。
 * 空から作ると他のアプリでのフォローが消えるため、ユーザーの答えで決める。
 */
@Composable
internal fun FirstFollowDialog(
    onStartNewList: () -> Unit,
    onUsedElsewhere: () -> Unit,
) {
    AlertDialog(
        // 外側タップは「他のアプリでも使っていた」と同じ、何もしない側に倒す
        onDismissRequest = onUsedElsewhere,
        title = { Text("はじめてのフォローですか？") },
        text = {
            Text(
                "まだフォロー一覧が見つかっていません。" +
                    "他のアプリでフォローしていた場合は、一覧が見つかるまで待つと、そのフォローを引き継げます。",
            )
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = onStartNewList, modifier = Modifier.fillMaxWidth()) {
                    Text("はじめてフォローする")
                }
                TextButton(onClick = onUsedElsewhere, modifier = Modifier.fillMaxWidth()) {
                    Text("他のアプリでも使っていた")
                }
            }
        },
    )
}
