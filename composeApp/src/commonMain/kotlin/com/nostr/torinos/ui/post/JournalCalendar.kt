package com.nostr.torinos.ui.post

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nostr.torinos.journal.monthEnd
import com.nostr.torinos.journal.plusDays
import kotlinx.datetime.LocalDate

@Composable
internal fun JournalCalendarHeader(
    state: JournalState,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onToggleCalendar: () -> Unit,
    /** カレンダーがスクロールで隠れているか。その間は見出しを押すと[onShowCalendar]で出す。 */
    isCalendarHidden: Boolean = false,
    onShowCalendar: () -> Unit = {},
) {
    // 見出しの縦幅を詰めるため、この行だけボタンを48dp四方へ広げない。矢印は横幅を残して押しやすくする。
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onPreviousMonth,
                modifier = Modifier.size(width = 48.dp, height = JournalHeaderButtonHeight),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "前月",
                )
            }
            Row(
                modifier = Modifier.clickable(
                    onClickLabel = if (isCalendarHidden) "カレンダーを広げる" else null,
                    onClick = if (isCalendarHidden) onShowCalendar else onToggleCalendar,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${state.selectedMonth.year}年${state.selectedMonth.month.ordinal + 1}月",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (isCalendarHidden) {
                    Icon(
                        Icons.Default.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = onNextMonth,
                enabled = state.canGoNextMonth,
                modifier = Modifier.size(width = 48.dp, height = JournalHeaderButtonHeight),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "翌月",
                )
            }
        }
    }
}

/**
 * [collapsed]なら選択日（月の一覧では日の一覧へ戻したときの日）を含む週だけを出し、下の取っ手で月全体へ戻す。
 * 選択週は置いたまま、ほかの週を縦に縮めて消すことで、月が選択週へ畳まれるように見せる。
 */
@Composable
internal fun JournalCalendarGrid(
    state: JournalState,
    collapsed: Boolean,
    onSelectDate: (LocalDate) -> Unit,
    onExpand: () -> Unit,
) {
    val allWeeks = remember(state.selectedMonth) { calendarWeeks(state.selectedMonth) }
    val keptWeek = calendarWeekContaining(allWeeks, state.selectedDate)
    val heatBaseline = remember(state.entryCountsByDate) { calendarHeatBaseline(state.entryCountsByDate.values) }

    // 縮めきった週も子として残るため、spacedByではなく各週の上余白で間隔を取る。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("日", "月", "火", "水", "木", "金", "土").forEach { label ->
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }
        }

        allWeeks.forEach { week ->
            AnimatedVisibility(
                visible = !collapsed || week == keptWeek,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    week.forEach { date ->
                        if (date == null) {
                            Box(modifier = Modifier.weight(1f).height(CalendarDayMinHeight))
                        } else {
                            JournalCalendarDay(
                                date = date,
                                selected = state.isDateSelected && date == state.selectedDate,
                                isToday = date == state.today,
                                isFuture = date > state.today,
                                entryCount = state.entryCountsByDate[date] ?: 0,
                                heatBaseline = heatBaseline,
                                onClick = { onSelectDate(date) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    repeat(7 - week.size) {
                        Box(modifier = Modifier.weight(1f).height(CalendarDayMinHeight))
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = collapsed,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 28.dp)
                    .clickable(onClickLabel = "カレンダーを広げる", onClick = onExpand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.ExpandMore,
                    contentDescription = "カレンダーを広げる",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 日曜始まりの週ごとの日付。月初より前の枠は null。 */
internal fun calendarWeeks(month: LocalDate): List<List<LocalDate?>> {
    val leadingBlankDays = (month.dayOfWeek.ordinal + 1) % 7
    val days = generateSequence(month) { it.plusDays(1) }
        .takeWhile { it <= month.monthEnd() }
        .toList()
    val cells = List(leadingBlankDays) { null } + days
    return cells.chunked(7)
}

/** [weeks]のうち[date]を含む週。月外の日なら最初の週。 */
internal fun calendarWeekContaining(weeks: List<List<LocalDate?>>, date: LocalDate): List<LocalDate?> =
    weeks.firstOrNull { date in it } ?: weeks.first()

@Composable
private fun JournalCalendarDay(
    date: LocalDate,
    selected: Boolean,
    isToday: Boolean,
    isFuture: Boolean,
    entryCount: Int,
    heatBaseline: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = MaterialTheme.shapes.small
    val colorScheme = MaterialTheme.colorScheme
    val heatLevel = calendarHeatLevel(entryCount, heatBaseline)
    // 選択はヒートマップと同系色だと埋もれるため、背景色ではなく太い枠と太字で示す
    // primary までだと白との明るさの差が小さく段階が見分けにくいので、最上段は onPrimaryContainer 側へ伸ばす。
    // ダークテーマでは onPrimaryContainer が明るい側なので、背景との差が広がる向きは同じ。
    val backgroundColor = when (heatLevel) {
        0 -> colorScheme.surface
        1 -> lerp(colorScheme.surface, colorScheme.primary, 0.18f)
        2 -> lerp(colorScheme.surface, colorScheme.primary, 0.5f)
        3 -> colorScheme.primary
        else -> lerp(colorScheme.primary, colorScheme.onPrimaryContainer, 0.55f)
    }
    val borderColor = when {
        selected -> colorScheme.onSurface
        isFuture -> Color.Transparent
        else -> colorScheme.outlineVariant
    }
    val contentColor = when {
        isFuture -> colorScheme.onSurface.copy(alpha = CalendarFutureDayAlpha)
        heatLevel >= 3 -> colorScheme.onPrimary
        isToday -> colorScheme.primary
        else -> colorScheme.onSurface
    }

    Box(
        // 文字を大きくしたときは日付の下に今日のドットの場所を残したまま縦に伸ばす。
        modifier = modifier
            .heightIn(min = CalendarDayMinHeight)
            .clip(shape)
            .background(backgroundColor)
            .border(if (selected) 2.dp else 1.dp, borderColor, shape)
            .clickable(enabled = !isFuture, onClick = onClick)
            // 濃さはその人の中での相対なので、読み上げでは件数そのものを伝える
            .semantics {
                contentDescription = "${date.month.ordinal + 1}月${date.day}日 ${entryCount}件"
                this.selected = selected
            }
            .padding(horizontal = 2.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = date.day.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected || isToday) FontWeight.Bold else null,
            color = contentColor,
            modifier = Modifier.padding(vertical = 2.dp).clearAndSetSemantics {},
        )
        if (isToday) {
            // 今日は枠ではなく数字下のドットで示し、選択枠と競合させない
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(contentColor),
            )
        }
    }
}

private val JournalHeaderButtonHeight = 36.dp
private val CalendarDayMinHeight = 28.dp
private const val CalendarFutureDayAlpha = 0.38f
