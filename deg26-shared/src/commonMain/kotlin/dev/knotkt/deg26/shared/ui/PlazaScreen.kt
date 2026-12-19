package dev.knotkt.deg26.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.shared.model.Deg26TopTab
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.PlazaUiState
import dev.knotkt.design.m3.KnotEmptyState
import dev.knotkt.design.m3.KnotFeedSafeBottomPadding
import dev.knotkt.design.m3.KnotIcons
import dev.knotkt.design.m3.KnotPrimaryTabs
import dev.knotkt.design.m3.KnotSkeletonList
import dev.knotkt.design.m3.KnotTonalBlock
import dev.knotkt.design.m3.KnotTopBar
import dev.knotkt.design.m3.KnotTopicPillRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlazaScreen(
    state: PlazaUiState,
    viewerAvatarLabel: String,
    actions: Deg26UiActions,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val topicLabels = listOf("全部") + CampusTopic.entries.map { it.label }
    val selectedTopicLabel = state.selectedTopic?.label ?: "全部"

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Tier 1: Minimalist Top Bar + Avatar button
            KnotTopBar(
                title = "广场",
                searchActive = state.searchActive,
                searchQuery = state.searchQuery,
                searchPlaceholder = "搜索动态、闲置或同学...",
                onSearchToggle = actions::onToggleSearch,
                onSearchQueryChange = actions::onSearchQueryChange,
                trailingContent = {
                    Spacer(modifier = Modifier.width(4.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable { actions.onSelectTopTab(Deg26TopTab.ME) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Deg26AvatarCircle(
                            label = viewerAvatarLabel,
                            size = 34.dp,
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                },
            )

            // Tier 2: FeedMode Tabs
            KnotPrimaryTabs(
                tabs = FeedMode.entries.map { it.label },
                selectedIndex = FeedMode.entries.indexOf(state.feedMode).coerceAtLeast(0),
                onSelect = { idx -> actions.onSelectFeedMode(FeedMode.entries[idx]) },
            )

            // Tier 3: Borderless Topic Pills
            KnotTopicPillRow(
                topics = topicLabels,
                selectedTopic = selectedTopicLabel,
                onSelect = { label ->
                    val topic = CampusTopic.entries.firstOrNull { it.label == label }
                    actions.onSelectTopic(topic)
                },
            )

            when {
                state.isLoading && state.posts.isEmpty() -> KnotSkeletonList(count = 4)
                state.posts.isEmpty() -> KnotEmptyState(
                    title = "还没有匹配的动态",
                    subtitle = "试试切换话题标签，或成为第一个发声的同学。",
                    actionLabel = "发动态",
                    onAction = actions::onOpenComposer,
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = KnotFeedSafeBottomPadding),
                ) {
                    items(state.posts, key = { it.id }) { post ->
                        PlazaPostItem(
                            post = post,
                            onOpenDetail = { actions.onOpenPostDetail(post.id) },
                            onOpenMenu = { actions.onOpenPostActionMenu(post) },
                            onToggleLike = { actions.onToggleLike(post.id) },
                            onContactSeller = { actions.onContactSeller(post) },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        )
                    }
                    if (!state.nextCursor.isNullOrBlank()) {
                        item(key = "load-more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                TextButton(onClick = actions::onLoadMorePosts) {
                                    Text("加载更多")
                                }
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = actions::onOpenComposer,
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            Icon(
                imageVector = KnotIcons.Add,
                contentDescription = "发动态",
            )
        }
    }

    // Overflow Action Sheet
    val actionPost = state.actionSheetPost
    if (actionPost != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = actions::onClosePostActionMenu,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (!actionPost.anonymous) {
                    ActionSheetRow(
                        label = if (actionPost.followingAuthor) "取消关注作者" else "关注作者",
                        onClick = {
                            actions.onToggleFollowAuthor(actionPost.authorId, actionPost.id)
                            actions.onClosePostActionMenu()
                        },
                    )
                }
                ActionSheetRow(
                    label = "举报此动态",
                    onClick = {
                        actions.onReportPost(actionPost.id, SafetyReason.OTHER)
                        actions.onClosePostActionMenu()
                    },
                )
                ActionSheetRow(
                    label = "屏蔽作者",
                    isDestructive = true,
                    onClick = {
                        actions.onBlockAuthor(actionPost.authorId)
                        actions.onClosePostActionMenu()
                    },
                )
                ActionSheetRow(
                    label = "取消",
                    onClick = actions::onClosePostActionMenu,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    // Post Detail & Comments Sheet
    val detailPost = state.activeDetailPost
    if (detailPost != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = actions::onClosePostDetail,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlazaPostHeader(
                    post = detailPost,
                    onOpenMenu = { actions.onOpenPostActionMenu(detailPost) },
                )
                Text(
                    text = detailPost.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (detailPost.usedItem != null) {
                    UsedItemTonalCard(
                        post = detailPost,
                        onContactSeller = { actions.onContactSeller(detailPost) },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Text(
                    text = "评论 (${state.activeDetailComments.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (state.activeDetailComments.isEmpty()) {
                    Text(
                        text = "还没有评论，来说两句吧。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.activeDetailComments, key = { it.id }) { comment ->
                                KnotTonalBlock {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = if (comment.anonymous) "匿名同学" else comment.authorAlias,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = formatDeg26Time(comment.createdAtEpochMillis),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = comment.content,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.commentInput,
                        onValueChange = actions::onCommentInputChange,
                        placeholder = { Text("写下你的评论...") },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { actions.onSubmitComment(detailPost.id) },
                        enabled = state.commentInput.isNotBlank(),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Text("发送")
                    }
                }
            }
        }
    }

    // Post Composer Sheet
    if (state.composer.visible) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actions.onCloseComposer(saveAsDraft = false) },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Top action bar: Cancel / Title / Publish
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = { actions.onCloseComposer(saveAsDraft = false) }) {
                        Text("取消")
                    }
                    Text(
                        text = "新动态",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Button(
                        onClick = actions::onPublishPost,
                        enabled = !state.composer.isPublishing && state.composer.content.isNotBlank(),
                        shape = RoundedCornerShape(18.dp),
                    ) {
                        Text("发布")
                    }
                }

                // Topic pills
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CampusTopic.entries.forEach { topic ->
                        val selected = state.composer.topic == topic
                        Surface(
                            onClick = { actions.onComposerTopicChange(topic) },
                            shape = RoundedCornerShape(18.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            contentColor = if (selected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        ) {
                            Text(
                                text = topic.label,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            )
                        }
                    }
                }

                // Conditional Used-Item 2-column inputs
                if (state.composer.topic == CampusTopic.USED_ITEM) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = state.composer.usedTitle,
                            onValueChange = actions::onComposerUsedTitleChange,
                            label = { Text("物品名称") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1.6f),
                        )
                        OutlinedTextField(
                            value = state.composer.usedPriceYuan,
                            onValueChange = actions::onComposerUsedPriceChange,
                            label = { Text("价格 (¥)") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                OutlinedTextField(
                    value = state.composer.content,
                    onValueChange = actions::onComposerContentChange,
                    placeholder = { Text("分享校园里的新鲜事、失物线索或闲置好物...") },
                    minLines = 4,
                    maxLines = 8,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (state.composer.attachments.isNotEmpty()) {
                    MediaPreviewRow(media = state.composer.attachments)
                }

                // Bottom toolbar: Quick demo pill + Image + Camera + Anonymous Switch
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Surface(
                            onClick = actions::onFillLostHeadphoneDemo,
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = "填入失物示例",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        IconButton(onClick = actions::onPickPostImage) {
                            Icon(
                                imageVector = KnotIcons.Image,
                                contentDescription = "添加图片",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = actions::onCapturePostPhoto) {
                            Icon(
                                imageVector = KnotIcons.Camera,
                                contentDescription = "拍照",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "匿名发布",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Switch(
                            checked = state.composer.anonymous,
                            onCheckedChange = actions::onComposerAnonymousChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlazaPostItem(
    post: CampusPost,
    onOpenDetail: () -> Unit,
    onOpenMenu: () -> Unit,
    onToggleLike: () -> Unit,
    onContactSeller: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlazaPostHeader(post = post, onOpenMenu = onOpenMenu)

        Text(
            text = post.content,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )

        if (post.usedItem != null) {
            UsedItemTonalCard(
                post = post,
                onContactSeller = onContactSeller,
            )
        }

        if (post.media.isNotEmpty()) {
            MediaPreviewRow(media = post.media)
        }

        // Minimalist left-aligned footer (Like & Comment only; right side 100% open whitespace)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onToggleLike)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (post.likedByViewer) KnotIcons.HeartFilled else KnotIcons.HeartOutlined,
                    contentDescription = "点赞",
                    tint = if (post.likedByViewer) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = post.likeCount.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (post.likedByViewer) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenDetail)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = KnotIcons.Comment,
                    contentDescription = "评论",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = post.commentCount.toString(),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PlazaPostHeader(
    post: CampusPost,
    onOpenMenu: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Deg26AvatarCircle(
            label = if (post.anonymous) "匿" else post.authorAvatarLabel,
            size = 36.dp,
            containerColor = if (post.anonymous) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (post.anonymous) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        )
        Spacer(modifier = Modifier.width(10.dp))
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (post.anonymous) "匿名同学" else post.authorAlias,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = " · ${formatDeg26Time(post.createdAtEpochMillis)} · ${post.topic.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onOpenMenu,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = KnotIcons.MoreHoriz,
                contentDescription = "更多操作",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UsedItemTonalCard(
    post: CampusPost,
    onContactSeller: () -> Unit,
) {
    val item = post.usedItem ?: return
    KnotTonalBlock {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "¥${item.priceYuan}",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "${item.condition} · ${item.pickupZone} · ${item.status.label}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                onClick = onContactSeller,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = "私信卖家",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun MediaPreviewRow(media: List<MediaDescriptor>) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        media.take(2).forEach { descriptor ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(112.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = KnotIcons.Image,
                        contentDescription = descriptor.caption,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                    if (!descriptor.caption.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = descriptor.caption ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionSheetRow(
    label: String,
    isDestructive: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isDestructive) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}
