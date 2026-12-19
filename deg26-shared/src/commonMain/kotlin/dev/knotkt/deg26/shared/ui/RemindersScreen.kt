package dev.knotkt.deg26.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.RemindersUiState
import dev.knotkt.design.m3.KnotEmptyState
import dev.knotkt.design.m3.KnotIcons
import dev.knotkt.design.m3.KnotPrimaryTabs
import dev.knotkt.design.m3.KnotSkeletonList
import dev.knotkt.design.m3.KnotTopBar

@Composable
fun RemindersScreen(
    state: RemindersUiState,
    actions: Deg26UiActions,
    modifier: Modifier = Modifier,
) {
    val tabOptions = listOf(
        null to "全部",
        ReminderKind.SIGNAL_DISCOVERY to "线索匹配",
        ReminderKind.INTERACTION to "互动",
        ReminderKind.SYSTEM_ANNOUNCEMENT to "置顶公告",
    )
    val selectedTabIndex = tabOptions.indexOfFirst { it.first == state.selectedKind }.coerceAtLeast(0)
    val filteredReminders = if (state.selectedKind == null) {
        state.reminders
    } else {
        state.reminders.filter { it.kind == state.selectedKind }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        KnotTopBar(
            title = "提醒",
            trailingContent = {
                TextButton(
                    onClick = actions::onMarkAllRemindersRead,
                    enabled = state.unreadCount > 0,
                ) {
                    Text(
                        text = "全部已读",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            },
        )
        KnotPrimaryTabs(
            tabs = tabOptions.map { it.second },
            selectedIndex = selectedTabIndex,
            onSelect = { idx -> actions.onSelectReminderKind(tabOptions[idx].first) },
        )

        when {
            state.isLoading && state.reminders.isEmpty() -> KnotSkeletonList(count = 4)
            filteredReminders.isEmpty() -> KnotEmptyState(
                title = "暂无提醒",
                subtitle = "有新的互动、线索匹配或置顶公告时会安静地出现在这里。",
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(filteredReminders, key = { it.id }) { reminder ->
                    ReminderRow(
                        reminder = reminder,
                        onClick = { actions.onOpenReminder(reminder) },
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(
    reminder: CampusReminder,
    onClick: () -> Unit,
) {
    val rowBackground = if (reminder.pinned) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBackground)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .width(16.dp)
                .padding(top = 6.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (!reminder.read) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (reminder.pinned) {
                        Icon(
                            imageVector = KnotIcons.Pin,
                            contentDescription = "置顶",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = reminder.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = if (!reminder.read) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatDeg26Time(reminder.createdAtEpochMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = reminder.body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = reminder.kind.label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
