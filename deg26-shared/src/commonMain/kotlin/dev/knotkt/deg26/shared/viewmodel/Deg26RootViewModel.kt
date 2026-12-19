package dev.knotkt.deg26.shared.viewmodel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.AuthMode
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.MediaKind
import dev.knotkt.contracts.RequestOtpRequest
import dev.knotkt.contracts.SignInRequest
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.contracts.UsedItemStatus
import dev.knotkt.deg26.shared.data.Deg26AuthOutcome
import dev.knotkt.deg26.shared.data.Deg26Repository
import dev.knotkt.deg26.shared.model.AppearanceSettings
import dev.knotkt.deg26.shared.model.AuthUiState
import dev.knotkt.deg26.shared.model.Deg26NavRoute
import dev.knotkt.deg26.shared.model.Deg26TopTab
import dev.knotkt.deg26.shared.model.Deg26UiActions
import dev.knotkt.deg26.shared.model.LocalPostDraftItem
import dev.knotkt.deg26.shared.model.MessagesSubTab
import dev.knotkt.deg26.shared.model.MessagesUiState
import dev.knotkt.deg26.shared.model.PlazaUiState
import dev.knotkt.deg26.shared.model.PostComposerState
import dev.knotkt.deg26.shared.model.ProfileSubTab
import dev.knotkt.deg26.shared.model.ProfileUiState
import dev.knotkt.deg26.shared.model.RemindersUiState
import dev.knotkt.deg26.shared.ui.Deg26AppShell
import dev.knotkt.design.m3.KnotColorSeed
import dev.knotkt.design.m3.KnotNavBackStack
import dev.knotkt.realtime.RealtimeConnectionState
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Root `26° (deg26)` Lifecycle [ViewModel] implementing strict Unidirectional Data Flow,
 * offline-first SQLite synchronization, and Jetpack Navigation 3 typed deep-link routing.
 */
