package dev.knotkt.deg26.shared.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.knotkt.contracts.MediaKind
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.DeliveryState
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.MessagesSubTab
import dev.knotkt.deg26.shared.model.MessagesUiState
import dev.knotkt.design.m3.KnotEmptyState
import dev.knotkt.design.m3.KnotIcons
import dev.knotkt.design.m3.KnotListDetailLayout
import dev.knotkt.design.m3.KnotPrimaryTabs
import dev.knotkt.design.m3.KnotSkeletonList
import dev.knotkt.design.m3.KnotTonalBlock
import dev.knotkt.design.m3.KnotTopBar
import dev.knotkt.design.m3.KnotVoicePill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(
    state: MessagesUiState,
    viewerUserId: String,
    actions: Deg26UiActions,
    modifier: Modifier = Modifier,
) {
    val activeConversation = state.conversations.firstOrNull { it.id == state.activeConversationId }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        val isExpanded = maxWidth >= 720.dp

        KnotListDetailLayout(
            isExpanded = isExpanded,
            showDetailOnCompact = activeConversation != null,
            listPane = {
                MessagesListPane(state = state, actions = actions)
            },
            detailPane = {
                if (activeConversation != null) {
                    ChatThreadContent(
                        conversation = activeConversation,
                        messages = state.activeMessages,
                        viewerUserId = viewerUserId,
                        messageInput = state.messageInput,
                        playingAudioKey = state.playingAudioKey,
                        isRecordingVoice = state.isRecordingVoice,
                        showBackButton = !isExpanded,
                        actions = actions,
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        KnotEmptyState(
                            title = "选择一个会话",
                            subtitle = "从左侧列表中点开私信或小群开始对话。",
                        )
                    }
                }
            },
        )
    }

    if (state.createGroupSheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { actions.onToggleCreateGroupSheet(false) },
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
                    text = "新建兴趣小群",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "最多支持 20 人，适合课程学习、羽毛球约局或同宿舍楼交流。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = state.newGroupNameInput,
                    onValueChange = actions::onNewGroupNameChange,
                    label = { Text("小群名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = actions::onCreateGroup,
                    enabled = state.newGroupNameInput.isNotBlank(),
                    shape = RoundedCornerShape(22.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text("创建小群")
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun MessagesListPane(
    state: MessagesUiState,
    actions: Deg26UiActions,
) {
    val tabLabels = listOf(
        MessagesSubTab.CONVERSATIONS.label,
        "${MessagesSubTab.REQUESTS.label} (${state.incomingRequests.size})",
        MessagesSubTab.GROUPS.label,
    )
    val selectedTabIndex = MessagesSubTab.entries.indexOf(state.subTab).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        KnotTopBar(
            title = "消息",
            trailingContent = {
                TextButton(onClick = { actions.onToggleCreateGroupSheet(true) }) {
                    Text("+ 建小群")
                }
            },
        )
        KnotPrimaryTabs(
            tabs = tabLabels,
            selectedIndex = selectedTabIndex,
            onSelect = { idx -> actions.onSelectMessagesSubTab(MessagesSubTab.entries[idx]) },
        )

        when {
            state.isLoading && state.conversations.isEmpty() && state.incomingRequests.isEmpty() -> {
                KnotSkeletonList(count = 4)
            }
            state.subTab == MessagesSubTab.REQUESTS -> {
                if (state.incomingRequests.isEmpty()) {
                    KnotEmptyState(
                        title = "暂无私信请求",
                        subtitle = "来自广场的新私信请求会在这里等待你的确认。",
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.incomingRequests, key = { it.id }) { request ->
                            MessageRequestCard(
                                request = request,
                                onAccept = { actions.onAcceptMessageRequest(request.id) },
                                onDecline = { actions.onDeclineMessageRequest(request.id) },
                            )
                        }
                    }
                }
            }
            else -> {
                val filtered = if (state.subTab == MessagesSubTab.GROUPS) {
                    state.conversations.filter { it.kind == ConversationKind.GROUP }
                } else {
                    state.conversations
                }
                if (filtered.isEmpty()) {
                    KnotEmptyState(
                        title = if (state.subTab == MessagesSubTab.GROUPS) "还没有加入小群" else "还没有会话",
                        subtitle = "点击右上角建一个小群，或者从广场联系感兴趣的人。",
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(filtered, key = { it.id }) { conversation ->
                            ConversationRow(
                                conversation = conversation,
                                selected = conversation.id == state.activeConversationId,
                                onClick = { actions.onOpenConversation(conversation.id) },
                            )
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Deg26AvatarCircle(
            label = conversation.avatarLabel,
            size = 44.dp,
            containerColor = if (conversation.kind == ConversationKind.GROUP) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (conversation.kind == ConversationKind.GROUP) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = if (conversation.unreadCount > 0) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatDeg26Time(conversation.lastMessageEpochMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = conversation.lastPreview.ifBlank { "点击开始聊天" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (conversation.unreadCount > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = conversation.unreadCount.coerceAtMost(99).toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageRequestCard(
    request: DirectMessageRequestItem,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    KnotTonalBlock {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Deg26AvatarCircle(
                label = request.senderAvatarLabel,
                size = 40.dp,
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = request.senderNickname,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = request.contextLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = formatDeg26Time(request.createdAtEpochMillis),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = request.greeting,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDecline) {
                Text("忽略")
            }
            Spacer(modifier = Modifier.width(6.dp))
            Button(
                onClick = onAccept,
                shape = RoundedCornerShape(18.dp),
            ) {
                Text("接受")
            }
        }
    }
}

@Composable
private fun ChatThreadContent(
    conversation: ConversationSummary,
    messages: List<CampusChatMessage>,
    viewerUserId: String,
    messageInput: String,
    playingAudioKey: String?,
    isRecordingVoice: Boolean,
    showBackButton: Boolean,
    actions: Deg26UiActions,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        // Header (respect status bar only when full-screen on compact phones)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (showBackButton) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showBackButton) {
                IconButton(
                    onClick = actions::onCloseConversation,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = KnotIcons.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (conversation.kind == ConversationKind.GROUP) {
                        "${conversation.memberCount}/${conversation.maxMembers} 人小群"
                    } else {
                        "半匿名私信"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        // Message stream
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(messages, key = { it.clientMessageId.ifBlank { it.id } }) { message ->
                val isMine = message.senderId == viewerUserId
                ChatBubbleRow(
                    message = message,
                    isMine = isMine,
                    playingAudioKey = playingAudioKey,
                    onTogglePlayAudio = actions::onTogglePlayAudio,
                )
            }
        }

        // Bottom composer bar (extend tonal surface behind gesture bar, pad controls for nav bar & IME)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = actions::onToggleVoiceRecord) {
                    Icon(
                        imageVector = KnotIcons.Mic,
                        contentDescription = if (isRecordingVoice) "停止录音" else "语音",
                        tint = if (isRecordingVoice) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                IconButton(onClick = actions::onPickChatImage) {
                    Icon(
                        imageVector = KnotIcons.Image,
                        contentDescription = "图片",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = messageInput,
                    onValueChange = actions::onChatInputChange,
                    placeholder = { Text(if (isRecordingVoice) "录音中..." else "发送消息...") },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Surface(
                    onClick = actions::onSendChatText,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = KnotIcons.Send,
                            contentDescription = "发送",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubbleRow(
    message: CampusChatMessage,
    isMine: Boolean,
    playingAudioKey: String?,
    onTogglePlayAudio: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start,
    ) {
        if (!isMine) {
            Text(
                text = message.senderNickname,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 3.dp),
            )
        }
        val audioAttachments = message.media.filter { it.kind == MediaKind.AUDIO }
        val imageAttachments = message.media.filter { it.kind == MediaKind.IMAGE }

        audioAttachments.forEach { audio ->
            KnotVoicePill(
                durationSeconds = ((audio.durationMillis ?: 3000L) / 1000L).toInt().coerceAtLeast(1),
                isPlaying = playingAudioKey == audio.objectKey,
                isMine = isMine,
                onClick = { onTogglePlayAudio(audio.objectKey) },
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        imageAttachments.forEach { image ->
            Box(
                modifier = Modifier
                    .widthIn(max = 220.dp)
                    .height(120.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(12.dp),
                ) {
                    Icon(
                        imageVector = KnotIcons.Image,
                        contentDescription = image.caption,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = image.caption ?: "图片",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        if (message.content.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isMine) 18.dp else 6.dp,
                    bottomEnd = if (isMine) 6.dp else 18.dp,
                ),
                color = if (isMine) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                contentColor = if (isMine) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.widthIn(max = 280.dp),
            ) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        val statusText = when {
            isMine && message.deliveryState == DeliveryState.PENDING_LOCAL -> "发送中 · ${formatDeg26Time(message.createdAtEpochMillis)}"
            isMine && message.deliveryState == DeliveryState.FAILED -> "发送失败 · ${formatDeg26Time(message.createdAtEpochMillis)}"
            else -> formatDeg26Time(message.createdAtEpochMillis)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = if (message.deliveryState == DeliveryState.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
        )
    }
}
