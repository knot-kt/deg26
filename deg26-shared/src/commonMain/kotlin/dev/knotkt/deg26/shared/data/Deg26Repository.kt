package dev.knotkt.deg26.shared.data

import dev.knotkt.auth.ClientSessionVault
import dev.knotkt.auth.InMemoryClientSessionVault
import dev.knotkt.auth.KnotAuthResult
import dev.knotkt.auth.KnotAuthService
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.contracts.MediaKind
import dev.knotkt.contracts.RealtimeFrame
import dev.knotkt.contracts.RequestOtpRequest
import dev.knotkt.contracts.RequestOtpResponse
import dev.knotkt.contracts.SignInRequest
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusComment
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusProfile
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.DeliveryState
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.GroupMemberInfo
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.contracts.UsedItemStatus
import dev.knotkt.deg26.shared.model.AppearanceSettings
import dev.knotkt.deg26.shared.model.LocalPostDraftItem
import dev.knotkt.design.m3.KnotColorSeed
import dev.knotkt.media.InMemoryMediaStorage
import dev.knotkt.realtime.KnotRealtimeClient
import dev.knotkt.realtime.RealtimeConnectionState
import dev.knotkt.syncdb.KnotLocalSqlite
import dev.knotkt.syncdb.LocalDraftRecord
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

sealed class Deg26AuthOutcome<out T> {
    data class Success<T>(
        val value: T,
        val isOfflineFallback: Boolean,
    ) : Deg26AuthOutcome<T>()

    data class Failure(
        val code: String,
        val message: String,
    ) : Deg26AuthOutcome<Nothing>()
}

/**
 * Google official Offline-First Repository for `26° (deg26)`.
 *
 * Uses [KnotLocalSqlite] as the single source of truth across posts, comments, conversations,
 * consent-first DM requests, chat messages, reminders, pseudonymous profile, appearance preferences,
 * and local post drafts, while coordinating [ClientSessionVault], [Deg26ApiClient], and
 * [KnotRealtimeClient] with seamless offline campus world fallback.
 */
