package com.nostr.torinos.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nostr.torinos.model.ReactionOption

/**
 * アバターの右下に重ねる、その人が付けたリアクションの小さな丸。通知の見出しと反応タブの見出しで使う。
 * 置き方（`align(BottomEnd)` など）は [modifier] で渡す。
 */
@Composable
internal fun ReactorBadge(
    modifier: Modifier = Modifier,
    size: Dp = ReactorBadgeSize,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** [reaction] を [ReactorBadge] に入れて出す。いいね（`+`）はハート、`-` は 👎。 */
@Composable
internal fun ReactorBadge(reaction: ReactionOption, modifier: Modifier = Modifier, size: Dp = ReactorBadgeSize) {
    ReactorBadge(modifier, size) {
        when (reaction) {
            is ReactionOption.Custom -> CustomEmojiImage(
                url = reaction.imageUrl,
                shortcode = reaction.shortcode,
                contentDescription = null,
                modifier = Modifier.size(size - 2.dp),
            )
            is ReactionOption.Unicode -> ReactorBadgeEmoji(
                when (reaction.value) {
                    "+" -> "❤️"
                    "-" -> "👎"
                    else -> reaction.value
                },
                badgeSize = size,
            )
        }
    }
}

/**
 * [ReactorBadge] に入れる絵文字。テーマの文字スタイルを引き継ぐと行の高さが丸を超え、iOS では下にずれて
 * 切れる。行の高さを文字サイズに合わせて上下の余白を削り、丸の大きさに縛らず中央に置く。
 */
@Composable
internal fun ReactorBadgeEmoji(text: String, badgeSize: Dp = ReactorBadgeSize) {
    // 16dp の丸に 10sp。大きくするときも同じ割合にする。
    val fontSize = (badgeSize.value * 0.625f).sp
    Text(
        text = text,
        style = TextStyle(
            fontSize = fontSize,
            lineHeight = fontSize,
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

private val ReactorBadgeSize = 16.dp
