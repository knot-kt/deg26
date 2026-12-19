package dev.knotkt.deg26.shared.model

import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.AuthMode
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.BuiltInAccountSpec
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusComment
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusProfile
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.design.m3.KnotColorSeed

enum class Deg26TopTab(val label: String) {
    PLAZA("广场"),
    MESSAGES("消息"),
    REMINDERS("提醒"),
    ME("我的"),
}

sealed class Deg26NavRoute {
    data class Tab(val tab: Deg26TopTab) : Deg26NavRoute()
    data class PostDetail(val postId: String) : Deg26NavRoute()
    data class ChatThread(val conversationId: String) : Deg26NavRoute()
}

data class LocalPostDraftItem(
    val draftId: String,
    val topic: CampusTopic,
    val content: String,
    val anonymous: Boolean = false,
    val usedTitle: String = "",
    val usedPriceYuan: String = "",
    val updatedAtEpochMillis: Long = 0L,
)

data class AppearanceSettings(
    val seed: KnotColorSeed = KnotColorSeed.SLATE,
    val darkMode: Boolean = false,
    val dynamicColor: Boolean = true,
)

data class AuthUiState(
    val restoring: Boolean = false,
    val session: AuthSession? = null,
    val builtInAccounts: List<BuiltInAccountSpec> = Deg26BuiltInAccounts.ALL,
    val selectedMode: AuthMode = AuthMode.BUILT_IN_PRESET,
    val channel: AuthChannel = AuthChannel.PHONE,
    val identifierInput: String = "13800262026",
    val codeOrSecretInput: String = "123456",
    val otpPreviewHint: String? = null,
    val isSubmitting: Boolean = false,
    val isOfflineFallback: Boolean = false,
    val serverOnline: Boolean? = null,
    val errorMessage: String? = null,
)

data class PostComposerState(
    val visible: Boolean = false,
    val topic: CampusTopic = CampusTopic.LOST_AND_FOUND,
    val content: String = "",
    val anonymous: Boolean = false,
    val usedTitle: String = "",
    val usedPriceYuan: String = "",
    val usedCondition: String = "九五新",
    val usedPickupZone: String = "松江四期宿舍区",
    val attachments: List<MediaDescriptor> = emptyList(),
    val isPublishing: Boolean = false,
)

data class PlazaUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val feedMode: FeedMode = FeedMode.RECOMMENDED,
    val selectedTopic: CampusTopic? = null,
    val searchActive: Boolean = false,
    val searchQuery: String = "",
    val posts: List<CampusPost> = emptyList(),
    val nextCursor: String? = null,
    val activeDetailPost: CampusPost? = null,
    val activeDetailComments: List<CampusComment> = emptyList(),
    val commentInput: String = "",
    val actionSheetPost: CampusPost? = null,
    val composer: PostComposerState = PostComposerState(),
    val toastMessage: String? = null,
)

enum class MessagesSubTab(val label: String) {
    CONVERSATIONS("会话"),
    REQUESTS("请求"),
    GROUPS("小群"),
}

data class MessagesUiState(
    val isLoading: Boolean = false,
    val realtimeOnline: Boolean = true,
    val subTab: MessagesSubTab = MessagesSubTab.CONVERSATIONS,
    val conversations: List<ConversationSummary> = emptyList(),
    val incomingRequests: List<DirectMessageRequestItem> = emptyList(),
    val activeConversationId: String? = null,
    val activeMessages: List<CampusChatMessage> = emptyList(),
    val messageInput: String = "",
    val playingAudioKey: String? = null,
    val isRecordingVoice: Boolean = false,
    val createGroupSheetOpen: Boolean = false,
    val newGroupNameInput: String = "",
)

data class RemindersUiState(
    val isLoading: Boolean = false,
    val selectedKind: ReminderKind? = null,
    val reminders: List<CampusReminder> = emptyList(),
    val unreadCount: Int = 0,
)

enum class ProfileSubTab(val label: String) {
    MY_POSTS("动态"),
    DRAFTS("草稿"),
    PREFERENCES("偏好设置"),
}

