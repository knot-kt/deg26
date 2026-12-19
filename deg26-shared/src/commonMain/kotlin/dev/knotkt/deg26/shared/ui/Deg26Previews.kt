package dev.knotkt.deg26.shared.ui

import androidx.compose.runtime.Composable
import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.AuthMode
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.contracts.MediaKind
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.shared.model.AppearanceSettings
import dev.knotkt.deg26.shared.model.AuthUiState
import dev.knotkt.deg26.shared.model.Deg26TopTab
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.LocalPostDraftItem
import dev.knotkt.deg26.shared.model.MessagesSubTab
import dev.knotkt.deg26.shared.model.MessagesUiState
import dev.knotkt.deg26.shared.model.PlazaUiState
import dev.knotkt.deg26.shared.model.ProfileSubTab
import dev.knotkt.deg26.shared.model.ProfileUiState
import dev.knotkt.deg26.shared.model.RemindersUiState
import dev.knotkt.design.m3.KnotColorSeed
import dev.knotkt.design.m3.KnotTheme
import androidx.compose.ui.tooling.preview.Preview

private object PreviewDeg26Actions : Deg26UiActions {
    override fun onSignInBuiltIn(presetId: String) = Unit
    override fun onAuthModeChange(mode: AuthMode) = Unit
    override fun onAuthChannelChange(channel: AuthChannel) = Unit
    override fun onAuthIdentifierChange(value: String) = Unit
    override fun onAuthSecretChange(value: String) = Unit
    override fun onRequestOtp() = Unit
    override fun onSubmitCredentials() = Unit
    override fun onSignOut() = Unit
    override fun onSelectTopTab(tab: Deg26TopTab) = Unit
    override fun onNavigateBack() = Unit
    override fun onChangeSeed(seed: KnotColorSeed) = Unit
    override fun onToggleDarkMode(enabled: Boolean) = Unit
    override fun onToggleDynamicColor(enabled: Boolean) = Unit
    override fun onDismissToast() = Unit
    override fun onSelectFeedMode(mode: FeedMode) = Unit
    override fun onSelectTopic(topic: CampusTopic?) = Unit
    override fun onToggleSearch() = Unit
    override fun onSearchQueryChange(query: String) = Unit
    override fun onRefreshPlaza() = Unit
    override fun onLoadMorePosts() = Unit
    override fun onToggleLike(postId: String) = Unit
    override fun onOpenPostDetail(postId: String) = Unit
    override fun onClosePostDetail() = Unit
    override fun onCommentInputChange(text: String) = Unit
    override fun onSubmitComment(postId: String) = Unit
    override fun onOpenPostActionMenu(post: CampusPost) = Unit
    override fun onClosePostActionMenu() = Unit
    override fun onToggleFollowAuthor(authorId: String, postId: String) = Unit
    override fun onReportPost(postId: String, reason: SafetyReason) = Unit
    override fun onBlockAuthor(authorId: String) = Unit
    override fun onContactSeller(post: CampusPost) = Unit
    override fun onOpenComposer() = Unit
    override fun onCloseComposer(saveAsDraft: Boolean) = Unit
    override fun onComposerTopicChange(topic: CampusTopic) = Unit
    override fun onComposerContentChange(text: String) = Unit
    override fun onComposerAnonymousChange(anonymous: Boolean) = Unit
    override fun onComposerUsedTitleChange(title: String) = Unit
    override fun onComposerUsedPriceChange(price: String) = Unit
    override fun onFillLostHeadphoneDemo() = Unit
    override fun onPickPostImage() = Unit
    override fun onCapturePostPhoto() = Unit
    override fun onPublishPost() = Unit
    override fun onResumeDraft(draft: LocalPostDraftItem) = Unit
    override fun onDeleteDraft(draftId: String) = Unit
    override fun onSelectMessagesSubTab(tab: MessagesSubTab) = Unit
    override fun onOpenConversation(conversationId: String) = Unit
    override fun onCloseConversation() = Unit
    override fun onAcceptMessageRequest(requestId: String) = Unit
    override fun onDeclineMessageRequest(requestId: String) = Unit
    override fun onChatInputChange(text: String) = Unit
    override fun onSendChatText() = Unit
    override fun onPickChatImage() = Unit
    override fun onToggleVoiceRecord() = Unit
    override fun onTogglePlayAudio(objectKey: String) = Unit
    override fun onToggleCreateGroupSheet(open: Boolean) = Unit
    override fun onNewGroupNameChange(name: String) = Unit
    override fun onCreateGroup() = Unit
    override fun onSelectReminderKind(kind: ReminderKind?) = Unit
    override fun onOpenReminder(reminder: CampusReminder) = Unit
    override fun onMarkAllRemindersRead() = Unit
    override fun onSelectProfileSubTab(tab: ProfileSubTab) = Unit
    override fun onToggleDefaultAnonymous(enabled: Boolean) = Unit
    override fun onStartEditProfile() = Unit
    override fun onEditNicknameChange(value: String) = Unit
    override fun onEditInterestsChange(value: String) = Unit
    override fun onSaveProfile() = Unit
    override fun onUnblockUser(userId: String) = Unit
}

