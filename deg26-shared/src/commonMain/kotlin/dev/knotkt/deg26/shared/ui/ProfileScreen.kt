package dev.knotkt.deg26.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.knotkt.deg26.shared.model.AppearanceSettings
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.ProfileSubTab
import dev.knotkt.deg26.shared.model.ProfileUiState
import dev.knotkt.design.m3.KnotColorSeed
import dev.knotkt.design.m3.KnotEmptyState
import dev.knotkt.design.m3.KnotIcons
import dev.knotkt.design.m3.KnotPrimaryTabs
import dev.knotkt.design.m3.KnotSwitchRow
import dev.knotkt.design.m3.KnotTonalBlock
import dev.knotkt.design.m3.KnotTopBar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    state: ProfileUiState,
    appearance: AppearanceSettings,
    actions: Deg26UiActions,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        KnotTopBar(title = "我的")

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Identity Card
            item {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Deg26AvatarCircle(
                                label = state.profile.avatarLabel,
                                size = 56.dp,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.profile.nickname,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = KnotIcons.Shield,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "半匿名身份保护中 · 真实手机与学号已隐藏",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        if (state.profile.interests.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                state.profile.interests.forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ) {
                                        Text(
                                            text = tag,
                                            style = MaterialTheme.typography.labelMedium,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }

                        Surface(
                            onClick = actions::onStartEditProfile,
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Text(
                                text = "编辑名片",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            // Sub-tabs
            item {
                KnotPrimaryTabs(
                    tabs = ProfileSubTab.entries.map { it.label },
                    selectedIndex = ProfileSubTab.entries.indexOf(state.subTab).coerceAtLeast(0),
                    onSelect = { idx -> actions.onSelectProfileSubTab(ProfileSubTab.entries[idx]) },
                )
            }

            when (state.subTab) {
                ProfileSubTab.MY_POSTS -> {
                    if (state.myPosts.isEmpty()) {
                        item {
                            KnotEmptyState(
                                title = "还没有发布过动态",
                                subtitle = "在广场分享失物线索、闲置物品或校园日常吧。",
                            )
                        }
                    } else {
                        items(state.myPosts, key = { it.id }) { post ->
                            KnotTonalBlock(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                onClick = { actions.onOpenPostDetail(post.id) },
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${post.topic.label} · ${formatDeg26Time(post.createdAtEpochMillis)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    if (post.anonymous) {
                                        Text(
                                            text = "匿名",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = post.content,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "${post.likeCount} 赞 · ${post.commentCount} 评论",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                ProfileSubTab.DRAFTS -> {
                    if (state.drafts.isEmpty()) {
                        item {
                            KnotEmptyState(
                                title = "草稿箱是空的",
                                subtitle = "未发布的内容可以安心存放在这里。",
                            )
                        }
                    } else {
                        items(state.drafts, key = { it.draftId }) { draft ->
                            KnotTonalBlock(modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text(
                                    text = "${draft.topic.label}${if (draft.anonymous) " · 匿名" else ""}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = draft.content.ifBlank { "（空内容）" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(onClick = { actions.onDeleteDraft(draft.draftId) }) {
                                        Text("删除", color = MaterialTheme.colorScheme.error)
                                    }
                                    TextButton(onClick = { actions.onResumeDraft(draft) }) {
                                        Text("继续编辑")
                                    }
                                }
                            }
                        }
                    }
                }

                ProfileSubTab.PREFERENCES -> {
                    item {
                        KnotTonalBlock(modifier = Modifier.padding(horizontal = 16.dp)) {
                            KnotSwitchRow(
                                title = "默认匿名发帖",
                                subtitle = "发新动态时默认开启匿名身份",
                                checked = state.profile.anonymousByDefault,
                                onCheckedChange = actions::onToggleDefaultAnonymous,
                            )
                            KnotSwitchRow(
                                title = "Material You 系统动态取色",
                                subtitle = "在 Android 12+ 上跟随系统壁纸色盘",
                                checked = appearance.dynamicColor,
                                onCheckedChange = actions::onToggleDynamicColor,
                            )
                            KnotSwitchRow(
                                title = "深色模式",
                                subtitle = "在弱光环境下保护视力",
                                checked = appearance.darkMode,
                                onCheckedChange = actions::onToggleDarkMode,
                            )
                        }
                    }

                    item {
                        KnotTonalBlock(modifier = Modifier.padding(horizontal = 16.dp)) {
                            Text(
                                text = "主题色盘",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KnotColorSeed.entries.forEach { seed ->
                                    val selected = appearance.seed == seed
                                    Surface(
                                        onClick = { actions.onChangeSeed(seed) },
                                        shape = RoundedCornerShape(18.dp),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                        contentColor = if (selected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    ) {
                                        Text(
                                            text = seed.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (state.blockedUserIds.isNotEmpty()) {
                        item {
                            KnotTonalBlock(modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text(
                                    text = "已屏蔽用户",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                state.blockedUserIds.forEach { blockedId ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = blockedId,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { actions.onUnblockUser(blockedId) }) {
                                            Text("解除屏蔽")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Button(
                            onClick = actions::onSignOut,
                            shape = RoundedCornerShape(20.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(48.dp),
                        ) {
                            Text(
                                text = "退出当前账号",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.editingProfile) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = actions::onSaveProfile,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "编辑名片",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = state.editNicknameInput,
                    onValueChange = actions::onEditNicknameChange,
                    label = { Text("社区昵称") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.editInterestsInput,
                    onValueChange = actions::onEditInterestsChange,
                    label = { Text("兴趣标签（用空格或逗号分隔）") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = actions::onSaveProfile,
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("保存")
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}