class Deg26RootViewModel(
    val repository: Deg26Repository = Deg26Repository(),
    coroutineScope: CoroutineScope? = null,
) : ViewModel(), Deg26UiActions {

    private val ownsScope: Boolean = coroutineScope == null
    private val scope: CoroutineScope = coroutineScope ?: createSafeMainOrDefaultScope()

    val navBackStack: KnotNavBackStack<Deg26NavRoute> =
        KnotNavBackStack(Deg26NavRoute.Tab(Deg26TopTab.PLAZA))

    private val _appearance = MutableStateFlow(AppearanceSettings())
    val appearance: StateFlow<AppearanceSettings> = _appearance.asStateFlow()

    private val _currentTab = MutableStateFlow(Deg26TopTab.PLAZA)
    val currentTab: StateFlow<Deg26TopTab> = _currentTab.asStateFlow()

    private val _authState = MutableStateFlow(AuthUiState())
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    private val _plazaState = MutableStateFlow(PlazaUiState())
    val plazaState: StateFlow<PlazaUiState> = _plazaState.asStateFlow()

    private val _messagesState = MutableStateFlow(MessagesUiState())
    val messagesState: StateFlow<MessagesUiState> = _messagesState.asStateFlow()

    private val _remindersState = MutableStateFlow(RemindersUiState())
    val remindersState: StateFlow<RemindersUiState> = _remindersState.asStateFlow()

    private val _profileState = MutableStateFlow(ProfileUiState())
    val profileState: StateFlow<ProfileUiState> = _profileState.asStateFlow()

    private var activeResumedDraftId: String? = null

    init {
        scope.launch {
            _appearance.value = repository.loadAppearance()
            _authState.update { it.copy(restoring = true) }
            val restored = repository.restoreSession(realtimeScope = scope)
            if (restored != null) {
                _authState.update {
                    it.copy(
                        restoring = false,
                        session = restored,
                        isOfflineFallback = repository.isOfflineFallback.value,
                        errorMessage = null,
                    )
                }
                hydrateAllTabsFromSqlite(restored)
            } else {
                _authState.update { it.copy(restoring = false) }
                refreshServerHealth()
            }
        }

        scope.launch {
            repository.invalidationVersion.drop(1).collect {
                val activeSession = _authState.value.session ?: return@collect
                hydrateAllTabsFromSqlite(activeSession)
            }
        }

        scope.launch {
            combine(
                repository.realtimeConnectionState,
                repository.isOfflineFallback,
            ) { wsState, isOffline ->
                isOffline ||
                    wsState == RealtimeConnectionState.ONLINE ||
                    wsState == RealtimeConnectionState.CONNECTING
            }.collect { onlineIndicator ->
                _messagesState.update { it.copy(realtimeOnline = onlineIndicator) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Auth Actions
    // -------------------------------------------------------------------------

    override fun onSignInBuiltIn(presetId: String) {
        val preset = Deg26BuiltInAccounts.ALL.firstOrNull { it.presetId == presetId }
        val request = SignInRequest(
            mode = AuthMode.BUILT_IN_PRESET,
            identifier = preset?.identifier ?: presetId,
            channel = AuthChannel.BUILT_IN,
            presetId = presetId,
        )
        executeSignIn(request)
    }

    override fun onAuthModeChange(mode: AuthMode) {
        _authState.update { state ->
            state.copy(
                selectedMode = mode,
                errorMessage = null,
            )
        }
    }

    override fun onAuthChannelChange(channel: AuthChannel) {
        _authState.update { state ->
            val updatedIdentifier = when {
                channel == AuthChannel.EMAIL && !state.identifierInput.contains("@") ->
                    "student26@sues.edu.cn"
                channel == AuthChannel.PHONE && state.identifierInput.contains("@") ->
                    "13800262026"
                else -> state.identifierInput
            }
            state.copy(
                channel = channel,
                identifierInput = updatedIdentifier,
                otpPreviewHint = null,
                errorMessage = null,
            )
        }
    }

    override fun onAuthIdentifierChange(value: String) {
        _authState.update {
            it.copy(
                identifierInput = value,
                errorMessage = null,
            )
        }
    }

    override fun onAuthSecretChange(value: String) {
        _authState.update {
            it.copy(
                codeOrSecretInput = value,
                errorMessage = null,
            )
        }
    }

    override fun onRequestOtp() {
        val snapshot = _authState.value
        scope.launch {
            _authState.update { it.copy(errorMessage = null, otpPreviewHint = null) }
            when (
                val outcome = repository.requestOtp(
                    RequestOtpRequest(
                        identifier = snapshot.identifierInput,
                        channel = snapshot.channel,
                    ),
                )
            ) {
                is Deg26AuthOutcome.Success -> {
                    val code = outcome.value.previewCode
                    val hint = if (!code.isNullOrBlank()) {
                        "验证码已发送（演示验证码：$code）"
                    } else {
                        "验证码已发送，${outcome.value.expiresInSeconds} 秒内有效"
                    }
                    _authState.update { current ->
                        current.copy(
                            selectedMode = AuthMode.OTP_CODE,
                            otpPreviewHint = hint,
                            codeOrSecretInput = current.codeOrSecretInput.ifBlank { code.orEmpty() },
                            isOfflineFallback = outcome.isOfflineFallback,
                            errorMessage = null,
                        )
                    }
                }
                is Deg26AuthOutcome.Failure -> {
                    _authState.update { it.copy(errorMessage = outcome.message) }
                }
            }
        }
    }

    override fun onSubmitCredentials() {
        val snapshot = _authState.value
        val effectiveMode = if (snapshot.selectedMode == AuthMode.BUILT_IN_PRESET) {
            AuthMode.OTP_CODE
        } else {
            snapshot.selectedMode
        }
        executeSignIn(
            SignInRequest(
                mode = effectiveMode,
                identifier = snapshot.identifierInput,
                channel = snapshot.channel,
                secretOrCode = snapshot.codeOrSecretInput,
            ),
        )
    }

    private fun executeSignIn(request: SignInRequest) {
        scope.launch {
            _authState.update { it.copy(isSubmitting = true, errorMessage = null) }
            when (val outcome = repository.signIn(request, realtimeScope = scope)) {
                is Deg26AuthOutcome.Success -> {
                    val session = outcome.value
                    navBackStack.switchRoot(Deg26NavRoute.Tab(Deg26TopTab.PLAZA))
                    _currentTab.value = Deg26TopTab.PLAZA
                    _authState.update {
                        it.copy(
                            session = session,
                            isSubmitting = false,
                            isOfflineFallback = outcome.isOfflineFallback,
                            errorMessage = null,
                            otpPreviewHint = null,
                        )
                    }
                    hydrateAllTabsFromSqlite(session)
                }
                is Deg26AuthOutcome.Failure -> {
                    _authState.update {
                        it.copy(
                            isSubmitting = false,
                            errorMessage = outcome.message,
                        )
                    }
                }
            }
        }
    }

    override fun onSignOut() {
        scope.launch {
            repository.signOut()
            activeResumedDraftId = null
            navBackStack.switchRoot(Deg26NavRoute.Tab(Deg26TopTab.PLAZA))
            _currentTab.value = Deg26TopTab.PLAZA
            _authState.value = AuthUiState()
            _plazaState.value = PlazaUiState()
            _messagesState.value = MessagesUiState()
            _remindersState.value = RemindersUiState()
            _profileState.value = ProfileUiState()
            refreshServerHealth()
        }
    }

    fun refreshServerHealth() {
        scope.launch {
            val online = repository.checkServerHealth()
            _authState.update { it.copy(serverOnline = online) }
        }
    }

    fun canHandleBack(): Boolean =
        _plazaState.value.composer.visible ||
            _plazaState.value.actionSheetPost != null ||
            _plazaState.value.activeDetailPost != null ||
            _messagesState.value.createGroupSheetOpen ||
            _messagesState.value.activeConversationId != null ||
            navBackStack.canPop

    // -------------------------------------------------------------------------
    // Navigation & Appearance Actions
    // -------------------------------------------------------------------------

    override fun onSelectTopTab(tab: Deg26TopTab) {
        navBackStack.switchRoot(Deg26NavRoute.Tab(tab))
        _currentTab.value = tab
    }

    override fun onNavigateBack() {
        when {
            _plazaState.value.composer.visible -> onCloseComposer(saveAsDraft = false)
            _plazaState.value.actionSheetPost != null -> onClosePostActionMenu()
            _plazaState.value.activeDetailPost != null -> onClosePostDetail()
            _messagesState.value.createGroupSheetOpen -> onToggleCreateGroupSheet(false)
            _messagesState.value.activeConversationId != null -> onCloseConversation()
            navBackStack.pop() -> syncTabWithBackStackCurrent()
        }
    }

    override fun onChangeSeed(seed: KnotColorSeed) {
        val next = _appearance.value.copy(seed = seed)
        _appearance.value = next
        scope.launch { repository.saveAppearance(next) }
    }

    override fun onToggleDarkMode(enabled: Boolean) {
        val next = _appearance.value.copy(darkMode = enabled)
        _appearance.value = next
        scope.launch { repository.saveAppearance(next) }
    }

    override fun onToggleDynamicColor(enabled: Boolean) {
        val next = _appearance.value.copy(dynamicColor = enabled)
        _appearance.value = next
        scope.launch { repository.saveAppearance(next) }
    }

    override fun onDismissToast() {
        _plazaState.update { it.copy(toastMessage = null) }
    }

    // -------------------------------------------------------------------------
    // Plaza Feed & Interaction Actions
    // -------------------------------------------------------------------------

    override fun onSelectFeedMode(mode: FeedMode) {
        _plazaState.update { it.copy(feedMode = mode) }
        refreshFilteredPlazaPosts(pullRemote = true)
    }

    override fun onSelectTopic(topic: CampusTopic?) {
        _plazaState.update { it.copy(selectedTopic = topic) }
        refreshFilteredPlazaPosts(pullRemote = false)
    }

    override fun onToggleSearch() {
        val nextActive = !_plazaState.value.searchActive
        _plazaState.update {
            it.copy(
                searchActive = nextActive,
                searchQuery = if (nextActive) it.searchQuery else "",
            )
        }
        if (!nextActive) {
            refreshFilteredPlazaPosts(pullRemote = false)
        }
    }

    override fun onSearchQueryChange(query: String) {
        _plazaState.update { it.copy(searchActive = true, searchQuery = query) }
        refreshFilteredPlazaPosts(pullRemote = false)
    }

    override fun onRefreshPlaza() {
        val session = _authState.value.session ?: return
        scope.launch {
            _plazaState.update { it.copy(isRefreshing = true) }
            val current = _plazaState.value
            val refreshed = repository.refreshPostsFromServerIfOnline(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            _plazaState.update {
                it.copy(
                    isRefreshing = false,
                    posts = refreshed,
                )
            }
        }
    }

    override fun onLoadMorePosts() {
        onRefreshPlaza()
    }

    override fun onToggleLike(postId: String) {
        val session = _authState.value.session ?: return
        scope.launch {
            val updated = repository.toggleLike(postId) ?: return@launch
            val current = _plazaState.value
            val filtered = repository.queryPosts(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            _plazaState.update { state ->
                state.copy(
                    posts = filtered,
                    activeDetailPost = if (state.activeDetailPost?.id == postId) updated else state.activeDetailPost,
                )
            }
        }
    }

    override fun onOpenPostDetail(postId: String) {
        val session = _authState.value.session ?: return
        navBackStack.push(Deg26NavRoute.PostDetail(postId))
        scope.launch {
            val post = repository.getPostById(postId, viewerId = session.userId)
                ?: _plazaState.value.posts.firstOrNull { it.id == postId }
                ?: return@launch
            val comments = repository.getComments(postId)
            _plazaState.update {
                it.copy(
                    activeDetailPost = post,
                    activeDetailComments = comments,
                    commentInput = "",
                )
            }
        }
    }

    override fun onClosePostDetail() {
        if (navBackStack.current is Deg26NavRoute.PostDetail) {
            navBackStack.pop()
        }
        _plazaState.update {
            it.copy(
                activeDetailPost = null,
                activeDetailComments = emptyList(),
                commentInput = "",
            )
        }
    }

    override fun onCommentInputChange(text: String) {
        _plazaState.update { it.copy(commentInput = text) }
    }

    override fun onSubmitComment(postId: String) {
        val session = _authState.value.session ?: return
        val commentText = _plazaState.value.commentInput.trim()
        if (commentText.isEmpty()) return
        scope.launch {
            val profile = _profileState.value.profile
            repository.addComment(
                session = session,
                profile = profile,
                postId = postId,
                content = commentText,
                anonymous = profile.anonymousByDefault,
            ) ?: return@launch
            val updatedComments = repository.getComments(postId)
            val updatedPost = repository.getPostById(postId, viewerId = session.userId)
            val current = _plazaState.value
            val updatedFeed = repository.queryPosts(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            _plazaState.update {
                it.copy(
                    posts = updatedFeed,
                    activeDetailPost = updatedPost ?: it.activeDetailPost,
                    activeDetailComments = updatedComments,
                    commentInput = "",
                )
            }
        }
    }

    override fun onOpenPostActionMenu(post: CampusPost) {
        _plazaState.update { it.copy(actionSheetPost = post) }
    }

    override fun onClosePostActionMenu() {
        _plazaState.update { it.copy(actionSheetPost = null) }
    }

    override fun onToggleFollowAuthor(authorId: String, postId: String) {
        val session = _authState.value.session ?: return
        scope.launch {
            val nowFollowing = repository.toggleFollowAuthor(
                viewerId = session.userId,
                targetAuthorId = authorId,
            )
            val current = _plazaState.value
            val updatedFeed = repository.queryPosts(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            val refreshedDetail = current.activeDetailPost?.id?.let { id ->
                repository.getPostById(id, viewerId = session.userId)
            }
            _plazaState.update {
                it.copy(
                    posts = updatedFeed,
                    activeDetailPost = refreshedDetail,
                    actionSheetPost = null,
                    toastMessage = if (nowFollowing) "已关注该作者" else "已取消关注",
                )
            }
        }
    }

    override fun onReportPost(postId: String, reason: SafetyReason) {
        scope.launch {
            repository.reportPost(postId = postId, reason = reason)
            _plazaState.update {
                it.copy(
                    actionSheetPost = null,
                    toastMessage = "已收到举报，正在后台静默安全复核",
                )
            }
        }
    }

    override fun onBlockAuthor(authorId: String) {
        val session = _authState.value.session ?: return
        scope.launch {
            repository.blockAuthor(viewerId = session.userId, targetAuthorId = authorId)
            val current = _plazaState.value
            val updatedFeed = repository.queryPosts(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            val blocked = repository.listBlockedUserIds(session.userId)
            _profileState.update { it.copy(blockedUserIds = blocked) }
            _plazaState.update { state ->
                val closeDetail = state.activeDetailPost?.authorId == authorId
                state.copy(
                    posts = updatedFeed,
                    activeDetailPost = if (closeDetail) null else state.activeDetailPost,
                    activeDetailComments = if (closeDetail) emptyList() else state.activeDetailComments,
                    actionSheetPost = null,
                    toastMessage = "已屏蔽该作者的动态",
                )
            }
        }
    }

    override fun onContactSeller(post: CampusPost) {
        val session = _authState.value.session ?: return
        scope.launch {
            val conversation = repository.openOrCreateSellerConversation(
                session = session,
                post = post,
            )
            val messages = repository.openConversationAndMarkRead(conversation.id)
            val conversations = repository.listConversations()

            _plazaState.update {
                it.copy(
                    activeDetailPost = null,
                    activeDetailComments = emptyList(),
                )
            }
            navBackStack.navigateDeepLink(
                rootTab = Deg26NavRoute.Tab(Deg26TopTab.MESSAGES),
                detailKey = Deg26NavRoute.ChatThread(conversation.id),
            )
            _currentTab.value = Deg26TopTab.MESSAGES
            _messagesState.update {
                it.copy(
                    subTab = MessagesSubTab.CONVERSATIONS,
                    conversations = conversations,
                    activeConversationId = conversation.id,
                    activeMessages = messages,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Composer & SQLite Drafts Actions
    // -------------------------------------------------------------------------

    override fun onOpenComposer() {
        activeResumedDraftId = null
        val defaultAnon = _profileState.value.profile.anonymousByDefault
        val initialTopic = _plazaState.value.selectedTopic ?: CampusTopic.LOST_AND_FOUND
        _plazaState.update {
            it.copy(
                composer = PostComposerState(
                    visible = true,
                    topic = initialTopic,
                    anonymous = defaultAnon,
                ),
            )
        }
    }

    override fun onCloseComposer(saveAsDraft: Boolean) {
        val composer = _plazaState.value.composer
        val resumedId = activeResumedDraftId
        activeResumedDraftId = null
        val defaultAnon = _profileState.value.profile.anonymousByDefault

        if (saveAsDraft && (composer.content.isNotBlank() || composer.usedTitle.isNotBlank())) {
            val now = Clock.System.now().toEpochMilliseconds()
            val draftId = resumedId ?: "draft-$now-${Random.nextInt(1000, 9999)}"
            val draft = LocalPostDraftItem(
                draftId = draftId,
                topic = composer.topic,
                content = composer.content,
                anonymous = composer.anonymous,
                usedTitle = composer.usedTitle,
                usedPriceYuan = composer.usedPriceYuan,
                updatedAtEpochMillis = now,
            )
            scope.launch {
                repository.savePostDraft(draft)
                val drafts = repository.listPostDrafts()
                _profileState.update { it.copy(drafts = drafts) }
                _plazaState.update {
                    it.copy(
                        composer = PostComposerState(visible = false, anonymous = defaultAnon),
                        toastMessage = "已存入本地草稿箱",
                    )
                }
            }
        } else {
            _plazaState.update {
                it.copy(composer = PostComposerState(visible = false, anonymous = defaultAnon))
            }
        }
    }

    override fun onComposerTopicChange(topic: CampusTopic) {
        _plazaState.update {
            it.copy(composer = it.composer.copy(topic = topic))
        }
    }

    override fun onComposerContentChange(text: String) {
        _plazaState.update {
            it.copy(composer = it.composer.copy(content = text))
        }
    }

    override fun onComposerAnonymousChange(anonymous: Boolean) {
        _plazaState.update {
            it.copy(composer = it.composer.copy(anonymous = anonymous))
        }
    }

    override fun onComposerUsedTitleChange(title: String) {
        _plazaState.update {
            it.copy(composer = it.composer.copy(usedTitle = title))
        }
    }

    override fun onComposerUsedPriceChange(price: String) {
        _plazaState.update {
            it.copy(composer = it.composer.copy(usedPriceYuan = price.filter { ch -> ch.isDigit() }))
        }
    }

    override fun onFillLostHeadphoneDemo() {
        val currentComposer = _plazaState.value.composer
        val effectiveAnon = if (currentComposer.visible) {
            currentComposer.anonymous
        } else {
            _profileState.value.profile.anonymousByDefault
        }
        _plazaState.update {
            it.copy(
                composer = currentComposer.copy(
                    visible = true,
                    topic = CampusTopic.LOST_AND_FOUND,
                    anonymous = effectiveAnon,
                    content = "刚在图文信息中心四楼靠窗自习桌捡到一副黑色索尼头戴降噪耳机，收纳盒上有一张橘色小猫贴纸，已暂存四楼服务台，失主请私信核对！",
                ),
            )
        }
    }

    override fun onPickPostImage() {
        attachUploadedMediaToPost(
            bytes = SAMPLE_JPEG_HEADER_BYTES,
            mimeType = "image/jpeg",
            caption = "相册图片",
        )
    }

    override fun onCapturePostPhoto() {
        attachUploadedMediaToPost(
            bytes = SAMPLE_JPEG_HEADER_BYTES,
            mimeType = "image/jpeg",
            caption = "现场拍摄",
        )
    }

    override fun onPublishPost() {
        val session = _authState.value.session ?: return
        val composer = _plazaState.value.composer
        if (composer.content.isBlank() || composer.isPublishing) return

        val resumedDraftToClear = activeResumedDraftId
        activeResumedDraftId = null

        scope.launch {
            _plazaState.update {
                it.copy(composer = it.composer.copy(isPublishing = true))
            }

            val usedSpec = if (composer.topic == CampusTopic.USED_ITEM) {
                UsedItemSpec(
                    title = composer.usedTitle.trim().ifBlank { "校园闲置好物" },
                    priceYuan = composer.usedPriceYuan.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    condition = composer.usedCondition,
                    pickupZone = composer.usedPickupZone,
                    status = UsedItemStatus.ON_SALE,
                )
            } else {
                null
            }

            val profile = _profileState.value.profile
            val created = repository.publishPost(
                session = session,
                profile = profile,
                topic = composer.topic,
                content = composer.content,
                anonymous = composer.anonymous,
                usedItem = usedSpec,
                media = composer.attachments,
            )

            if (resumedDraftToClear != null) {
                repository.deletePostDraft(resumedDraftToClear)
            }

            val currentFilterTopic = _plazaState.value.selectedTopic
            val nextTopicFilter = if (currentFilterTopic != null && currentFilterTopic != created.topic) {
                null
            } else {
                currentFilterTopic
            }
            val nextFeedMode = if (_plazaState.value.feedMode == FeedMode.FOLLOWING && created.anonymous) {
                FeedMode.RECOMMENDED
            } else {
                _plazaState.value.feedMode
            }

            val posts = repository.queryPosts(
                viewerId = session.userId,
                feedMode = nextFeedMode,
                selectedTopic = nextTopicFilter,
                searchQuery = _plazaState.value.searchQuery,
            )
            val myPosts = repository.queryMyPosts(session.userId, profile.nickname)
            val reminders = repository.listReminders()
            val drafts = repository.listPostDrafts()

            _remindersState.update {
                it.copy(
                    reminders = reminders,
                    unreadCount = reminders.count { rem -> !rem.read },
                )
            }
            _profileState.update {
                it.copy(
                    myPosts = myPosts,
                    drafts = drafts,
                )
            }
            _plazaState.update {
                it.copy(
                    feedMode = nextFeedMode,
                    selectedTopic = nextTopicFilter,
                    posts = posts,
                    composer = PostComposerState(
                        visible = false,
                        anonymous = profile.anonymousByDefault,
                    ),
                    toastMessage = "动态已发布",
                )
            }
        }
    }

    override fun onResumeDraft(draft: LocalPostDraftItem) {
        activeResumedDraftId = draft.draftId
        navBackStack.switchRoot(Deg26NavRoute.Tab(Deg26TopTab.PLAZA))
        _currentTab.value = Deg26TopTab.PLAZA
        _plazaState.update {
            it.copy(
                composer = PostComposerState(
                    visible = true,
                    topic = draft.topic,
                    content = draft.content,
                    anonymous = draft.anonymous,
                    usedTitle = draft.usedTitle,
                    usedPriceYuan = draft.usedPriceYuan,
                ),
            )
        }
    }

    override fun onDeleteDraft(draftId: String) {
        if (activeResumedDraftId == draftId) {
            activeResumedDraftId = null
        }
        scope.launch {
            repository.deletePostDraft(draftId)
            val drafts = repository.listPostDrafts()
            _profileState.update { it.copy(drafts = drafts) }
        }
    }

    // -------------------------------------------------------------------------
    // Messages, Requests, Voice/Image Media & 20-Member Groups Actions
    // -------------------------------------------------------------------------

    override fun onSelectMessagesSubTab(tab: MessagesSubTab) {
        _messagesState.update { it.copy(subTab = tab) }
    }

    override fun onOpenConversation(conversationId: String) {
        navBackStack.push(Deg26NavRoute.ChatThread(conversationId))
        scope.launch {
            val messages = repository.openConversationAndMarkRead(conversationId)
            val conversations = repository.listConversations()
            _messagesState.update {
                it.copy(
                    conversations = conversations,
                    activeConversationId = conversationId,
                    activeMessages = messages,
                )
            }
        }
    }

    override fun onCloseConversation() {
        if (navBackStack.current is Deg26NavRoute.ChatThread) {
            navBackStack.pop()
        }
        _messagesState.update {
            it.copy(
                activeConversationId = null,
                activeMessages = emptyList(),
                playingAudioKey = null,
                isRecordingVoice = false,
            )
        }
    }

    override fun onAcceptMessageRequest(requestId: String) {
        val session = _authState.value.session ?: return
        scope.launch {
            val conversation = repository.acceptMessageRequest(session, requestId) ?: return@launch
            val requests = repository.listMessageRequests()
            val conversations = repository.listConversations()
            val messages = repository.openConversationAndMarkRead(conversation.id)
            navBackStack.push(Deg26NavRoute.ChatThread(conversation.id))
            _messagesState.update {
                it.copy(
                    subTab = MessagesSubTab.CONVERSATIONS,
                    conversations = conversations,
                    incomingRequests = requests,
                    activeConversationId = conversation.id,
                    activeMessages = messages,
                )
            }
        }
    }

    override fun onDeclineMessageRequest(requestId: String) {
        scope.launch {
            repository.declineMessageRequest(requestId)
            val requests = repository.listMessageRequests()
            _messagesState.update {
                it.copy(incomingRequests = requests)
            }
        }
    }

    override fun onChatInputChange(text: String) {
        _messagesState.update { it.copy(messageInput = text) }
    }

    override fun onSendChatText() {
        val session = _authState.value.session ?: return
        val activeConvId = _messagesState.value.activeConversationId ?: return
        val text = _messagesState.value.messageInput.trim()
        if (text.isEmpty()) return

        val clientMessageId = "cm-${Clock.System.now().toEpochMilliseconds()}-${Random.nextInt(10_000, 99_999)}"
        scope.launch {
            _messagesState.update { it.copy(messageInput = "") }
            repository.sendChatMessage(
                session = session,
                profile = _profileState.value.profile,
                conversationId = activeConvId,
                content = text,
                media = emptyList(),
                clientMessageId = clientMessageId,
            )
            val messages = repository.listMessagesFromDb(activeConvId)
            val conversations = repository.listConversations()
            _messagesState.update {
                it.copy(
                    conversations = conversations,
                    activeMessages = messages,
                )
            }
        }
    }

    override fun onPickChatImage() {
        sendMediaChatMessage(
            kind = MediaKind.IMAGE,
            bytes = SAMPLE_JPEG_HEADER_BYTES,
            mimeType = "image/jpeg",
            durationMillis = null,
        )
    }

    override fun onToggleVoiceRecord() {
        val currentlyRecording = _messagesState.value.isRecordingVoice
        if (!currentlyRecording) {
            _messagesState.update { it.copy(isRecordingVoice = true) }
        } else {
            _messagesState.update { it.copy(isRecordingVoice = false) }
            sendMediaChatMessage(
                kind = MediaKind.AUDIO,
                bytes = SAMPLE_VOICE_AAC_BYTES,
                mimeType = "audio/aac",
                durationMillis = 3_000L,
            )
        }
    }

    internal fun setVoiceRecordingIndicator(recording: Boolean) {
        _messagesState.update { it.copy(isRecordingVoice = recording) }
    }

    override fun onTogglePlayAudio(objectKey: String) {
        _messagesState.update { state ->
            val next = if (state.playingAudioKey == objectKey) null else objectKey
            state.copy(playingAudioKey = next)
        }
    }

    override fun onToggleCreateGroupSheet(open: Boolean) {
        _messagesState.update {
            it.copy(
                createGroupSheetOpen = open,
                newGroupNameInput = if (open) it.newGroupNameInput else "",
            )
        }
    }

    override fun onNewGroupNameChange(name: String) {
        _messagesState.update { it.copy(newGroupNameInput = name) }
    }

    override fun onCreateGroup() {
        val session = _authState.value.session ?: return
        val groupName = _messagesState.value.newGroupNameInput.trim()
        if (groupName.isEmpty()) return

        scope.launch {
            val createdGroup = repository.createGroup(
                session = session,
                profile = _profileState.value.profile,
                name = groupName,
            )
            val conversations = repository.listConversations()
            val messages = repository.listMessagesFromDb(createdGroup.id)
            navBackStack.push(Deg26NavRoute.ChatThread(createdGroup.id))
            _messagesState.update {
                it.copy(
                    createGroupSheetOpen = false,
                    newGroupNameInput = "",
                    subTab = MessagesSubTab.GROUPS,
                    conversations = conversations,
                    activeConversationId = createdGroup.id,
                    activeMessages = messages,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Platform Media Upload Hooks (PhotoPicker / Camera / VoiceRecorder)
    // -------------------------------------------------------------------------

    fun attachUploadedMediaToPost(
        bytes: ByteArray,
        mimeType: String,
        caption: String = "图片",
    ): Job = scope.launch {
        val ownerId = _authState.value.session?.userId ?: "local-user"
        val descriptor = runCatching {
            repository.uploadMedia(
                ownerUserId = ownerId,
                kind = MediaKind.IMAGE,
                mimeType = mimeType,
                bytes = bytes,
                durationMillis = null,
                caption = caption,
            )
        }.getOrNull() ?: return@launch

        _plazaState.update { state ->
            state.copy(
                composer = state.composer.copy(
                    visible = true,
                    attachments = state.composer.attachments + descriptor,
                ),
            )
        }
    }

    fun sendMediaChatMessage(
        kind: MediaKind,
        bytes: ByteArray,
        mimeType: String,
        durationMillis: Long? = null,
    ): Job = scope.launch {
        val session = _authState.value.session ?: return@launch
        val activeConvId = _messagesState.value.activeConversationId
            ?: _messagesState.value.conversations.firstOrNull()?.id
            ?: return@launch

        _messagesState.update { it.copy(isRecordingVoice = false) }
        val caption = if (kind == MediaKind.AUDIO) "语音消息" else "聊天图片"
        val descriptor = runCatching {
            repository.uploadMedia(
                ownerUserId = session.userId,
                kind = kind,
                mimeType = mimeType,
                bytes = bytes,
                durationMillis = durationMillis,
                caption = caption,
            )
        }.getOrNull() ?: return@launch

        val clientMessageId = "cm-media-${Clock.System.now().toEpochMilliseconds()}-${Random.nextInt(10_000, 99_999)}"
        repository.sendChatMessage(
            session = session,
            profile = _profileState.value.profile,
            conversationId = activeConvId,
            content = "",
            media = listOf(descriptor),
            clientMessageId = clientMessageId,
        )
        val messages = repository.listMessagesFromDb(activeConvId)
        val conversations = repository.listConversations()
        _messagesState.update {
            it.copy(
                conversations = conversations,
                activeConversationId = activeConvId,
                activeMessages = messages,
            )
        }
    }

    // -------------------------------------------------------------------------
    // Reminders & Jetpack Navigation 3 Deep-Linking
    // -------------------------------------------------------------------------

    override fun onSelectReminderKind(kind: ReminderKind?) {
        _remindersState.update { it.copy(selectedKind = kind) }
    }

    override fun onOpenReminder(reminder: CampusReminder) {
        val session = _authState.value.session ?: return
        scope.launch {
            repository.markReminderRead(reminder.id)
            val updatedReminders = repository.listReminders()
            _remindersState.update {
                it.copy(
                    reminders = updatedReminders,
                    unreadCount = updatedReminders.count { rem -> !rem.read },
                )
            }

            when (val target = reminder.target) {
                is ReminderTarget.PostDetail -> {
                    val targetPost = repository.getPostById(target.postId, viewerId = session.userId)
                    val comments = repository.getComments(target.postId)
                    navBackStack.navigateDeepLink(
                        rootTab = Deg26NavRoute.Tab(Deg26TopTab.PLAZA),
                        detailKey = Deg26NavRoute.PostDetail(target.postId),
                    )
                    _currentTab.value = Deg26TopTab.PLAZA
                    if (targetPost != null) {
                        _plazaState.update {
                            it.copy(
                                activeDetailPost = targetPost,
                                activeDetailComments = comments,
                                commentInput = "",
                            )
                        }
                    }
                }

                is ReminderTarget.Conversation -> {
                    val messages = repository.openConversationAndMarkRead(target.conversationId)
                    val conversations = repository.listConversations()
                    navBackStack.navigateDeepLink(
                        rootTab = Deg26NavRoute.Tab(Deg26TopTab.MESSAGES),
                        detailKey = Deg26NavRoute.ChatThread(target.conversationId),
                    )
                    _currentTab.value = Deg26TopTab.MESSAGES
                    _messagesState.update {
                        it.copy(
                            subTab = MessagesSubTab.CONVERSATIONS,
                            conversations = conversations,
                            activeConversationId = target.conversationId,
                            activeMessages = messages,
                        )
                    }
                }

                ReminderTarget.None -> Unit
            }
        }
    }

    override fun onMarkAllRemindersRead() {
        scope.launch {
            repository.markAllRemindersRead()
            val reminders = repository.listReminders()
            _remindersState.update {
                it.copy(
                    reminders = reminders,
                    unreadCount = 0,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Profile & Preferences Actions
    // -------------------------------------------------------------------------

    override fun onSelectProfileSubTab(tab: ProfileSubTab) {
        _profileState.update { it.copy(subTab = tab) }
    }

    override fun onToggleDefaultAnonymous(enabled: Boolean) {
        val session = _authState.value.session ?: return
        val currentProfile = _profileState.value.profile
        scope.launch {
            val updated = repository.updateProfile(
                session = session,
                nickname = currentProfile.nickname,
                interests = currentProfile.interests,
                anonymousByDefault = enabled,
            )
            _profileState.update { it.copy(profile = updated) }
            _plazaState.update { state ->
                state.copy(composer = state.composer.copy(anonymous = enabled))
            }
        }
    }

    override fun onStartEditProfile() {
        val profile = _profileState.value.profile
        _profileState.update {
            it.copy(
                editingProfile = true,
                editNicknameInput = profile.nickname,
                editInterestsInput = profile.interests.joinToString(" "),
            )
        }
    }

    override fun onEditNicknameChange(value: String) {
        _profileState.update { it.copy(editNicknameInput = value) }
    }

    override fun onEditInterestsChange(value: String) {
        _profileState.update { it.copy(editInterestsInput = value) }
    }

    override fun onSaveProfile() {
        val session = _authState.value.session ?: return
        val stateSnapshot = _profileState.value
        val parsedInterests = stateSnapshot.editInterestsInput
            .split(',', '，', ' ', '、', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        scope.launch {
            val updated = repository.updateProfile(
                session = session,
                nickname = stateSnapshot.editNicknameInput,
                interests = parsedInterests,
                anonymousByDefault = stateSnapshot.profile.anonymousByDefault,
            )
            val myPosts = repository.queryMyPosts(session.userId, updated.nickname)
            _profileState.update {
                it.copy(
                    profile = updated,
                    myPosts = myPosts,
                    editingProfile = false,
                )
            }
        }
    }

    override fun onUnblockUser(userId: String) {
        val session = _authState.value.session ?: return
        scope.launch {
            repository.unblockUser(viewerId = session.userId, targetUserId = userId)
            val blocked = repository.listBlockedUserIds(session.userId)
            val current = _plazaState.value
            val posts = repository.queryPosts(
                viewerId = session.userId,
                feedMode = current.feedMode,
                selectedTopic = current.selectedTopic,
                searchQuery = current.searchQuery,
            )
            _profileState.update { it.copy(blockedUserIds = blocked) }
            _plazaState.update { it.copy(posts = posts) }
        }
    }

    // -------------------------------------------------------------------------
    // Internal SQLite Hydration Helpers
    // -------------------------------------------------------------------------

    private fun refreshFilteredPlazaPosts(pullRemote: Boolean) {
        val session = _authState.value.session ?: return
        scope.launch {
            val current = _plazaState.value
            val posts = if (pullRemote) {
                repository.refreshPostsFromServerIfOnline(
                    viewerId = session.userId,
                    feedMode = current.feedMode,
                    selectedTopic = current.selectedTopic,
                    searchQuery = current.searchQuery,
                )
            } else {
                repository.queryPosts(
                    viewerId = session.userId,
                    feedMode = current.feedMode,
                    selectedTopic = current.selectedTopic,
                    searchQuery = current.searchQuery,
                )
            }
            _plazaState.update { it.copy(posts = posts) }
        }
    }

    private suspend fun hydrateAllTabsFromSqlite(session: AuthSession) {
        val profile = repository.loadOrCreateProfile(session)
        val plazaSnapshot = _plazaState.value
        val posts = repository.queryPosts(
            viewerId = session.userId,
            feedMode = plazaSnapshot.feedMode,
            selectedTopic = plazaSnapshot.selectedTopic,
            searchQuery = plazaSnapshot.searchQuery,
        )
        val refreshedDetail = plazaSnapshot.activeDetailPost?.id?.let { detailId ->
            repository.getPostById(detailId, viewerId = session.userId)
        }
        val refreshedComments = if (refreshedDetail != null) {
            repository.getComments(refreshedDetail.id)
        } else {
            emptyList()
        }

        val conversations = repository.listConversations()
        val requests = repository.listMessageRequests()
        val activeConvId = _messagesState.value.activeConversationId
        val activeMessages = if (activeConvId != null) {
            repository.listMessagesFromDb(activeConvId)
        } else {
            emptyList()
        }

        val reminders = repository.listReminders()
        val drafts = repository.listPostDrafts()
        val myPosts = repository.queryMyPosts(session.userId, profile.nickname)
        val blocked = repository.listBlockedUserIds(session.userId)

        _plazaState.update { state ->
            val syncedComposer = if (!state.composer.visible) {
                state.composer.copy(anonymous = profile.anonymousByDefault)
            } else {
                state.composer
            }
            state.copy(
                isLoading = false,
                posts = posts,
                activeDetailPost = refreshedDetail,
                activeDetailComments = refreshedComments,
                composer = syncedComposer,
            )
        }

        _messagesState.update { state ->
            state.copy(
                isLoading = false,
                conversations = conversations,
                incomingRequests = requests,
                activeMessages = activeMessages,
            )
        }

        _remindersState.update { state ->
            state.copy(
                isLoading = false,
                reminders = reminders,
                unreadCount = reminders.count { !it.read },
            )
        }

        _profileState.update { state ->
            state.copy(
                profile = profile,
                myPosts = myPosts,
                drafts = drafts,
                blockedUserIds = blocked,
            )
        }
    }

    private fun syncTabWithBackStackCurrent() {
        when (val top = navBackStack.current) {
            is Deg26NavRoute.Tab -> _currentTab.value = top.tab
            is Deg26NavRoute.PostDetail -> _currentTab.value = Deg26TopTab.PLAZA
            is Deg26NavRoute.ChatThread -> _currentTab.value = Deg26TopTab.MESSAGES
        }
    }

    override fun onCleared() {
        super.onCleared()
        if (ownsScope) {
            scope.cancel()
        }
        repository.close()
    }

    companion object {
        private val SAMPLE_JPEG_HEADER_BYTES = byteArrayOf(
            0xFF.toByte(),
            0xD8.toByte(),
            0xFF.toByte(),
            0xE0.toByte(),
            0x00,
            0x10,
            0x4A,
            0x46,
            0x49,
            0x46,
        )
        private val SAMPLE_VOICE_AAC_BYTES = "DEG26_VOICE_NOTE_AAC_V1".encodeToByteArray()

        private fun createSafeMainOrDefaultScope(): CoroutineScope {
            val dispatcher: CoroutineDispatcher = runCatching {
                val mainImmediate = Dispatchers.Main.immediate
                mainImmediate.isDispatchNeeded(EmptyCoroutineContext)
                mainImmediate
            }.getOrElse {
                Dispatchers.Default
            }
            return CoroutineScope(SupervisorJob() + dispatcher)
        }
    }
}

@Composable
fun Deg26RootScreen(
    viewModel: Deg26RootViewModel,
    onPickPostImageRequest: (() -> Unit)? = null,
    onCapturePhotoRequest: (() -> Unit)? = null,
    onPickChatImageRequest: (() -> Unit)? = null,
    onVoiceRecordToggleRequest: (() -> Unit)? = null,
) {
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val currentTab by viewModel.currentTab.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val plazaState by viewModel.plazaState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val remindersState by viewModel.remindersState.collectAsStateWithLifecycle()
    val profileState by viewModel.profileState.collectAsStateWithLifecycle()

    val currentRecordingState = messagesState.isRecordingVoice
    val delegatedActions = remember(
        viewModel,
        onPickPostImageRequest,
        onCapturePhotoRequest,
        onPickChatImageRequest,
        onVoiceRecordToggleRequest,
        currentRecordingState,
    ) {
        object : Deg26UiActions by viewModel {
            override fun onPickPostImage() {
                if (onPickPostImageRequest != null) {
                    onPickPostImageRequest()
                } else {
                    viewModel.onPickPostImage()
                }
            }

            override fun onCapturePostPhoto() {
                if (onCapturePhotoRequest != null) {
                    onCapturePhotoRequest()
                } else {
                    viewModel.onCapturePostPhoto()
                }
            }

            override fun onPickChatImage() {
                if (onPickChatImageRequest != null) {
                    onPickChatImageRequest()
                } else {
                    viewModel.onPickChatImage()
                }
            }

            override fun onToggleVoiceRecord() {
                if (onVoiceRecordToggleRequest != null) {
                    viewModel.setVoiceRecordingIndicator(!currentRecordingState)
                    onVoiceRecordToggleRequest()
                } else {
                    viewModel.onToggleVoiceRecord()
                }
            }
        }
    }

    Deg26AppShell(
        appearance = appearance,
        currentTab = currentTab,
        authState = authState,
        plazaState = plazaState,
        messagesState = messagesState,
        remindersState = remindersState,
        profileState = profileState,
        actions = delegatedActions,
    )
}
