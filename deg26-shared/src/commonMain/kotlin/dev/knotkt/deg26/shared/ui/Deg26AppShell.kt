package dev.knotkt.deg26.shared.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import dev.knotkt.deg26.shared.model.AppearanceSettings
import dev.knotkt.deg26.shared.model.AuthUiState
import dev.knotkt.deg26.shared.model.Deg26TopTab
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.MessagesUiState
import dev.knotkt.deg26.shared.model.PlazaUiState
import dev.knotkt.deg26.shared.model.ProfileUiState
import dev.knotkt.deg26.shared.model.RemindersUiState
import dev.knotkt.design.m3.KnotAdaptiveScaffold
import dev.knotkt.design.m3.KnotIcons
import dev.knotkt.design.m3.KnotNavDestination
import dev.knotkt.design.m3.KnotTheme

@Composable
fun Deg26AppShell(
    appearance: AppearanceSettings,
    currentTab: Deg26TopTab,
    authState: AuthUiState,
    plazaState: PlazaUiState,
    messagesState: MessagesUiState,
    remindersState: RemindersUiState,
    profileState: ProfileUiState,
    actions: Deg26UiActions,
) {
    KnotTheme(
        seed = appearance.seed,
        darkTheme = appearance.darkMode,
        dynamicColor = appearance.dynamicColor,
    ) {
        val session = authState.session
        if (session == null) {
            Deg26AuthScreen(state = authState, actions = actions)
            return@KnotTheme
        }

        val unreadMessages = messagesState.conversations.sumOf { it.unreadCount } +
            messagesState.incomingRequests.size

        val destinations = listOf(
            KnotNavDestination(
                id = Deg26TopTab.PLAZA,
                label = Deg26TopTab.PLAZA.label,
                selectedIcon = KnotIcons.PlazaFilled,
                unselectedIcon = KnotIcons.PlazaOutlined,
            ),
            KnotNavDestination(
                id = Deg26TopTab.MESSAGES,
                label = Deg26TopTab.MESSAGES.label,
                selectedIcon = KnotIcons.ChatFilled,
                unselectedIcon = KnotIcons.ChatOutlined,
                badgeCount = unreadMessages,
            ),
            KnotNavDestination(
                id = Deg26TopTab.REMINDERS,
                label = Deg26TopTab.REMINDERS.label,
                selectedIcon = KnotIcons.BellFilled,
                unselectedIcon = KnotIcons.BellOutlined,
                badgeCount = remindersState.unreadCount,
            ),
            KnotNavDestination(
                id = Deg26TopTab.ME,
                label = Deg26TopTab.ME.label,
                selectedIcon = KnotIcons.PersonFilled,
                unselectedIcon = KnotIcons.PersonOutlined,
            ),
        )

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isCompact = maxWidth < 720.dp
            val hideBottomNavForChat = isCompact &&
                currentTab == Deg26TopTab.MESSAGES &&
                messagesState.activeConversationId != null

            Box(modifier = Modifier.fillMaxSize()) {
                if (hideBottomNavForChat) {
                    MessagesScreen(
                        state = messagesState,
                        viewerUserId = session.userId,
                        actions = actions,
                    )
                } else {
                    KnotAdaptiveScaffold(
                        destinations = destinations,
                        selectedId = currentTab,
                        onSelect = actions::onSelectTopTab,
                    ) {
                        when (currentTab) {
                            Deg26TopTab.PLAZA -> PlazaScreen(
                                state = plazaState,
                                viewerAvatarLabel = profileState.profile.avatarLabel,
                                actions = actions,
                            )
                            Deg26TopTab.MESSAGES -> MessagesScreen(
                                state = messagesState,
                                viewerUserId = session.userId,
                                actions = actions,
                            )
                            Deg26TopTab.REMINDERS -> RemindersScreen(
                                state = remindersState,
                                actions = actions,
                            )
                            Deg26TopTab.ME -> ProfileScreen(
                                state = profileState,
                                appearance = appearance,
                                actions = actions,
                            )
                        }
                    }
                }

                // Auto-dismiss toast pill after 2.5s so it never lingers on screen
                LaunchedEffect(plazaState.toastMessage) {
                    if (!plazaState.toastMessage.isNullOrBlank()) {
                        delay(2_500L)
                        actions.onDismissToast()
                    }
                }

                // Non-overlapping top floating toast pill below status bar
                AnimatedVisibility(
                    visible = !plazaState.toastMessage.isNullOrBlank(),
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 8.dp, start = 16.dp, end = 16.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.inverseSurface,
                        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                        shadowElevation = 4.dp,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Text(
                                text = plazaState.toastMessage.orEmpty(),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            TextButton(onClick = actions::onDismissToast) {
                                Text(
                                    text = "知道了",
                                    color = MaterialTheme.colorScheme.inversePrimary,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