private val previewPosts = listOf(
    CampusPost(
        id = "p1",
        authorId = "u2",
        authorAlias = "二食堂干饭王",
        authorAvatarLabel = "饭",
        topic = CampusTopic.USED_ITEM,
        content = "毕业出一部几乎全新的降噪耳机，松江四期楼下可面交。",
        usedItem = UsedItemSpec(
            title = "Sony WH-1000XM5",
            priceYuan = 1280,
            condition = "九五新",
            pickupZone = "松江四期",
        ),
        likeCount = 14,
        commentCount = 3,
        likedByViewer = true,
        createdAtEpochMillis = 1_766_100_000_000L,
    ),
    CampusPost(
        id = "p2",
        authorId = "u3",
        authorAlias = "图书馆守夜人",
        authorAvatarLabel = "图",
        anonymous = true,
        topic = CampusTopic.LOST_AND_FOUND,
        content = "三楼静音区捡到一把白色蓝牙耳机盒，已交到一楼失物招领台。",
        media = listOf(
            MediaDescriptor(
                objectKey = "preview/earbud.jpg",
                kind = MediaKind.IMAGE,
                mimeType = "image/jpeg",
                sizeBytes = 20480L,
                caption = "三楼静音区",
            ),
        ),
        likeCount = 9,
        commentCount = 2,
        createdAtEpochMillis = 1_766_101_200_000L,
    ),
)

private val previewConversations = listOf(
    ConversationSummary(
        id = "c1",
        kind = ConversationKind.DIRECT,
        title = "二食堂干饭王",
        avatarLabel = "饭",
        peerUserId = "u2",
        lastPreview = "今晚七点四期门口方便吗？",
        lastMessageEpochMillis = 1_766_102_000_000L,
        unreadCount = 2,
    ),
    ConversationSummary(
        id = "g1",
        kind = ConversationKind.GROUP,
        title = "周三晚羽毛球小群",
        avatarLabel = "羽",
        memberCount = 11,
        maxMembers = 20,
        lastPreview = "已订好 3 号场地",
        lastMessageEpochMillis = 1_766_101_800_000L,
        unreadCount = 0,
    ),
)

private val previewMessages = listOf(
    CampusChatMessage(
        id = "m1",
        conversationId = "c1",
        clientMessageId = "cm1",
        senderId = "u2",
        senderNickname = "二食堂干饭王",
        content = "耳机还在，配件齐全。",
        createdAtEpochMillis = 1_766_101_900_000L,
    ),
    CampusChatMessage(
        id = "m2",
        conversationId = "c1",
        clientMessageId = "cm2",
        senderId = "builtin-deg26-captain",
        senderNickname = "松江夜航船",
        content = "好呀，今晚下课我去取！",
        createdAtEpochMillis = 1_766_102_000_000L,
    ),
)