class Deg26Repository(
    val localDb: KnotLocalSqlite = KnotLocalSqlite(":memory:"),
    val sessionVault: ClientSessionVault = InMemoryClientSessionVault(),
    val apiClient: Deg26ApiClient = Deg26ApiClient(),
    private val forceOfflineMode: Boolean = false,
    private val json: Json = Deg26ClientJson,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : AutoCloseable {

    @Serializable
    private data class StoredAppearance(
        val seedName: String = KnotColorSeed.SLATE.name,
        val darkMode: Boolean = false,
        val dynamicColor: Boolean = true,
    )

    @Serializable
    private data class StoredSocialGraph(
        val followingIds: Set<String> = emptySet(),
        val blockedIds: Set<String> = emptySet(),
    )

    @Serializable
    private data class StoredDraftMetadata(
        val anonymous: Boolean = false,
        val usedTitle: String = "",
        val usedPriceYuan: String = "",
    )

    private val offlineAuthService = KnotAuthService(
        builtInAccounts = Deg26BuiltInAccounts.ALL,
        clock = clock,
    )
    private val offlineMediaStorage = InMemoryMediaStorage()

    val realtimeClient: KnotRealtimeClient = KnotRealtimeClient(
        httpClient = apiClient.httpClient,
        wsUrlProvider = apiClient::realtimeWsUrl,
        tokenProvider = { sessionVault.sessionFlow.value?.accessToken },
        json = json,
    )

    private val _isOfflineFallback = MutableStateFlow(forceOfflineMode)
    val isOfflineFallback: StateFlow<Boolean> = _isOfflineFallback.asStateFlow()

    val invalidationVersion: StateFlow<Long>
        get() = localDb.invalidationVersion

    val realtimeConnectionState: StateFlow<RealtimeConnectionState>
        get() = realtimeClient.connectionState

    @Volatile
    private var realtimeCollectorJob: Job? = null

    init {
        apiClient.bindTokenProvider { sessionVault.sessionFlow.value?.accessToken }
    }

    // -------------------------------------------------------------------------
    // Auth & Session Lifecycle
    // -------------------------------------------------------------------------

    suspend fun restoreSession(realtimeScope: CoroutineScope? = null): AuthSession? {
        val stored = sessionVault.load() ?: return null
        if (!forceOfflineMode) {
            val onlineSynced = runCatchingNetwork {
                syncAllFromServer(stored)
            }
            if (onlineSynced != null) {
                _isOfflineFallback.value = false
                ensureSampleDraftExists()
                if (realtimeScope != null) {
                    connectRealtimeIn(realtimeScope)
                }
                return stored
            }
        }
        _isOfflineFallback.value = true
        seedOfflineCampusWorldIfNeeded(stored)
        return stored
    }

    suspend fun requestOtp(request: RequestOtpRequest): Deg26AuthOutcome<RequestOtpResponse> {
        if (!forceOfflineMode) {
            try {
                val remote = apiClient.requestOtp(request)
                return Deg26AuthOutcome.Success(remote, isOfflineFallback = false)
            } catch (apiError: Deg26ApiException) {
                return Deg26AuthOutcome.Failure(apiError.errorCode, apiError.message)
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            } catch (_: Throwable) {
                // Network unreachable -> fall through to local deterministic OTP engine
            }
        }

        return when (val local = offlineAuthService.requestOtp(request)) {
            is KnotAuthResult.Success -> Deg26AuthOutcome.Success(local.value, isOfflineFallback = true)
            is KnotAuthResult.Failure -> Deg26AuthOutcome.Failure(local.code, local.message)
        }
    }

    suspend fun signIn(
        request: SignInRequest,
        realtimeScope: CoroutineScope? = null,
    ): Deg26AuthOutcome<AuthSession> {
        if (!forceOfflineMode) {
            try {
                val liveSession = apiClient.signIn(request)
                sessionVault.store(liveSession)
                _isOfflineFallback.value = false
                runCatchingNetwork { syncAllFromServer(liveSession) }
                ensureSampleDraftExists()
                if (realtimeScope != null) {
                    connectRealtimeIn(realtimeScope)
                }
                return Deg26AuthOutcome.Success(liveSession, isOfflineFallback = false)
            } catch (apiError: Deg26ApiException) {
                return Deg26AuthOutcome.Failure(apiError.errorCode, apiError.message)
            } catch (cancelled: CancellationException) {
                if (!currentCoroutineContext().isActive) throw cancelled
            } catch (_: Throwable) {
                // Server unreachable -> seamlessly activate offline campus seed world
            }
        }

        return when (val offlineResult = offlineAuthService.signIn(request)) {
            is KnotAuthResult.Failure -> Deg26AuthOutcome.Failure(offlineResult.code, offlineResult.message)
            is KnotAuthResult.Success -> {
                val offlineSession = offlineResult.value
                sessionVault.store(offlineSession)
                _isOfflineFallback.value = true
                seedOfflineCampusWorldIfNeeded(offlineSession)
                Deg26AuthOutcome.Success(offlineSession, isOfflineFallback = true)
            }
        }
    }

    suspend fun signOut() {
        realtimeCollectorJob?.cancel()
        realtimeCollectorJob = null
        realtimeClient.disconnect()
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.signOut() }
        }
        sessionVault.clear()
    }

    fun connectRealtimeIn(scope: CoroutineScope) {
        if (_isOfflineFallback.value || forceOfflineMode) return
        realtimeClient.connectIn(
            scope = scope,
            onConnectedFlush = { sender ->
                val now = clock()
                sender.send(RealtimeFrame.PingFrame(epochMillis = now))
            },
        )
        realtimeCollectorJob?.cancel()
        realtimeCollectorJob = scope.launch {
            realtimeClient.incomingEvents.collect { frame ->
                handleIncomingRealtimeEvent(frame)
            }
        }
    }

    private suspend fun handleIncomingRealtimeEvent(frame: RealtimeFrame.EventFrame) {
        val now = clock()
        when {
            frame.topic == "reminders" -> {
                val reminder = runCatching {
                    json.decodeFromString<CampusReminder>(frame.payloadJson)
                }.getOrNull()
                if (reminder != null) {
                    upsertReminderInDb(reminder, now)
                }
                // Also pull updated enriched posts quietly
                runCatchingNetwork {
                    val page = apiClient.fetchPosts(mode = FeedMode.LATEST, limit = 30)
                    for (post in page.items) {
                        upsertPostInDb(post, now)
                    }
                }
            }

            frame.topic.startsWith("chat:") -> {
                val message = runCatching {
                    json.decodeFromString<CampusChatMessage>(frame.payloadJson)
                }.getOrNull()
                if (message != null) {
                    upsertMessageInDb(message, now)
                    val viewerId = sessionVault.sessionFlow.value?.userId
                    val existingConv = getConversationById(message.conversationId)
                    if (existingConv != null) {
                        val unreadIncrement = if (message.senderId != viewerId) 1 else 0
                        upsertConversationInDb(
                            existingConv.copy(
                                lastPreview = previewForMessage(message.content, message.media),
                                lastMessageEpochMillis = message.createdAtEpochMillis,
                                unreadCount = existingConv.unreadCount + unreadIncrement,
                            ),
                            now,
                        )
                    } else {
                        runCatchingNetwork {
                            val conversations = apiClient.fetchConversations()
                            cacheConversations(conversations, now)
                        }
                    }
                }
            }
        }
    }

    private suspend fun syncAllFromServer(session: AuthSession) {
        val now = clock()
        val profile = apiClient.fetchProfile()
        upsertProfileInDb(profile, now)

        val blocked = runCatchingNetwork { apiClient.fetchBlockedUserIds() } ?: emptyList()
        val currentSocial = loadSocialGraph(session.userId)

        val postsPage = apiClient.fetchPosts(mode = FeedMode.RECOMMENDED, limit = 50)
        val inferredFollowing = postsPage.items
            .filter { it.followingAuthor && !it.anonymous }
            .map { it.authorId }
            .toSet()
        saveSocialGraph(
            userId = session.userId,
            graph = StoredSocialGraph(
                followingIds = currentSocial.followingIds + inferredFollowing,
                blockedIds = blocked.toSet(),
            ),
            now = now,
        )
        localDb.putAllEntities(
            namespace = NS_POSTS,
            items = postsPage.items.map { post ->
                Triple(post.id, post.createdAtEpochMillis, json.encodeToString(post))
            },
            replaceNamespace = true,
            now = now,
        )

        val conversations = apiClient.fetchConversations()
        cacheConversations(conversations, now)

        val requests = apiClient.fetchMessageRequests()
        localDb.putAllEntities(
            namespace = NS_MSG_REQUESTS,
            items = requests.map { req ->
                Triple(req.id, req.createdAtEpochMillis, json.encodeToString(req))
            },
            replaceNamespace = true,
            now = now,
        )

        val reminders = apiClient.fetchReminders()
        localDb.putAllEntities(
            namespace = NS_REMINDERS,
            items = reminders.map { rem ->
                Triple(rem.id, reminderSortKey(rem), json.encodeToString(rem))
            },
            replaceNamespace = true,
            now = now,
        )
    }

    // -------------------------------------------------------------------------
    // Appearance Settings & Social Graph (Stored in SQLite)
    // -------------------------------------------------------------------------

    suspend fun loadAppearance(): AppearanceSettings {
        val raw = localDb.getEntityJson(NS_SETTINGS, KEY_APPEARANCE) ?: return AppearanceSettings()
        val stored = runCatching { json.decodeFromString<StoredAppearance>(raw) }.getOrNull()
            ?: return AppearanceSettings()
        val seed = runCatching { KnotColorSeed.valueOf(stored.seedName) }
            .getOrDefault(KnotColorSeed.SLATE)
        return AppearanceSettings(
            seed = seed,
            darkMode = stored.darkMode,
            dynamicColor = stored.dynamicColor,
        )
    }

    suspend fun saveAppearance(settings: AppearanceSettings) {
        val now = clock()
        val payload = json.encodeToString(
            StoredAppearance(
                seedName = settings.seed.name,
                darkMode = settings.darkMode,
                dynamicColor = settings.dynamicColor,
            ),
        )
        localDb.upsertEntity(
            namespace = NS_SETTINGS,
            entityId = KEY_APPEARANCE,
            sortKey = now,
            payloadJson = payload,
            now = now,
        )
    }

    private suspend fun loadSocialGraph(userId: String): StoredSocialGraph {
        val raw = localDb.getEntityJson(NS_SETTINGS, "social:$userId") ?: return StoredSocialGraph()
        return runCatching { json.decodeFromString<StoredSocialGraph>(raw) }
            .getOrDefault(StoredSocialGraph())
    }

    private suspend fun saveSocialGraph(
        userId: String,
        graph: StoredSocialGraph,
        now: Long = clock(),
    ) {
        localDb.upsertEntity(
            namespace = NS_SETTINGS,
            entityId = "social:$userId",
            sortKey = now,
            payloadJson = json.encodeToString(graph),
            now = now,
        )
    }

    suspend fun listBlockedUserIds(userId: String): List<String> =
        loadSocialGraph(userId).blockedIds.toList()

    // -------------------------------------------------------------------------
    // Profile
    // -------------------------------------------------------------------------

    suspend fun loadOrCreateProfile(session: AuthSession): CampusProfile {
        val cached = localDb.getEntityJson(NS_PROFILE, session.userId)?.let { raw ->
            runCatching { json.decodeFromString<CampusProfile>(raw) }.getOrNull()
        }
        if (cached != null) return cached

        val defaultInterests = when (session.userId) {
            SEED_CAPTAIN_ID -> listOf("Kotlin", "考研408", "羽毛球", "摄影")
            SEED_PEER_ID -> listOf("二食堂探店", "考研408", "外设")
            else -> listOf("松江校园", "自习搭子", "兴趣交流")
        }
        val created = CampusProfile(
            userId = session.userId,
            nickname = session.displayName,
            avatarLabel = session.avatarLabel.ifBlank { session.displayName.take(1).ifBlank { "同" } },
            interests = defaultInterests,
            anonymousByDefault = false,
        )
        upsertProfileInDb(created, clock())
        return created
    }

    suspend fun checkServerHealth(): Boolean =
        if (forceOfflineMode) false else apiClient.checkHealth()

    suspend fun updateProfile(
        session: AuthSession,
        nickname: String,
        interests: List<String>,
        anonymousByDefault: Boolean,
    ): CampusProfile {
        val now = clock()
        val trimmedName = nickname.trim().ifBlank { session.displayName }
        val cleanInterests = interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val request = UpdateCampusProfileRequest(
            nickname = trimmedName,
            interests = cleanInterests,
            anonymousByDefault = anonymousByDefault,
        )

        val existingProfile = localDb.getEntityJson(NS_PROFILE, session.userId)?.let { raw ->
            runCatching { json.decodeFromString<CampusProfile>(raw) }.getOrNull()
        }
        val preservedAvatar = if (existingProfile != null && existingProfile.nickname == trimmedName && existingProfile.avatarLabel.isNotBlank()) {
            existingProfile.avatarLabel
        } else {
            session.avatarLabel.takeIf { session.displayName == trimmedName && it.isNotBlank() }
                ?: trimmedName.take(1).ifBlank { session.avatarLabel }
        }
        val localUpdated = CampusProfile(
            userId = session.userId,
            nickname = trimmedName,
            avatarLabel = preservedAvatar,
            interests = cleanInterests,
            anonymousByDefault = anonymousByDefault,
        )
        upsertProfileInDb(localUpdated, now)

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork { apiClient.updateProfile(request) }
            if (remote != null) {
                upsertProfileInDb(remote, now)
                return remote
            }
        }
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-profile"),
            kind = "UPDATE_PROFILE",
            payloadJson = json.encodeToString(request),
            now = now,
        )
        return localUpdated
    }

    // -------------------------------------------------------------------------
    // Plaza Posts, Filtering, Likes, Comments, Follow/Block/Report
    // -------------------------------------------------------------------------

    suspend fun queryPosts(
        viewerId: String,
        feedMode: FeedMode = FeedMode.RECOMMENDED,
        selectedTopic: CampusTopic? = null,
        searchQuery: String = "",
    ): List<CampusPost> {
        val social = loadSocialGraph(viewerId)
        val allPosts = readAllPostsFromDb()
            .filter { post -> post.authorId !in social.blockedIds }
            .map { post ->
                if (post.anonymous) {
                    post.copy(followingAuthor = false)
                } else {
                    post.copy(followingAuthor = post.authorId in social.followingIds || post.followingAuthor)
                }
            }

        val byMode = when (feedMode) {
            FeedMode.FOLLOWING -> allPosts.filter { post ->
                !post.anonymous && (post.followingAuthor || post.authorId in social.followingIds || post.authorId == viewerId)
            }
            FeedMode.LATEST -> allPosts.sortedByDescending { it.createdAtEpochMillis }
            FeedMode.RECOMMENDED -> allPosts.sortedByDescending { it.createdAtEpochMillis }
        }

        val byTopic = if (selectedTopic == null) {
            byMode
        } else {
            byMode.filter { it.topic == selectedTopic }
        }

        val trimmedQuery = searchQuery.trim()
        return if (trimmedQuery.isEmpty()) {
            byTopic
        } else {
            byTopic.filter { post -> post.matchesQuery(trimmedQuery) }
        }
    }

    suspend fun queryMyPosts(viewerId: String, viewerNickname: String): List<CampusPost> =
        readAllPostsFromDb()
            .filter { post ->
                post.authorId == viewerId || (!post.anonymous && post.authorAlias == viewerNickname)
            }
            .sortedByDescending { it.createdAtEpochMillis }

    suspend fun getPostById(postId: String, viewerId: String? = null): CampusPost? {
        val local = localDb.getEntityJson(NS_POSTS, postId)?.let { raw ->
            runCatching { json.decodeFromString<CampusPost>(raw) }.getOrNull()
        }
        if (local != null) {
            if (viewerId == null) return local
            val social = loadSocialGraph(viewerId)
            return if (local.anonymous) local else local.copy(followingAuthor = local.authorId in social.followingIds)
        }
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork { apiClient.fetchPost(postId) }
            if (remote != null) {
                upsertPostInDb(remote, clock())
                return remote
            }
        }
        return null
    }

    suspend fun refreshPostsFromServerIfOnline(
        viewerId: String,
        feedMode: FeedMode,
        selectedTopic: CampusTopic?,
        searchQuery: String,
    ): List<CampusPost> {
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val page = runCatchingNetwork {
                apiClient.fetchPosts(
                    mode = feedMode,
                    topic = selectedTopic,
                    searchQuery = searchQuery.takeIf { it.isNotBlank() },
                    limit = 50,
                )
            }
            if (page != null) {
                val now = clock()
                if (feedMode == FeedMode.RECOMMENDED && selectedTopic == null && searchQuery.isBlank()) {
                    localDb.putAllEntities(
                        namespace = NS_POSTS,
                        items = page.items.map { Triple(it.id, it.createdAtEpochMillis, json.encodeToString(it)) },
                        replaceNamespace = true,
                        now = now,
                    )
                } else {
                    for (post in page.items) {
                        upsertPostInDb(post, now)
                    }
                }
            }
        }
        return queryPosts(
            viewerId = viewerId,
            feedMode = feedMode,
            selectedTopic = selectedTopic,
            searchQuery = searchQuery,
        )
    }

    suspend fun publishPost(
        session: AuthSession,
        profile: CampusProfile,
        topic: CampusTopic,
        content: String,
        anonymous: Boolean,
        usedItem: UsedItemSpec?,
        media: List<MediaDescriptor>,
    ): CampusPost {
        val now = clock()
        val mutationId = newClientId("mut-post")
        val request = CreateCampusPostRequest(
            clientMutationId = mutationId,
            topic = topic,
            content = content.trim(),
            anonymous = anonymous,
            usedItem = usedItem,
            media = media,
        )

        val existingPostsBeforePublish = readAllPostsFromDb()

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remoteCreated = runCatchingNetwork { apiClient.createPost(request) }
            if (remoteCreated != null) {
                upsertPostInDb(remoteCreated, now)
                // Pull newly triggered reminders from server substrate (avoid duplicating SIGNAL_DISCOVERY locally when online)
                runCatchingNetwork {
                    val remoteReminders = apiClient.fetchReminders()
                    for (rem in remoteReminders) {
                        upsertReminderInDb(rem, now)
                    }
                }
                return remoteCreated
            }
        }

        val (inferredTags, campusZone) = inferLocalPostMetadata(topic, request.content)
        val localPost = CampusPost(
            id = newClientId("p-local"),
            authorId = if (anonymous) "anonymous" else session.userId,
            authorAlias = if (anonymous) "松江匿名同学" else profile.nickname,
            authorAvatarLabel = if (anonymous) "匿" else profile.avatarLabel,
            anonymous = anonymous,
            followingAuthor = false,
            topic = topic,
            content = request.content,
            usedItem = usedItem,
            media = media,
            inferredTags = inferredTags,
            campusZone = campusZone,
            likeCount = 0,
            commentCount = 0,
            likedByViewer = false,
            createdAtEpochMillis = now,
        )
        upsertPostInDb(localPost, now)
        localDb.enqueueOutbox(
            clientMutationId = mutationId,
            kind = "CREATE_POST",
            payloadJson = json.encodeToString(request),
            now = now,
        )

        if (topic == CampusTopic.LOST_AND_FOUND) {
            maybeInsertLocalLostFoundReminder(
                publishedPost = localPost,
                candidates = existingPostsBeforePublish,
                now = now,
            )
        }
        return localPost
    }

    suspend fun toggleLike(postId: String): CampusPost? {
        val now = clock()
        val existing = getPostById(postId) ?: return null
        val nextLiked = !existing.likedByViewer
        val nextCount = (existing.likeCount + if (nextLiked) 1 else -1).coerceAtLeast(0)
        val optimistic = existing.copy(
            likedByViewer = nextLiked,
            likeCount = nextCount,
        )
        upsertPostInDb(optimistic, now)

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork { apiClient.toggleLike(postId) }
            if (remote != null) {
                upsertPostInDb(remote, now)
                return remote
            }
        }

        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-like"),
            kind = "TOGGLE_LIKE",
            payloadJson = """{"postId":"$postId"}""",
            now = now,
        )
        return optimistic
    }

    suspend fun getComments(postId: String): List<CampusComment> {
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork { apiClient.fetchComments(postId) }
            if (remote != null) {
                val now = clock()
                localDb.putAllEntities(
                    namespace = commentsNamespace(postId),
                    items = remote.map { Triple(it.id, it.createdAtEpochMillis, json.encodeToString(it)) },
                    replaceNamespace = true,
                    now = now,
                )
                return remote.sortedBy { it.createdAtEpochMillis }
            }
        }
        return localDb.listEntitiesJson(commentsNamespace(postId), limit = 200)
            .mapNotNull { raw -> runCatching { json.decodeFromString<CampusComment>(raw) }.getOrNull() }
            .sortedBy { it.createdAtEpochMillis }
    }

    suspend fun addComment(
        session: AuthSession,
        profile: CampusProfile,
        postId: String,
        content: String,
        anonymous: Boolean = profile.anonymousByDefault,
    ): CampusComment? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        val now = clock()
        val request = CreateCampusCommentRequest(
            content = trimmed,
            anonymous = anonymous,
        )

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remoteComment = runCatchingNetwork { apiClient.addComment(postId, request) }
            if (remoteComment != null) {
                localDb.upsertEntity(
                    namespace = commentsNamespace(postId),
                    entityId = remoteComment.id,
                    sortKey = remoteComment.createdAtEpochMillis,
                    payloadJson = json.encodeToString(remoteComment),
                    now = now,
                )
                getPostById(postId)?.let { post ->
                    upsertPostInDb(post.copy(commentCount = post.commentCount + 1), now)
                }
                return remoteComment
            }
        }

        val localComment = CampusComment(
            id = newClientId("c-local"),
            postId = postId,
            authorId = if (anonymous) "anonymous" else session.userId,
            authorAlias = if (anonymous) "松江匿名同学" else profile.nickname,
            anonymous = anonymous,
            content = trimmed,
            createdAtEpochMillis = now,
        )
        localDb.upsertEntity(
            namespace = commentsNamespace(postId),
            entityId = localComment.id,
            sortKey = localComment.createdAtEpochMillis,
            payloadJson = json.encodeToString(localComment),
            now = now,
        )
        getPostById(postId)?.let { post ->
            upsertPostInDb(post.copy(commentCount = post.commentCount + 1), now)
        }
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-comment"),
            kind = "ADD_COMMENT",
            payloadJson = json.encodeToString(request),
            now = now,
        )
        return localComment
    }

    suspend fun toggleFollowAuthor(
        viewerId: String,
        targetAuthorId: String,
    ): Boolean {
        if (targetAuthorId.isBlank() || targetAuthorId == "anonymous" || targetAuthorId == viewerId) {
            return false
        }
        val now = clock()
        val currentGraph = loadSocialGraph(viewerId)
        val optimisticFollowing = targetAuthorId !in currentGraph.followingIds

        val resolvedFollowing = if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.toggleFollow(targetAuthorId) } ?: optimisticFollowing
        } else {
            localDb.enqueueOutbox(
                clientMutationId = newClientId("mut-follow"),
                kind = "TOGGLE_FOLLOW",
                payloadJson = """{"targetUserId":"$targetAuthorId"}""",
                now = now,
            )
            optimisticFollowing
        }

        val updatedFollowingIds = if (resolvedFollowing) {
            currentGraph.followingIds + targetAuthorId
        } else {
            currentGraph.followingIds - targetAuthorId
        }
        saveSocialGraph(
            userId = viewerId,
            graph = currentGraph.copy(followingIds = updatedFollowingIds),
            now = now,
        )

        // Update cached posts from this author
        for (post in readAllPostsFromDb()) {
            if (!post.anonymous && post.authorId == targetAuthorId) {
                upsertPostInDb(post.copy(followingAuthor = resolvedFollowing), now)
            }
        }
        return resolvedFollowing
    }

    suspend fun blockAuthor(
        viewerId: String,
        targetAuthorId: String,
    ) {
        if (targetAuthorId.isBlank() || targetAuthorId == viewerId) return
        val now = clock()
        val current = loadSocialGraph(viewerId)
        saveSocialGraph(
            userId = viewerId,
            graph = current.copy(
                followingIds = current.followingIds - targetAuthorId,
                blockedIds = current.blockedIds + targetAuthorId,
            ),
            now = now,
        )
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val ok = runCatchingNetwork {
                apiClient.blockUser(targetAuthorId)
                true
            }
            if (ok == null) {
                localDb.enqueueOutbox(
                    clientMutationId = newClientId("mut-block"),
                    kind = "BLOCK_USER",
                    payloadJson = """{"targetUserId":"$targetAuthorId"}""",
                    now = now,
                )
            }
        }
    }

    suspend fun unblockUser(
        viewerId: String,
        targetUserId: String,
    ) {
        val now = clock()
        val current = loadSocialGraph(viewerId)
        saveSocialGraph(
            userId = viewerId,
            graph = current.copy(blockedIds = current.blockedIds - targetUserId),
            now = now,
        )
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.unblockUser(targetUserId) }
        }
    }

    suspend fun reportPost(
        postId: String,
        reason: SafetyReason,
    ) {
        val now = clock()
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val receipt = runCatchingNetwork { apiClient.reportPost(postId = postId, reason = reason) }
            if (receipt != null) return
        }
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-report"),
            kind = "REPORT_POST",
            payloadJson = """{"postId":"$postId","reason":"${reason.name}"}""",
            now = now,
        )
    }

    // -------------------------------------------------------------------------
    // SQLite Drafts (`knot_local_drafts`)
    // -------------------------------------------------------------------------

    suspend fun savePostDraft(draft: LocalPostDraftItem) {
        val metadata = StoredDraftMetadata(
            anonymous = draft.anonymous,
            usedTitle = draft.usedTitle,
            usedPriceYuan = draft.usedPriceYuan,
        )
        localDb.saveDraft(
            LocalDraftRecord(
                draftId = draft.draftId,
                category = draft.topic.name,
                content = draft.content,
                metadataJson = json.encodeToString(metadata),
                updatedAt = draft.updatedAtEpochMillis.takeIf { it > 0L } ?: clock(),
            ),
        )
    }

    suspend fun listPostDrafts(): List<LocalPostDraftItem> =
        localDb.listDrafts().map { record ->
            val topic = runCatching { CampusTopic.valueOf(record.category) }
                .getOrDefault(CampusTopic.STUDY)
            val meta = runCatching {
                json.decodeFromString<StoredDraftMetadata>(record.metadataJson)
            }.getOrDefault(StoredDraftMetadata())
            LocalPostDraftItem(
                draftId = record.draftId,
                topic = topic,
                content = record.content,
                anonymous = meta.anonymous,
                usedTitle = meta.usedTitle,
                usedPriceYuan = meta.usedPriceYuan,
                updatedAtEpochMillis = record.updatedAt,
            )
        }

    suspend fun deletePostDraft(draftId: String) {
        localDb.deleteDraft(draftId)
    }

    // -------------------------------------------------------------------------
    // Conversations, Consent-First Requests, Chat Messages & 20-Member Groups
    // -------------------------------------------------------------------------

    suspend fun listConversations(): List<ConversationSummary> =
        localDb.listEntitiesJson(NS_CONVERSATIONS, limit = 200)
            .mapNotNull { raw -> runCatching { json.decodeFromString<ConversationSummary>(raw) }.getOrNull() }
            .sortedByDescending { it.lastMessageEpochMillis }

    suspend fun getConversationById(conversationId: String): ConversationSummary? =
        localDb.getEntityJson(NS_CONVERSATIONS, conversationId)?.let { raw ->
            runCatching { json.decodeFromString<ConversationSummary>(raw) }.getOrNull()
        }

    suspend fun listMessageRequests(): List<DirectMessageRequestItem> =
        localDb.listEntitiesJson(NS_MSG_REQUESTS, limit = 100)
            .mapNotNull { raw -> runCatching { json.decodeFromString<DirectMessageRequestItem>(raw) }.getOrNull() }
            .sortedByDescending { it.createdAtEpochMillis }

    suspend fun openOrCreateSellerConversation(
        session: AuthSession,
        post: CampusPost,
    ): ConversationSummary {
        val now = clock()
        val peerUserId = when {
            post.authorId != session.userId && post.authorId != "anonymous" -> post.authorId
            session.userId != SEED_PEER_ID -> SEED_PEER_ID
            else -> SEED_SELLER_ID
        }
        val peerTitle = when {
            post.authorId == peerUserId && !post.anonymous -> post.authorAlias
            peerUserId == SEED_PEER_ID -> Deg26BuiltInAccounts.PEER.displayName
            else -> "四期清仓学长"
        }
        val peerAvatar = peerTitle.take(1).ifBlank { "卖" }

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork { apiClient.openDirectConversation(peerUserId) }
            if (remote != null) {
                upsertConversationInDb(remote, now)
                return remote
            }
        }

        val existing = listConversations().firstOrNull { conv ->
            conv.kind == ConversationKind.DIRECT && conv.peerUserId == peerUserId
        }
        if (existing != null) {
            return existing
        }

        val created = ConversationSummary(
            id = "dm-${peerUserId.replace("[^A-Za-z0-9_-]".toRegex(), "")}",
            kind = ConversationKind.DIRECT,
            title = peerTitle,
            avatarLabel = peerAvatar,
            peerUserId = peerUserId,
            memberCount = 2,
            maxMembers = 2,
            lastPreview = post.usedItem?.let { "咨询闲置：${it.title} (¥${it.priceYuan})" } ?: "你好，想咨询一下这条动态",
            lastMessageEpochMillis = now,
            unreadCount = 0,
        )
        upsertConversationInDb(created, now)
        return created
    }

    suspend fun acceptMessageRequest(
        session: AuthSession,
        requestId: String,
    ): ConversationSummary? {
        val now = clock()
        val existingRequest = listMessageRequests().firstOrNull { it.id == requestId }
        localDb.deleteEntity(NS_MSG_REQUESTS, requestId)

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remoteConv = runCatchingNetwork { apiClient.acceptMessageRequest(requestId) }
            if (remoteConv != null) {
                upsertConversationInDb(remoteConv, now)
                return remoteConv
            }
        }

        if (existingRequest == null) return null

        val existingConv = listConversations().firstOrNull { conv ->
            conv.kind == ConversationKind.DIRECT && conv.peerUserId == existingRequest.senderId
        }
        val conversation = existingConv?.copy(
            lastPreview = existingRequest.greeting,
            lastMessageEpochMillis = now,
        ) ?: ConversationSummary(
            id = "dm-accepted-${existingRequest.senderId}",
            kind = ConversationKind.DIRECT,
            title = existingRequest.senderNickname,
            avatarLabel = existingRequest.senderAvatarLabel,
            peerUserId = existingRequest.senderId,
            memberCount = 2,
            maxMembers = 2,
            lastPreview = existingRequest.greeting,
            lastMessageEpochMillis = now,
            unreadCount = 0,
        )
        upsertConversationInDb(conversation, now)

        val greetingMessage = CampusChatMessage(
            id = "msg-req-${existingRequest.id}",
            conversationId = conversation.id,
            clientMessageId = "cm-req-${existingRequest.id}",
            senderId = existingRequest.senderId,
            senderNickname = existingRequest.senderNickname,
            content = existingRequest.greeting,
            createdAtEpochMillis = existingRequest.createdAtEpochMillis,
            deliveryState = DeliveryState.DELIVERED,
        )
        upsertMessageInDb(greetingMessage, now)
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-req-accept"),
            kind = "ACCEPT_MESSAGE_REQUEST",
            payloadJson = """{"requestId":"$requestId"}""",
            now = now,
        )
        return conversation
    }

    suspend fun declineMessageRequest(requestId: String) {
        val now = clock()
        localDb.deleteEntity(NS_MSG_REQUESTS, requestId)
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val ok = runCatchingNetwork {
                apiClient.declineMessageRequest(requestId)
                true
            }
            if (ok != null) return
        }
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-req-decline"),
            kind = "DECLINE_MESSAGE_REQUEST",
            payloadJson = """{"requestId":"$requestId"}""",
            now = now,
        )
    }

    suspend fun openConversationAndMarkRead(conversationId: String): List<CampusChatMessage> {
        val now = clock()
        getConversationById(conversationId)?.let { conv ->
            if (conv.unreadCount > 0) {
                upsertConversationInDb(conv.copy(unreadCount = 0), now)
            }
        }

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.markConversationRead(conversationId) }
            val remoteMessages = runCatchingNetwork { apiClient.fetchMessages(conversationId, limit = 100) }
            if (remoteMessages != null) {
                localDb.putAllEntities(
                    namespace = messagesNamespace(conversationId),
                    items = remoteMessages.map { msg ->
                        Triple(msg.id, msg.createdAtEpochMillis, json.encodeToString(msg))
                    },
                    replaceNamespace = true,
                    now = now,
                )
                return remoteMessages.sortedBy { it.createdAtEpochMillis }
            }
        }

        return listMessagesFromDb(conversationId)
    }

    suspend fun listMessagesFromDb(conversationId: String): List<CampusChatMessage> =
        localDb.listEntitiesJson(messagesNamespace(conversationId), limit = 200)
            .mapNotNull { raw -> runCatching { json.decodeFromString<CampusChatMessage>(raw) }.getOrNull() }
            .sortedBy { it.createdAtEpochMillis }

    suspend fun sendChatMessage(
        session: AuthSession,
        profile: CampusProfile,
        conversationId: String,
        content: String,
        media: List<MediaDescriptor> = emptyList(),
        clientMessageId: String = newClientId("cm"),
    ): CampusChatMessage {
        val now = clock()
        val trimmed = content.trim()
        val payload = SendChatPayload(
            clientMessageId = clientMessageId,
            content = trimmed,
            media = media,
        )

        // Idempotent check by clientMessageId
        val existingByClientId = listMessagesFromDb(conversationId)
            .firstOrNull { it.clientMessageId == clientMessageId }
        if (existingByClientId != null) {
            return existingByClientId
        }

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remoteMsg = runCatchingNetwork { apiClient.sendMessage(conversationId, payload) }
            if (remoteMsg != null) {
                upsertMessageInDb(remoteMsg, now)
                getConversationById(conversationId)?.let { conv ->
                    upsertConversationInDb(
                        conv.copy(
                            lastPreview = previewForMessage(remoteMsg.content, remoteMsg.media),
                            lastMessageEpochMillis = remoteMsg.createdAtEpochMillis,
                            unreadCount = 0,
                        ),
                        now,
                    )
                }
                return remoteMsg
            }
        }

        val localMsg = CampusChatMessage(
            id = "msg-$clientMessageId",
            conversationId = conversationId,
            clientMessageId = clientMessageId,
            senderId = session.userId,
            senderNickname = profile.nickname,
            content = trimmed,
            media = media,
            createdAtEpochMillis = now,
            deliveryState = DeliveryState.DELIVERED,
        )
        upsertMessageInDb(localMsg, now)
        getConversationById(conversationId)?.let { conv ->
            upsertConversationInDb(
                conv.copy(
                    lastPreview = previewForMessage(trimmed, media),
                    lastMessageEpochMillis = now,
                    unreadCount = 0,
                ),
                now,
            )
        }
        localDb.enqueueOutbox(
            clientMutationId = clientMessageId,
            kind = "SEND_CHAT_MESSAGE",
            payloadJson = json.encodeToString(payload),
            now = now,
        )
        return localMsg
    }

    suspend fun createGroup(
        session: AuthSession,
        profile: CampusProfile,
        name: String,
        initialMemberIds: List<String> = emptyList(),
    ): ConversationSummary {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "小群名称不能为空" }
        val uniqueMembers = (listOf(session.userId) + initialMemberIds).distinct()
        require(uniqueMembers.size <= 20) { "兴趣小群最多支持 20 名成员" }

        val now = clock()
        val payload = CreateGroupPayload(
            name = trimmedName,
            initialMemberIds = initialMemberIds.filter { it != session.userId }.distinct(),
        )

        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remoteGroup = runCatchingNetwork { apiClient.createGroup(payload) }
            if (remoteGroup != null) {
                upsertConversationInDb(remoteGroup, now)
                return remoteGroup
            }
        }

        val localGroup = ConversationSummary(
            id = newClientId("grp"),
            kind = ConversationKind.GROUP,
            title = trimmedName,
            avatarLabel = trimmedName.take(1).ifBlank { "群" },
            peerUserId = null,
            memberCount = uniqueMembers.size,
            maxMembers = 20,
            lastPreview = "小群已创建，最多支持 20 人低压力交流",
            lastMessageEpochMillis = now,
            unreadCount = 0,
            members = listOf(
                GroupMemberInfo(
                    userId = session.userId,
                    nickname = profile.nickname,
                    avatarLabel = profile.avatarLabel,
                    isOwner = true,
                    muted = false,
                ),
            ),
        )
        upsertConversationInDb(localGroup, now)
        localDb.enqueueOutbox(
            clientMutationId = newClientId("mut-group"),
            kind = "CREATE_GROUP",
            payloadJson = json.encodeToString(payload),
            now = now,
        )
        return localGroup
    }

    suspend fun uploadMedia(
        ownerUserId: String,
        kind: MediaKind,
        mimeType: String,
        bytes: ByteArray,
        durationMillis: Long? = null,
        caption: String? = null,
    ): MediaDescriptor {
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            val remote = runCatchingNetwork {
                apiClient.uploadMedia(
                    kind = kind,
                    mimeType = mimeType,
                    bytes = bytes,
                    durationMillis = durationMillis,
                    caption = caption,
                )
            }
            if (remote != null) return remote
        }
        return offlineMediaStorage.put(
            ownerUserId = ownerUserId,
            kind = kind,
            mimeType = mimeType,
            bytes = bytes,
            durationMillis = durationMillis,
            caption = caption,
        )
    }

    // -------------------------------------------------------------------------
    // Reminders
    // -------------------------------------------------------------------------

    suspend fun listReminders(): List<CampusReminder> =
        localDb.listEntitiesJson(NS_REMINDERS, limit = 200)
            .mapNotNull { raw -> runCatching { json.decodeFromString<CampusReminder>(raw) }.getOrNull() }
            .sortedWith(
                compareByDescending<CampusReminder> { it.pinned }
                    .thenByDescending { it.createdAtEpochMillis },
            )

    suspend fun markReminderRead(reminderId: String) {
        val now = clock()
        val existing = localDb.getEntityJson(NS_REMINDERS, reminderId)?.let { raw ->
            runCatching { json.decodeFromString<CampusReminder>(raw) }.getOrNull()
        }
        if (existing != null && !existing.read) {
            upsertReminderInDb(existing.copy(read = true), now)
        }
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.markReminderRead(reminderId) }
        }
    }

    suspend fun markAllRemindersRead() {
        val now = clock()
        val current = listReminders()
        for (reminder in current) {
            if (!reminder.read) {
                upsertReminderInDb(reminder.copy(read = true), now)
            }
        }
        if (!_isOfflineFallback.value && !forceOfflineMode) {
            runCatchingNetwork { apiClient.markAllRemindersRead() }
        }
    }

    // -------------------------------------------------------------------------
    // Offline Seed World & Deterministic Signal Matcher
    // -------------------------------------------------------------------------

    private suspend fun ensureSampleDraftExists() {
        if (localDb.listDrafts().isEmpty()) {
            savePostDraft(
                LocalPostDraftItem(
                    draftId = "draft-seed-1",
                    topic = CampusTopic.STUDY,
                    content = "整理了一份 2026 编译原理期末 LR(1) 与语法制导翻译速查表，晚上回四期宿舍发出来分享～",
                    anonymous = false,
                    updatedAtEpochMillis = clock() - 1_800_000L,
                ),
            )
        }
    }

    private suspend fun seedOfflineCampusWorldIfNeeded(session: AuthSession) {
        val now = clock()
        loadOrCreateProfile(session)
        ensureSampleDraftExists()

        // Idempotency guard: if posts are already populated in SQLite, keep user mutations intact
        if (localDb.listEntitiesJson(NS_POSTS, limit = 1).isNotEmpty()) {
            return
        }

        saveSocialGraph(
            userId = session.userId,
            graph = StoredSocialGraph(
                followingIds = setOf(SEED_COMPILER_ID, SEED_BADMINTON_ID),
                blockedIds = emptySet(),
            ),
            now = now,
        )

        val seedPosts = listOf(
            CampusPost(
                id = SEED_LOST_HEADPHONES_POST_ID,
                authorId = SEED_COMPILER_ID,
                authorAlias = "编译原理受害者",
                authorAvatarLabel = "编",
                anonymous = false,
                followingAuthor = true,
                topic = CampusTopic.LOST_AND_FOUND,
                content = "昨晚十点在图文信息中心四楼靠窗自习区落了一副黑色索尼 WH-1000XM5 头戴耳机，收纳盒右下角贴了一张橘色小猫贴纸，求好心同学捡到联系，必请二食堂奶茶！",
                inferredTags = listOf("索尼耳机", "小猫贴纸", "失物寻回"),
                campusZone = "图文信息中心四楼",
                likeCount = 6,
                commentCount = 1,
                likedByViewer = false,
                createdAtEpochMillis = now - 3_600_000L * 4,
            ),
            CampusPost(
                id = SEED_USED_ITEM_POST_ID,
                authorId = SEED_SELLER_ID,
                authorAlias = "四期清仓学长",
                authorAvatarLabel = "清",
                anonymous = false,
                followingAuthor = false,
                topic = CampusTopic.USED_ITEM,
                content = "毕业清仓打包出罗技 MX Master 3S 静音无线鼠标 + 2026 考研 408 全套真题解析（几乎无划痕），支持松江四期宿舍区当面验货自提。",
                usedItem = UsedItemSpec(
                    title = "罗技 MX Master 3S + 408 教材打包",
                    priceYuan = 165,
                    condition = "九五新",
                    pickupZone = "松江四期宿舍区",
                    status = UsedItemStatus.ON_SALE,
                ),
                inferredTags = listOf("罗技鼠标", "考研408", "毕业清仓"),
                campusZone = "松江四期宿舍区",
                likeCount = 11,
                commentCount = 1,
                likedByViewer = false,
                createdAtEpochMillis = now - 3_600_000L * 3,
            ),
            CampusPost(
                id = SEED_RANT_POST_ID,
                authorId = SEED_PEER_ID,
                authorAlias = "松江匿名同学",
                authorAvatarLabel = "匿",
                anonymous = true,
                followingAuthor = false,
                topic = CampusTopic.RANT,
                content = "图文三楼考研区能不能别用一瓶空矿泉水从早上八点占座到晚上八点啊，真正来背书的同学转了三圈都没位置坐……",
                inferredTags = listOf("自习室占座", "匿名吐槽"),
                campusZone = "图文信息中心三楼",
                likeCount = 19,
                commentCount = 0,
                likedByViewer = false,
                createdAtEpochMillis = now - 3_600_000L * 2,
            ),
            CampusPost(
                id = SEED_BADMINTON_POST_ID,
                authorId = SEED_BADMINTON_ID,
                authorAlias = "羽球场气氛组",
                authorAvatarLabel = "羽",
                anonymous = false,
                followingAuthor = true,
                topic = CampusTopic.EVENT,
                content = "周三晚 19:30 松江体育馆 3 号场地羽球养生局缺 2 人，主打出汗社交不卷杀球，AA 场地费 12 元，自带球拍即可！",
                inferredTags = listOf("羽毛球", "周三晚场", "松江体育馆"),
                campusZone = "松江体育馆",
                likeCount = 8,
                commentCount = 0,
                likedByViewer = false,
                createdAtEpochMillis = now - 3_600_000L,
            ),
        )
        localDb.putAllEntities(
            namespace = NS_POSTS,
            items = seedPosts.map { Triple(it.id, it.createdAtEpochMillis, json.encodeToString(it)) },
            replaceNamespace = true,
            now = now,
        )

        val seedComment101 = CampusComment(
            id = "c-seed-101",
            postId = SEED_LOST_HEADPHONES_POST_ID,
            authorId = SEED_PEER_ID,
            authorAlias = "二食堂干饭王",
            anonymous = false,
            content = "帮顶！刚从四楼下来，大家留意一下靠东侧窗边的插座桌。",
            createdAtEpochMillis = now - 3_500_000L * 3,
        )
        localDb.upsertEntity(
            namespace = commentsNamespace(SEED_LOST_HEADPHONES_POST_ID),
            entityId = seedComment101.id,
            sortKey = seedComment101.createdAtEpochMillis,
            payloadJson = json.encodeToString(seedComment101),
            now = now,
        )

        val seedComment102 = CampusComment(
            id = "c-seed-102",
            postId = SEED_USED_ITEM_POST_ID,
            authorId = SEED_PEER_ID,
            authorAlias = "二食堂干饭王",
            anonymous = false,
            content = "鼠标带原装 Bolt 接收器吗？四期楼下今天傍晚可以自提！",
            createdAtEpochMillis = now - 3_600_000L * 2,
        )
        localDb.upsertEntity(
            namespace = commentsNamespace(SEED_USED_ITEM_POST_ID),
            entityId = seedComment102.id,
            sortKey = seedComment102.createdAtEpochMillis,
            payloadJson = json.encodeToString(seedComment102),
            now = now,
        )

        val seedRequests = listOf(
            DirectMessageRequestItem(
                id = "req-seed-1",
                senderId = SEED_PEER_ID,
                senderNickname = "二食堂干饭王",
                senderAvatarLabel = "饭",
                contextLabel = "来自闲置 · 罗技 MX Master 3S + 408",
                greeting = "学长你好，165 打包我全收！今晚 18:30 在松江四期快递站门口方便交易吗？",
                createdAtEpochMillis = now - 2_400_000L,
            ),
            DirectMessageRequestItem(
                id = "req-seed-2",
                senderId = "u-runner",
                senderNickname = "西操场夜跑团",
                senderAvatarLabel = "跑",
                contextLabel = "来自活动 · 周三晚松江羽球养生局",
                greeting = "看到你主页也喜欢打羽毛球，周三晚 3 号场要不要一起组队双打？",
                createdAtEpochMillis = now - 1_800_000L,
            ),
        )
        localDb.putAllEntities(
            namespace = NS_MSG_REQUESTS,
            items = seedRequests.map { Triple(it.id, it.createdAtEpochMillis, json.encodeToString(it)) },
            replaceNamespace = true,
            now = now,
        )

        val badmintonGroupConv = ConversationSummary(
            id = "conv-seed-badminton",
            kind = ConversationKind.GROUP,
            title = "周三晚松江羽球养生局",
            avatarLabel = "羽",
            peerUserId = null,
            memberCount = 14,
            maxMembers = 20,
            lastPreview = "收到！我带一筒亚狮龙 5 号球过去。",
            lastMessageEpochMillis = now - 900_000L,
            unreadCount = 2,
            members = listOf(
                GroupMemberInfo(SEED_BADMINTON_ID, "羽球场气氛组", "羽", isOwner = true),
                GroupMemberInfo(session.userId, session.displayName, session.avatarLabel, isOwner = false),
                GroupMemberInfo(SEED_PEER_ID, "二食堂干饭王", "饭", isOwner = false),
            ),
        )
        val sellerDirectConv = ConversationSummary(
            id = "conv-seed-seller",
            kind = ConversationKind.DIRECT,
            title = "四期清仓学长",
            avatarLabel = "清",
            peerUserId = SEED_SELLER_ID,
            memberCount = 2,
            maxMembers = 2,
            lastPreview = "罗技鼠标和 408 真题都还在，随时可以四期楼下看实物～",
            lastMessageEpochMillis = now - 600_000L,
            unreadCount = 1,
        )
        cacheConversations(listOf(badmintonGroupConv, sellerDirectConv), now)

        val groupMessages = listOf(
            CampusChatMessage(
                id = "m-seed-g1",
                conversationId = badmintonGroupConv.id,
                clientMessageId = "cm-seed-g1",
                senderId = SEED_BADMINTON_ID,
                senderNickname = "羽球场气氛组",
                content = "3 号场地已经订好啦，大家记得带浅色底运动鞋～",
                createdAtEpochMillis = now - 1_200_000L,
            ),
            CampusChatMessage(
                id = "m-seed-g2",
                conversationId = badmintonGroupConv.id,
                clientMessageId = "cm-seed-g2",
                senderId = SEED_PEER_ID,
                senderNickname = "二食堂干饭王",
                content = "收到！我带一筒亚狮龙 5 号球过去。",
                createdAtEpochMillis = now - 900_000L,
            ),
        )
        for (msg in groupMessages) {
            upsertMessageInDb(msg, now)
        }

        val sellerMessages = listOf(
            CampusChatMessage(
                id = "m-seed-s1",
                conversationId = sellerDirectConv.id,
                clientMessageId = "cm-seed-s1",
                senderId = SEED_SELLER_ID,
                senderNickname = "四期清仓学长",
                content = "罗技鼠标和 408 真题都还在，随时可以四期楼下看实物～",
                createdAtEpochMillis = now - 600_000L,
            ),
        )
        for (msg in sellerMessages) {
            upsertMessageInDb(msg, now)
        }

        val seedReminders = listOf(
            CampusReminder(
                id = "rem-seed-pinned",
                kind = ReminderKind.SYSTEM_ANNOUNCEMENT,
                title = "松江图文信息中心期末延时开放通知",
                body = "即日起至期末周结束，图文信息中心二至四楼自习区每日延长开放至 23:00，请离座超过 45 分钟及时带走个人物品。",
                pinned = true,
                read = false,
                target = ReminderTarget.None,
                createdAtEpochMillis = now - 7_200_000L,
            ),
            CampusReminder(
                id = "rem-seed-interact",
                kind = ReminderKind.INTERACTION,
                title = "二食堂干饭王 评论了闲置动态",
                body = "鼠标带原装 Bolt 接收器吗？四期楼下今天傍晚可以自提！",
                pinned = false,
                read = false,
                target = ReminderTarget.PostDetail(SEED_USED_ITEM_POST_ID),
                createdAtEpochMillis = now - 3_600_000L * 2,
            ),
        )
        localDb.putAllEntities(
            namespace = NS_REMINDERS,
            items = seedReminders.map { Triple(it.id, reminderSortKey(it), json.encodeToString(it)) },
            replaceNamespace = true,
            now = now,
        )
    }

    private suspend fun maybeInsertLocalLostFoundReminder(
        publishedPost: CampusPost,
        candidates: List<CampusPost>,
        now: Long,
    ) {
        val lostFoundCandidates = candidates.filter {
            it.topic == CampusTopic.LOST_AND_FOUND && it.id != publishedPost.id
        }
        if (lostFoundCandidates.isEmpty()) return

        val keywords = listOf(
            "耳机",
            "索尼",
            "sony",
            "图文",
            "小猫",
            "贴纸",
            "校园卡",
            "水卡",
            "钥匙",
            "ipad",
            "雨伞",
            "充电器",
        )
        val contentLower = publishedPost.content.lowercase()
        val matchedTokensInNew = keywords.filter { contentLower.contains(it) }
        if (matchedTokensInNew.isEmpty()) return

        var bestCandidate: CampusPost? = null
        var bestOverlap: List<String> = emptyList()

        for (candidate in lostFoundCandidates) {
            val haystack = buildString {
                append(candidate.content)
                append(' ')
                append(candidate.campusZone.orEmpty())
                append(' ')
                append(candidate.inferredTags.joinToString(" "))
            }.lowercase()
            val overlap = matchedTokensInNew.filter { haystack.contains(it) }
            if (overlap.size > bestOverlap.size) {
                bestOverlap = overlap
                bestCandidate = candidate
            }
        }

        val targetPost = bestCandidate?.takeIf { bestOverlap.isNotEmpty() } ?: return

        // Avoid inserting duplicate SIGNAL_DISCOVERY reminders for the exact same target post
        val alreadyExists = listReminders().any { rem ->
            rem.kind == ReminderKind.SIGNAL_DISCOVERY &&
                rem.target == ReminderTarget.PostDetail(targetPost.id)
        }
        if (alreadyExists) return

        val discoveryReminder = CampusReminder(
            id = newClientId("rem-signal"),
            kind = ReminderKind.SIGNAL_DISCOVERY,
            title = "发现一条高度匹配的失物招领线索",
            body = "检测到与你发布的失物线索高度相似的校园动态（匹配特征：${bestOverlap.joinToString("、")}），点击查看原帖核对。",
            pinned = false,
            read = false,
            target = ReminderTarget.PostDetail(targetPost.id),
            createdAtEpochMillis = now + 1L,
        )
        upsertReminderInDb(discoveryReminder, now + 1L)
    }

    private fun inferLocalPostMetadata(
        topic: CampusTopic,
        content: String,
    ): Pair<List<String>, String?> {
        val zone = when {
            content.contains("图文") -> "图文信息中心"
            content.contains("四期") -> "松江四期宿舍区"
            content.contains("体育馆") || content.contains("羽球") -> "松江体育馆"
            content.contains("二食堂") -> "二食堂"
            else -> null
        }
        val tags = buildList {
            if (content.contains("索尼", ignoreCase = true) || content.contains("耳机")) add("索尼耳机")
            if (content.contains("小猫") || content.contains("贴纸")) add("小猫贴纸")
            if (content.contains("罗技") || content.contains("鼠标")) add("罗技鼠标")
            if (content.contains("408") || content.contains("考研")) add("考研408")
            if (content.contains("羽毛球") || content.contains("羽球")) add("羽毛球")
            add(topic.label)
        }.distinct().take(4)
        return tags to zone
    }

    private suspend fun readAllPostsFromDb(): List<CampusPost> =
        localDb.listEntitiesJson(NS_POSTS, limit = 500)
            .mapNotNull { raw -> runCatching { json.decodeFromString<CampusPost>(raw) }.getOrNull() }

    private suspend fun upsertPostInDb(post: CampusPost, now: Long) {
        localDb.upsertEntity(
            namespace = NS_POSTS,
            entityId = post.id,
            sortKey = post.createdAtEpochMillis,
            payloadJson = json.encodeToString(post),
            now = now,
        )
    }

    private suspend fun upsertProfileInDb(profile: CampusProfile, now: Long) {
        localDb.upsertEntity(
            namespace = NS_PROFILE,
            entityId = profile.userId,
            sortKey = now,
            payloadJson = json.encodeToString(profile),
            now = now,
        )
    }

    private suspend fun cacheConversations(conversations: List<ConversationSummary>, now: Long) {
        localDb.putAllEntities(
            namespace = NS_CONVERSATIONS,
            items = conversations.map { conv ->
                Triple(conv.id, conv.lastMessageEpochMillis, json.encodeToString(conv))
            },
            replaceNamespace = true,
            now = now,
        )
    }

    private suspend fun upsertConversationInDb(conv: ConversationSummary, now: Long) {
        localDb.upsertEntity(
            namespace = NS_CONVERSATIONS,
            entityId = conv.id,
            sortKey = conv.lastMessageEpochMillis,
            payloadJson = json.encodeToString(conv),
            now = now,
        )
    }

    private suspend fun upsertMessageInDb(msg: CampusChatMessage, now: Long) {
        localDb.upsertEntity(
            namespace = messagesNamespace(msg.conversationId),
            entityId = msg.id,
            sortKey = msg.createdAtEpochMillis,
            payloadJson = json.encodeToString(msg),
            now = now,
        )
    }

    private suspend fun upsertReminderInDb(reminder: CampusReminder, now: Long) {
        localDb.upsertEntity(
            namespace = NS_REMINDERS,
            entityId = reminder.id,
            sortKey = reminderSortKey(reminder),
            payloadJson = json.encodeToString(reminder),
            now = now,
        )
    }

    private fun reminderSortKey(reminder: CampusReminder): Long =
        (if (reminder.pinned) 1_000_000_000_000_000L else 0L) + reminder.createdAtEpochMillis

    private fun commentsNamespace(postId: String): String = "comments:$postId"

    private fun messagesNamespace(conversationId: String): String = "messages:$conversationId"

    private fun previewForMessage(content: String, media: List<MediaDescriptor>): String =
        when {
            content.isNotBlank() -> content
            media.any { it.kind == MediaKind.AUDIO } -> "[语音消息]"
            media.any { it.kind == MediaKind.IMAGE } -> "[图片消息]"
            else -> ""
        }

    private fun CampusPost.matchesQuery(query: String): Boolean {
        if (content.contains(query, ignoreCase = true)) return true
        if (!anonymous && authorAlias.contains(query, ignoreCase = true)) return true
        if (topic.label.contains(query, ignoreCase = true)) return true
        if (campusZone?.contains(query, ignoreCase = true) == true) return true
        if (inferredTags.any { it.contains(query, ignoreCase = true) }) return true
        if (usedItem?.title?.contains(query, ignoreCase = true) == true) return true
        if (usedItem?.pickupZone?.contains(query, ignoreCase = true) == true) return true
        return false
    }

    private suspend inline fun <T> runCatchingNetwork(crossinline block: suspend () -> T): T? =
        try {
            block()
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
            null
        } catch (_: Throwable) {
            null
        }

    private fun newClientId(prefix: String): String {
        val ts = clock()
        val rand = Random.nextLong(100_000L, 999_999_999L).toString(16)
        return "$prefix-$ts-$rand"
    }

    override fun close() {
        realtimeCollectorJob?.cancel()
        realtimeCollectorJob = null
        realtimeClient.disconnect()
        apiClient.close()
    }

    companion object {
        const val NS_POSTS: String = "posts"
        const val NS_CONVERSATIONS: String = "conversations"
        const val NS_MSG_REQUESTS: String = "msg_requests"
        const val NS_REMINDERS: String = "reminders"
        const val NS_PROFILE: String = "profile"
        const val NS_SETTINGS: String = "settings"
        const val KEY_APPEARANCE: String = "appearance"

        const val SEED_CAPTAIN_ID: String = "builtin-deg26-captain"
        const val SEED_PEER_ID: String = "builtin-deg26-peer"
        const val SEED_COMPILER_ID: String = "u-compiler"
        const val SEED_BADMINTON_ID: String = "u-badminton"
        const val SEED_SELLER_ID: String = "u-seller-408"

        const val SEED_LOST_HEADPHONES_POST_ID: String = "p-seed-101"
        const val SEED_USED_ITEM_POST_ID: String = "p-seed-102"
        const val SEED_RANT_POST_ID: String = "p-seed-103"
        const val SEED_BADMINTON_POST_ID: String = "p-seed-104"
    }
}