data class ProfileUiState(
    val profile: CampusProfile = CampusProfile(
        userId = "builtin-deg26-captain",
        nickname = "松江夜航船",
        avatarLabel = "航",
        interests = listOf("Kotlin", "考研408", "羽毛球", "摄影"),
        anonymousByDefault = false,
    ),
    val subTab: ProfileSubTab = ProfileSubTab.MY_POSTS,
    val myPosts: List<CampusPost> = emptyList(),
    val drafts: List<LocalPostDraftItem> = emptyList(),
    val blockedUserIds: List<String> = emptyList(),
    val editingProfile: Boolean = false,
    val editNicknameInput: String = "",
    val editInterestsInput: String = "",
)

interface Deg26UiActions {
    // Auth
    fun onSignInBuiltIn(presetId: String)
    fun onAuthModeChange(mode: AuthMode)
    fun onAuthChannelChange(channel: AuthChannel)
    fun onAuthIdentifierChange(value: String)
    fun onAuthSecretChange(value: String)
    fun onRequestOtp()
    fun onSubmitCredentials()
    fun onSignOut()

    // Navigation & Appearance
    fun onSelectTopTab(tab: Deg26TopTab)
    fun onNavigateBack()
    fun onChangeSeed(seed: KnotColorSeed)
    fun onToggleDarkMode(enabled: Boolean)
    fun onToggleDynamicColor(enabled: Boolean)
    fun onDismissToast()

    // Plaza
    fun onSelectFeedMode(mode: FeedMode)
    fun onSelectTopic(topic: CampusTopic?)
    fun onToggleSearch()
    fun onSearchQueryChange(query: String)
    fun onRefreshPlaza()
    fun onLoadMorePosts()
    fun onToggleLike(postId: String)
    fun onOpenPostDetail(postId: String)
    fun onClosePostDetail()
    fun onCommentInputChange(text: String)
    fun onSubmitComment(postId: String)
    fun onOpenPostActionMenu(post: CampusPost)
    fun onClosePostActionMenu()
    fun onToggleFollowAuthor(authorId: String, postId: String)
    fun onReportPost(postId: String, reason: SafetyReason = SafetyReason.OTHER)
    fun onBlockAuthor(authorId: String)
    fun onContactSeller(post: CampusPost)

    // Composer & Drafts
    fun onOpenComposer()
    fun onCloseComposer(saveAsDraft: Boolean = false)
    fun onComposerTopicChange(topic: CampusTopic)
    fun onComposerContentChange(text: String)
    fun onComposerAnonymousChange(anonymous: Boolean)
    fun onComposerUsedTitleChange(title: String)
    fun onComposerUsedPriceChange(price: String)
    fun onFillLostHeadphoneDemo()
    fun onPickPostImage()
    fun onCapturePostPhoto()
    fun onPublishPost()
    fun onResumeDraft(draft: LocalPostDraftItem)
    fun onDeleteDraft(draftId: String)

    // Messages & Groups
    fun onSelectMessagesSubTab(tab: MessagesSubTab)
    fun onOpenConversation(conversationId: String)
    fun onCloseConversation()
    fun onAcceptMessageRequest(requestId: String)
    fun onDeclineMessageRequest(requestId: String)
    fun onChatInputChange(text: String)
    fun onSendChatText()
    fun onPickChatImage()
    fun onToggleVoiceRecord()
    fun onTogglePlayAudio(objectKey: String)
    fun onToggleCreateGroupSheet(open: Boolean)
    fun onNewGroupNameChange(name: String)
    fun onCreateGroup()

    // Reminders
    fun onSelectReminderKind(kind: ReminderKind?)
    fun onOpenReminder(reminder: CampusReminder)
    fun onMarkAllRemindersRead()

    // Profile
    fun onSelectProfileSubTab(tab: ProfileSubTab)
    fun onToggleDefaultAnonymous(enabled: Boolean)
    fun onStartEditProfile()
    fun onEditNicknameChange(value: String)
    fun onEditInterestsChange(value: String)
    fun onSaveProfile()
    fun onUnblockUser(userId: String)
}