private val previewRequests = listOf(
    DirectMessageRequestItem(
        id = "r1",
        senderId = "u4",
        senderNickname = "西操场慢跑",
        senderAvatarLabel = "跑",
        contextLabel = "来自失物动态",
        greeting = "你好，请问耳机盒上有没有蓝色贴纸？",
        createdAtEpochMillis = 1_766_101_500_000L,
    ),
)

private val previewReminders = listOf(
    CampusReminder(
        id = "rm1",
        kind = ReminderKind.SYSTEM_ANNOUNCEMENT,
        title = "26° 校园社区公约",
        body = "保持友善与克制，真实身份永不对外展示。",
        pinned = true,
        read = false,
        target = ReminderTarget.None,
        createdAtEpochMillis = 1_766_100_000_000L,
    ),
    CampusReminder(
        id = "rm2",
        kind = ReminderKind.SIGNAL_DISCOVERY,
        title = "发现可能匹配的失物线索",
        body = "图书馆三楼静音区有人捡到白色蓝牙耳机盒。",
        pinned = false,
        read = false,
        target = ReminderTarget.PostDetail("p2"),
        createdAtEpochMillis = 1_766_101_200_000L,
    ),
)

@Preview
@Composable
fun Deg26AuthScreenPreview() {
    KnotTheme(seed = KnotColorSeed.SLATE, dynamicColor = false) {
        Deg26AuthScreen(state = AuthUiState(), actions = PreviewDeg26Actions)
    }
}

@Preview
@Composable
fun Deg26PlazaScreenPreview() {
    KnotTheme(seed = KnotColorSeed.SLATE, dynamicColor = false) {
        PlazaScreen(
            state = PlazaUiState(posts = previewPosts),
            viewerAvatarLabel = "航",
            actions = PreviewDeg26Actions,
        )
    }
}

@Preview
@Composable
fun Deg26MessagesScreenPreview() {
    KnotTheme(seed = KnotColorSeed.SLATE, dynamicColor = false) {
        MessagesScreen(
            state = MessagesUiState(
                conversations = previewConversations,
                incomingRequests = previewRequests,
                activeConversationId = "c1",
                activeMessages = previewMessages,
            ),
            viewerUserId = "builtin-deg26-captain",
            actions = PreviewDeg26Actions,
        )
    }
}

@Preview
@Composable
fun Deg26RemindersScreenPreview() {
    KnotTheme(seed = KnotColorSeed.SLATE, dynamicColor = false) {
        RemindersScreen(
            state = RemindersUiState(reminders = previewReminders, unreadCount = 2),
            actions = PreviewDeg26Actions,
        )
    }
}

@Preview
@Composable
fun Deg26ProfileScreenPreview() {
    KnotTheme(seed = KnotColorSeed.SLATE, dynamicColor = false) {
        ProfileScreen(
            state = ProfileUiState(
                subTab = ProfileSubTab.PREFERENCES,
                myPosts = previewPosts.take(1),
            ),
            appearance = AppearanceSettings(seed = KnotColorSeed.SLATE, dynamicColor = false),
            actions = PreviewDeg26Actions,
        )
    }
}

@Preview
@Composable
fun Deg26AppShellPreview() {
    Deg26AppShell(
        appearance = AppearanceSettings(seed = KnotColorSeed.SLATE, dynamicColor = false),
        currentTab = Deg26TopTab.PLAZA,
        authState = AuthUiState(
            session = AuthSession(
                userId = "builtin-deg26-captain",
                accessToken = "preview",
                displayName = "松江夜航船",
                avatarLabel = "航",
                channel = AuthChannel.BUILT_IN,
                isBuiltIn = true,
            ),
        ),
        plazaState = PlazaUiState(posts = previewPosts),
        messagesState = MessagesUiState(
            conversations = previewConversations,
            incomingRequests = previewRequests,
        ),
        remindersState = RemindersUiState(reminders = previewReminders, unreadCount = 2),
        profileState = ProfileUiState(myPosts = previewPosts.take(1)),
        actions = PreviewDeg26Actions,
    )
}
