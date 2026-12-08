package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nostr.torinos.model.ReactionOption

/**
 * 反応タブのカードで、名前の上の行（「〇〇 他N人がリアクション」）の先頭に出す、いちばん新しく反応した人の絵文字。
 * リポストのときはこれを使わず、🔁を出す（NoteCardContent）。
 * リポストの行の🔁と同じ位置・同じ大きさ。
 */
@Composable
internal fun ReactionAttributionIcon(reaction: ReactionOption) {
    // リポストの🔁（14dp）と同じ大きさの枠に置く。どの絵文字かが情報なので、色はそのまま。
    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
        when (reaction) {
            is ReactionOption.Custom -> CustomEmojiImage(
                url = reaction.imageUrl,
                shortcode = reaction.shortcode,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            // テーマの行の高さを引き継ぐと、iOS で行の下へずれる（通知のバッジと同じ、ReactorBadgeEmoji 参照）。
            is ReactionOption.Unicode -> Text(
                text = if (reaction.value == "+") "❤️" else reaction.value,
                style = TextStyle(
                    fontSize = 11.sp,
                    lineHeight = 11.sp,
                    lineHeightStyle = LineHeightStyle(
                        alignment = LineHeightStyle.Alignment.Center,
                        trim = LineHeightStyle.Trim.Both,
                    ),
                ),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                modifier = Modifier.wrapContentSize(unbounded = true),
            )
        }
    }
}
