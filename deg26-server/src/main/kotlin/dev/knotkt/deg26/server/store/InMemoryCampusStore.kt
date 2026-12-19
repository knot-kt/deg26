package dev.knotkt.deg26.server.store

import dev.knotkt.contracts.CursorPage
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusComment
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusProfile
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.DeliveryState
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.GroupMemberInfo
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SafetyReportReceipt
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import java.util.UUID

class InMemoryCampusStore : CampusStore {

    private data class PostRecord(
        val id: String,
        val authorId: String,
        val clientMutationId: String,
        val topic: CampusTopic,
        val content: String,
        val anonymous: Boolean,
        val usedItem: UsedItemSpec?,
        val media: List<MediaDescriptor>,
        var inferredTags: List<String>,
        var campusZone: String?,
        val createdAt: Long,
    )

    private data class CommentRecord(
        val id: String,
        val postId: String,
        val authorId: String,
        val authorAlias: String,
        val anonymous: Boolean,
        val content: String,
        val createdAt: Long,
    )

    private data class MemberRecord(
        val userId: String,
        var nickname: String,
        var avatarLabel: String,
        var isOwner: Boolean,
        var muted: Boolean,
        var lastReadAt: Long,
    )

    private data class ConversationRecord(
        val id: String,
        val kind: ConversationKind,
        val title: String,
        val avatarLabel: String,
        var ownerId: String?,
        val maxMembers: Int,
        val createdAt: Long,
        val members: LinkedHashMap<String, MemberRecord> = LinkedHashMap(),
    )

    private data class MessageRequestRecord(
        val id: String,
        val senderId: String,
        val recipientId: String,
        val senderNickname: String,
        val senderAvatarLabel: String,
        val contextLabel: String,
        val greeting: String,
        val createdAt: Long,
    )

    private data class ReminderRecord(
        val id: String,
        val recipientUserId: String,
        val kind: ReminderKind,
        val title: String,
        val body: String,
        val pinned: Boolean,
        var read: Boolean,
        val target: ReminderTarget,
        val createdAt: Long,
    )

    private data class SafetyReportRecord(
        val id: String,
        val reporterId: String,
        val targetKind: SafetyTargetKind,
        val targetId: String,
        val reason: SafetyReason,
        val note: String,
        var status: String,
        var triageSummary: String,
        val createdAt: Long,
    )

    private val profiles = LinkedHashMap<String, CampusProfile>()
    private val follows = HashMap<String, LinkedHashSet<String>>()
    private val blocks = HashMap<String, LinkedHashSet<String>>()

    private val posts = LinkedHashMap<String, PostRecord>()
    private val postMutationIndex = HashMap<Pair<String, String>, String>()
    private val postLikes = HashMap<String, LinkedHashSet<String>>()
    private val comments = ArrayList<CommentRecord>()

    private val conversations = LinkedHashMap<String, ConversationRecord>()
    private val messageRequests = LinkedHashMap<String, MessageRequestRecord>()
    private val chatMessages = HashMap<String, ArrayList<CampusChatMessage>>()
    private val chatIdempotencyIndex = HashMap<Pair<String, String>, CampusChatMessage>()

    private val reminders = LinkedHashMap<String, ReminderRecord>()
    private val safetyReports = LinkedHashMap<String, SafetyReportRecord>()

    // -------------------------------------------------------------------------
    // Profiles & Social Graph
    // -------------------------------------------------------------------------

    @Synchronized
    override fun getOrCreateProfile(
        userId: String,
        defaultNickname: String,
        defaultAvatar: String,
    ): CampusProfile {
        return profiles.getOrPut(userId) {
            val cleanNickname = defaultNickname.trim().ifBlank { "松江同学" }
            val cleanAvatar = defaultAvatar.trim().ifBlank { defaultAvatarFor(cleanNickname) }
            CampusProfile(
                userId = userId,
                nickname = cleanNickname,
                avatarLabel = cleanAvatar,
                interests = emptyList(),
                anonymousByDefault = false,
            )
        }
    }

    @Synchronized
    override fun updateProfile(
        userId: String,
        request: UpdateCampusProfileRequest,
    ): CampusProfile {
        val existing = getOrCreateProfile(userId)
        val cleanNickname = request.nickname.trim().ifBlank { existing.nickname }
        val preservedAvatar = if (cleanNickname == existing.nickname && existing.avatarLabel.isNotBlank()) {
            existing.avatarLabel
        } else {
            defaultAvatarFor(cleanNickname)
        }
        val updated = existing.copy(
            nickname = cleanNickname,
            avatarLabel = preservedAvatar,
            interests = request.interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            anonymousByDefault = request.anonymousByDefault,
        )
        profiles[userId] = updated
        // Keep member display metadata synchronized across conversations
        conversations.values.forEach { conv ->
            conv.members[userId]?.let { member ->
                member.nickname = updated.nickname
                member.avatarLabel = updated.avatarLabel
            }
        }
        return updated
    }

    @Synchronized
    override fun searchProfiles(
        query: String,
        viewerId: String,
    ): List<CampusProfile> {
        val blocked = blocks[viewerId].orEmpty()
        val needle = query.trim().lowercase()
        return profiles.values
            .asSequence()
            .filter { it.userId != viewerId && it.userId !in blocked }
            .filter { profile ->
                needle.isEmpty() ||
                    profile.nickname.lowercase().contains(needle) ||
                    profile.userId.lowercase().contains(needle) ||
                    profile.interests.any { it.lowercase().contains(needle) }
            }
            .sortedBy { it.nickname }
            .take(20)
            .toList()
    }

    @Synchronized
    override fun toggleFollow(
        viewerId: String,
        targetUserId: String,
    ): Boolean {
        if (viewerId == targetUserId) return false
        val set = follows.getOrPut(viewerId) { LinkedHashSet() }
        return if (set.contains(targetUserId)) {
            set.remove(targetUserId)
            false
        } else {
            set.add(targetUserId)
            true
        }
    }

    @Synchronized
    override fun listFollowingIds(viewerId: String): Set<String> =
        follows[viewerId]?.toSet() ?: emptySet()

    @Synchronized
    override fun blockUser(
        viewerId: String,
        targetUserId: String,
    ) {
        if (viewerId == targetUserId) return
        blocks.getOrPut(viewerId) { LinkedHashSet() }.add(targetUserId)
        follows[viewerId]?.remove(targetUserId)
    }

    @Synchronized
    override fun unblockUser(
        viewerId: String,
        targetUserId: String,
    ) {
        blocks[viewerId]?.remove(targetUserId)
    }

    @Synchronized
    override fun listBlockedIds(viewerId: String): Set<String> =
        blocks[viewerId]?.toSet() ?: emptySet()

    // -------------------------------------------------------------------------
    // Plaza Feed & Interactions
    // -------------------------------------------------------------------------

    @Synchronized
    override fun createPost(
        authorId: String,
        request: CreateCampusPostRequest,
        now: Long,
    ): CampusPost {
        val mutationKey = authorId to request.clientMutationId
        postMutationIndex[mutationKey]?.let { existingId ->
            posts[existingId]?.let { existing ->
                return renderPost(existing, viewerId = authorId)
            }
        }
        getOrCreateProfile(authorId)
        val postId = "post-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val record = PostRecord(
            id = postId,
            authorId = authorId,
            clientMutationId = request.clientMutationId,
            topic = request.topic,
            content = request.content,
            anonymous = request.anonymous,
            usedItem = request.usedItem,
            media = request.media,
            inferredTags = emptyList(),
            campusZone = request.usedItem?.pickupZone,
            createdAt = now,
        )
        posts[postId] = record
        postMutationIndex[mutationKey] = postId
        return renderPost(record, viewerId = authorId)
    }

    @Synchronized
    override fun updatePostEnrichment(
        postId: String,
        inferredTags: List<String>,
        campusZone: String?,
    ) {
        val record = posts[postId] ?: return
        record.inferredTags = inferredTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (!campusZone.isNullOrBlank()) {
            record.campusZone = campusZone.trim()
        }
    }

    @Synchronized
    override fun getPost(
        postId: String,
        viewerId: String,
    ): CampusPost? {
        val record = posts[postId] ?: return null
        if (record.authorId in blocks[viewerId].orEmpty()) return null
        return renderPost(record, viewerId)
    }

    @Synchronized
    override fun listPosts(
        viewerId: String,
        mode: FeedMode,
        topic: CampusTopic?,
        searchQuery: String?,
        cursor: String?,
        limit: Int,
    ): CursorPage<CampusPost> {
        val safeLimit = limit.coerceIn(1, 100)
        val blocked = blocks[viewerId].orEmpty()
        val following = follows[viewerId].orEmpty()
        val decodedCursor = FeedCursor.decode(cursor)
        val needle = searchQuery?.trim()?.lowercase().orEmpty()

        val filtered = posts.values
            .asSequence()
            .filter { it.authorId !in blocked }
            .filter { record ->
                when (mode) {
                    FeedMode.FOLLOWING ->
                        record.authorId in following && (!record.anonymous || record.authorId == viewerId)
                    FeedMode.RECOMMENDED, FeedMode.LATEST -> true
                }
            }
            .filter { topic == null || it.topic == topic }
            .filter { record ->
                if (needle.isEmpty()) {
                    true
                } else {
                    val authorDisplay = if (record.anonymous) {
                        CampusStoreConstants.ANONYMOUS_ALIAS
                    } else {
                        profiles[record.authorId]?.nickname.orEmpty()
                    }
                    record.content.lowercase().contains(needle) ||
                        record.campusZone.orEmpty().lowercase().contains(needle) ||
                        record.usedItem?.title.orEmpty().lowercase().contains(needle) ||
                        record.usedItem?.pickupZone.orEmpty().lowercase().contains(needle) ||
                        record.inferredTags.any { it.lowercase().contains(needle) } ||
                        authorDisplay.lowercase().contains(needle)
                }
            }
            .sortedWith(compareByDescending<PostRecord> { it.createdAt }.thenByDescending { it.id })
            .filter { record ->
                if (decodedCursor == null) {
                    true
                } else {
                    record.createdAt < decodedCursor.createdAtEpochMillis ||
                        (record.createdAt == decodedCursor.createdAtEpochMillis && record.id < decodedCursor.id)
                }
            }
            .take(safeLimit + 1)
            .toList()

        val hasMore = filtered.size > safeLimit
        val pageRecords = if (hasMore) filtered.take(safeLimit) else filtered
        val nextCursor = if (hasMore && pageRecords.isNotEmpty()) {
            val last = pageRecords.last()
            FeedCursor(last.createdAt, last.id).encode()
        } else {
            null
        }
        return CursorPage(
            items = pageRecords.map { renderPost(it, viewerId) },
            nextCursor = nextCursor,
        )
    }

    @Synchronized
    override fun findRecentPostsByTopic(
        topic: CampusTopic,
        excludePostId: String,
        limit: Int,
    ): List<CampusPost> {
        val safeLimit = limit.coerceIn(1, 100)
        return posts.values
            .asSequence()
            .filter { it.topic == topic && it.id != excludePostId }
            .sortedWith(compareByDescending<PostRecord> { it.createdAt }.thenByDescending { it.id })
            .take(safeLimit)
            .map { renderPost(it, viewerId = "") }
            .toList()
    }

    @Synchronized
    override fun deleteOwnPost(
        userId: String,
        postId: String,
    ): Boolean {
        val record = posts[postId] ?: return false
        if (record.authorId != userId) return false
        posts.remove(postId)
        postMutationIndex.remove(record.authorId to record.clientMutationId)
        postLikes.remove(postId)
        comments.removeAll { it.postId == postId }
        return true
    }

    @Synchronized
    override fun toggleLike(
        userId: String,
        postId: String,
        now: Long,
    ): CampusPost? {
        val record = posts[postId] ?: return null
        val likes = postLikes.getOrPut(postId) { LinkedHashSet() }
        if (!likes.remove(userId)) {
            likes.add(userId)
        }
        return renderPost(record, viewerId = userId)
    }

    @Synchronized
    override fun addComment(
        userId: String,
        postId: String,
        request: CreateCampusCommentRequest,
        now: Long,
    ): CampusComment? {
        if (postId !in posts) return null
        val profile = getOrCreateProfile(userId)
        val alias = if (request.anonymous) CampusStoreConstants.ANONYMOUS_ALIAS else profile.nickname
        val record = CommentRecord(
            id = "cmt-${UUID.randomUUID().toString().replace("-", "").take(16)}",
            postId = postId,
            authorId = userId,
            authorAlias = alias,
            anonymous = request.anonymous,
            content = request.content,
            createdAt = now,
        )
        comments.add(record)
        return renderComment(record, viewerId = userId)
    }

    @Synchronized
    override fun listComments(
        postId: String,
        viewerId: String,
    ): List<CampusComment> {
        val blocked = blocks[viewerId].orEmpty()
        return comments
            .asSequence()
            .filter { it.postId == postId && it.authorId !in blocked }
            .sortedWith(compareBy<CommentRecord> { it.createdAt }.thenBy { it.id })
            .map { renderComment(it, viewerId) }
            .toList()
    }

    // -------------------------------------------------------------------------
    // Messages, Consent Requests & 20-Member Groups
    // -------------------------------------------------------------------------

    @Synchronized
    override fun listConversations(userId: String): List<ConversationSummary> {
        return conversations.values
            .asSequence()
            .filter { userId in it.members }
            .map { conv -> renderConversation(conv, viewerId = userId) to conv.createdAt }
            .sortedWith(
                compareByDescending<Pair<ConversationSummary, Long>> { it.first.lastMessageEpochMillis }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.id },
            )
            .map { it.first }
            .toList()
    }

    @Synchronized
    override fun openOrGetDirectConversation(
        userA: String,
        userB: String,
        now: Long,
    ): ConversationSummary {
        val convId = directConversationId(userA, userB)
        conversations[convId]?.let { existing ->
            return renderConversation(existing, viewerId = userA)
        }
        val profileA = getOrCreateProfile(userA)
        val profileB = getOrCreateProfile(userB)
        val conv = ConversationRecord(
            id = convId,
            kind = ConversationKind.DIRECT,
            title = profileB.nickname,
            avatarLabel = profileB.avatarLabel,
            ownerId = null,
            maxMembers = 2,
            createdAt = now,
        )
        conv.members[userA] = MemberRecord(
            userId = userA,
            nickname = profileA.nickname,
            avatarLabel = profileA.avatarLabel,
            isOwner = false,
            muted = false,
            lastReadAt = now,
        )
        if (userB != userA) {
            conv.members[userB] = MemberRecord(
                userId = userB,
                nickname = profileB.nickname,
                avatarLabel = profileB.avatarLabel,
                isOwner = false,
                muted = false,
                lastReadAt = now,
            )
        }
        conversations[convId] = conv
        return renderConversation(conv, viewerId = userA)
    }

    @Synchronized
    override fun createMessageRequest(
        senderId: String,
        payload: CreateMessageRequestPayload,
        now: Long,
    ): DirectMessageRequestItem {
        val senderProfile = getOrCreateProfile(senderId)
        val id = "mreq-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val record = MessageRequestRecord(
            id = id,
            senderId = senderId,
            recipientId = payload.recipientUserId,
            senderNickname = senderProfile.nickname,
            senderAvatarLabel = senderProfile.avatarLabel,
            contextLabel = payload.contextLabel.trim().ifBlank { "来自广场动态" },
            greeting = payload.greeting.trim(),
            createdAt = now,
        )
        messageRequests[id] = record
        return record.toContract()
    }

    @Synchronized
    override fun listIncomingMessageRequests(userId: String): List<DirectMessageRequestItem> {
        val blocked = blocks[userId].orEmpty()
        return messageRequests.values
            .asSequence()
            .filter { it.recipientId == userId && it.senderId !in blocked }
            .sortedWith(compareByDescending<MessageRequestRecord> { it.createdAt }.thenByDescending { it.id })
            .map { it.toContract() }
            .toList()
    }

    @Synchronized
    override fun acceptMessageRequest(
        userId: String,
        requestId: String,
        now: Long,
    ): ConversationSummary? {
        val req = messageRequests[requestId] ?: return null
        if (req.recipientId != userId) return null
        messageRequests.remove(requestId)
        return openOrGetDirectConversation(userA = userId, userB = req.senderId, now = now)
    }

    @Synchronized
    override fun declineMessageRequest(
        userId: String,
        requestId: String,
    ): Boolean {
        val req = messageRequests[requestId] ?: return false
        if (req.recipientId != userId) return false
        messageRequests.remove(requestId)
        return true
    }

    @Synchronized
    override fun createGroup(
        ownerId: String,
        payload: CreateGroupPayload,
        now: Long,
        maxGroupMembers: Int,
    ): ConversationSummary {
        val memberIds = (listOf(ownerId) + payload.initialMemberIds).distinct()
        if (memberIds.size > maxGroupMembers) {
            throw IllegalStateException(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED)
        }
        val cleanTitle = payload.name.trim().ifBlank { "松江小群" }
        val convId = "grp-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val conv = ConversationRecord(
            id = convId,
            kind = ConversationKind.GROUP,
            title = cleanTitle,
            avatarLabel = defaultAvatarFor(cleanTitle),
            ownerId = ownerId,
            maxMembers = maxGroupMembers,
            createdAt = now,
        )
        memberIds.forEach { memberId ->
            val profile = getOrCreateProfile(memberId)
            conv.members[memberId] = MemberRecord(
                userId = memberId,
                nickname = profile.nickname,
                avatarLabel = profile.avatarLabel,
                isOwner = memberId == ownerId,
                muted = false,
                lastReadAt = now,
            )
        }
        conversations[convId] = conv
        return renderConversation(conv, viewerId = ownerId)
    }

    @Synchronized
    override fun inviteToGroup(
        inviterId: String,
        conversationId: String,
        targetUserId: String,
        now: Long,
        maxGroupMembers: Int,
    ): ConversationSummary {
        val conv = conversations[conversationId]
            ?: throw IllegalStateException(CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND)
        if (conv.kind != ConversationKind.GROUP) {
            throw IllegalStateException(CampusStoreConstants.ERR_NOT_A_GROUP)
        }
        if (inviterId !in conv.members) {
            throw IllegalStateException(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER)
        }
        if (targetUserId in conv.members) {
            return renderConversation(conv, viewerId = inviterId)
        }
        val cap = minOf(conv.maxMembers, maxGroupMembers)
        if (conv.members.size >= cap) {
            throw IllegalStateException(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED)
        }
        val targetProfile = getOrCreateProfile(targetUserId)
        conv.members[targetUserId] = MemberRecord(
            userId = targetUserId,
            nickname = targetProfile.nickname,
            avatarLabel = targetProfile.avatarLabel,
            isOwner = false,
            muted = false,
            lastReadAt = now,
        )
        return renderConversation(conv, viewerId = inviterId)
    }

    @Synchronized
    override fun removeGroupMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
    ): Boolean {
        val conv = conversations[conversationId] ?: return false
        if (conv.kind != ConversationKind.GROUP) return false
        val actor = conv.members[actorId] ?: return false
        if (!actor.isOwner || targetUserId == actorId) return false
        return conv.members.remove(targetUserId) != null
    }

    @Synchronized
    override fun toggleMuteMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
        muted: Boolean,
    ): Boolean {
        val conv = conversations[conversationId] ?: return false
        if (conv.kind != ConversationKind.GROUP) return false
        val actor = conv.members[actorId] ?: return false
        if (!actor.isOwner || targetUserId == actorId) return false
        val target = conv.members[targetUserId] ?: return false
        target.muted = muted
        return true
    }

    @Synchronized
    override fun leaveGroup(
        userId: String,
        conversationId: String,
    ): Boolean {
        val conv = conversations[conversationId] ?: return false
        if (conv.kind != ConversationKind.GROUP) return false
        val removed = conv.members.remove(userId) ?: return false
        if (removed.isOwner && conv.members.isNotEmpty()) {
            val nextOwner = conv.members.values.first()
            nextOwner.isOwner = true
            conv.ownerId = nextOwner.userId
        }
        return true
    }

    @Synchronized
    override fun appendChatMessage(
        senderId: String,
        conversationId: String,
        payload: SendChatPayload,
        now: Long,
    ): Pair<CampusChatMessage, Boolean> {
        val conv = conversations[conversationId]
            ?: throw IllegalStateException(CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND)
        val member = conv.members[senderId]
            ?: throw IllegalStateException(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER)
        if (member.muted) {
            throw IllegalStateException(CampusStoreConstants.ERR_MEMBER_MUTED)
        }
        val idemKey = conversationId to payload.clientMessageId
        chatIdempotencyIndex[idemKey]?.let { existing ->
            return existing to false
        }
        val profile = getOrCreateProfile(senderId, defaultNickname = member.nickname, defaultAvatar = member.avatarLabel)
        val message = CampusChatMessage(
            id = "msg-${UUID.randomUUID().toString().replace("-", "").take(16)}",
            conversationId = conversationId,
            clientMessageId = payload.clientMessageId,
            senderId = senderId,
            senderNickname = profile.nickname,
            content = payload.content,
            media = payload.media,
            createdAtEpochMillis = now,
            deliveryState = DeliveryState.DELIVERED,
        )
        chatMessages.getOrPut(conversationId) { ArrayList() }.add(message)
        chatIdempotencyIndex[idemKey] = message
        if (now > member.lastReadAt) {
            member.lastReadAt = now
        }
        return message to true
    }

    @Synchronized
    override fun listChatMessages(
        userId: String,
        conversationId: String,
        limit: Int,
    ): List<CampusChatMessage> {
        val conv = conversations[conversationId] ?: return emptyList()
        if (userId !in conv.members) return emptyList()
        val safeLimit = limit.coerceIn(1, 200)
        val all = chatMessages[conversationId].orEmpty()
        return all
            .sortedWith(compareBy<CampusChatMessage> { it.createdAtEpochMillis }.thenBy { it.id })
            .takeLast(safeLimit)
    }

    @Synchronized
    override fun markConversationRead(
        userId: String,
        conversationId: String,
        now: Long,
    ) {
        val member = conversations[conversationId]?.members?.get(userId) ?: return
        if (now > member.lastReadAt) {
            member.lastReadAt = now
        }
    }

    // -------------------------------------------------------------------------
    // Reminders & Safety
    // -------------------------------------------------------------------------

    @Synchronized
    override fun createReminder(
        recipientUserId: String,
        kind: ReminderKind,
        title: String,
        body: String,
        pinned: Boolean,
        target: ReminderTarget,
        now: Long,
    ): CampusReminder {
        val id = "rem-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val record = ReminderRecord(
            id = id,
            recipientUserId = recipientUserId,
            kind = kind,
            title = title,
            body = body,
            pinned = pinned,
            read = false,
            target = target,
            createdAt = now,
        )
        reminders[id] = record
        return record.toContract()
    }

    @Synchronized
    override fun broadcastAnnouncement(
        payload: CreateAnnouncementPayload,
        recipientIds: Collection<String>,
        now: Long,
    ): List<CampusReminder> {
        val target = payload.targetPostId?.takeIf { it.isNotBlank() }?.let { ReminderTarget.PostDetail(it) }
            ?: ReminderTarget.None
        return recipientIds.distinct().map { recipientId ->
            createReminder(
                recipientUserId = recipientId,
                kind = ReminderKind.SYSTEM_ANNOUNCEMENT,
                title = payload.title,
                body = payload.body,
                pinned = payload.pinned,
                target = target,
                now = now,
            )
        }
    }

    @Synchronized
    override fun listReminders(
        userId: String,
        kind: ReminderKind?,
    ): List<CampusReminder> {
        return reminders.values
            .asSequence()
            .filter { it.recipientUserId == userId && (kind == null || it.kind == kind) }
            .sortedWith(
                compareByDescending<ReminderRecord> { it.pinned }
                    .thenByDescending { it.createdAt }
                    .thenByDescending { it.id },
            )
            .map { it.toContract() }
            .toList()
    }

    @Synchronized
    override fun unreadReminderCount(userId: String): Int =
        reminders.values.count { it.recipientUserId == userId && !it.read }

    @Synchronized
    override fun markReminderRead(
        userId: String,
        reminderId: String,
    ) {
        val record = reminders[reminderId] ?: return
        if (record.recipientUserId == userId) {
            record.read = true
        }
    }

    @Synchronized
    override fun markAllRemindersRead(userId: String) {
        reminders.values.forEach { record ->
            if (record.recipientUserId == userId) {
                record.read = true
            }
        }
    }

    @Synchronized
    override fun createSafetyReport(
        reporterId: String,
        request: CreateSafetyReportRequest,
        status: String,
        triageSummary: String,
        now: Long,
    ): SafetyReportReceipt {
        val id = "rep-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val record = SafetyReportRecord(
            id = id,
            reporterId = reporterId,
            targetKind = request.targetKind,
            targetId = request.targetId,
            reason = request.reason,
            note = request.note,
            status = status,
            triageSummary = triageSummary,
            createdAt = now,
        )
        safetyReports[id] = record
        return record.toReceipt()
    }

    @Synchronized
    override fun updateSafetyReportTriage(
        reportId: String,
        status: String,
        triageSummary: String,
    ): SafetyReportReceipt? {
        val record = safetyReports[reportId] ?: return null
        record.status = status
        record.triageSummary = triageSummary
        return record.toReceipt()
    }

    @Synchronized
    override fun getSafetyReport(reportId: String): SafetyReportReceipt? =
        safetyReports[reportId]?.toReceipt()

    // -------------------------------------------------------------------------
    // Internal Renderers
    // -------------------------------------------------------------------------

    private fun renderPost(record: PostRecord, viewerId: String): CampusPost {
        val isOwner = record.authorId == viewerId
        val profile = profiles[record.authorId]
        val exposedAuthorId = if (record.anonymous && !isOwner) {
            CampusStoreConstants.ANONYMOUS_AUTHOR_ID
        } else {
            record.authorId
        }
        val authorAlias = if (record.anonymous) {
            CampusStoreConstants.ANONYMOUS_ALIAS
        } else {
            profile?.nickname ?: "松江同学"
        }
        val authorAvatar = if (record.anonymous) {
            CampusStoreConstants.ANONYMOUS_AVATAR_LABEL
        } else {
            profile?.avatarLabel ?: defaultAvatarFor(authorAlias)
        }
        val followingAuthor = if (record.anonymous && !isOwner) {
            false
        } else {
            record.authorId in follows[viewerId].orEmpty()
        }
        val likes = postLikes[record.id]
        val commentCount = comments.count { it.postId == record.id }
        return CampusPost(
            id = record.id,
            authorId = exposedAuthorId,
            authorAlias = authorAlias,
            authorAvatarLabel = authorAvatar,
            anonymous = record.anonymous,
            followingAuthor = followingAuthor,
            topic = record.topic,
            content = record.content,
            usedItem = record.usedItem,
            media = record.media,
            inferredTags = record.inferredTags,
            campusZone = record.campusZone,
            likeCount = likes?.size ?: 0,
            commentCount = commentCount,
            likedByViewer = likes?.contains(viewerId) == true,
            createdAtEpochMillis = record.createdAt,
        )
    }

    private fun renderComment(record: CommentRecord, viewerId: String): CampusComment {
        val exposedAuthorId = if (record.anonymous && record.authorId != viewerId) {
            CampusStoreConstants.ANONYMOUS_AUTHOR_ID
        } else {
            record.authorId
        }
        return CampusComment(
            id = record.id,
            postId = record.postId,
            authorId = exposedAuthorId,
            authorAlias = record.authorAlias,
            anonymous = record.anonymous,
            content = record.content,
            createdAtEpochMillis = record.createdAt,
        )
    }

    private fun renderConversation(conv: ConversationRecord, viewerId: String): ConversationSummary {
        val viewerMember = conv.members[viewerId]
        val messages = chatMessages[conv.id].orEmpty()
        val latest = messages.maxWithOrNull(compareBy<CampusChatMessage> { it.createdAtEpochMillis }.thenBy { it.id })
        val unreadCount = if (viewerMember == null) {
            0
        } else {
            messages.count { it.createdAtEpochMillis > viewerMember.lastReadAt && it.senderId != viewerId }
        }
        val lastPreview = when {
            latest == null -> ""
            latest.content.isNotBlank() -> latest.content
            latest.media.isNotEmpty() -> "[媒体消息]"
            else -> ""
        }
        val memberInfos = conv.members.values
            .sortedWith(compareByDescending<MemberRecord> { it.isOwner }.thenBy { it.userId })
            .map { member ->
                val profile = profiles[member.userId]
                GroupMemberInfo(
                    userId = member.userId,
                    nickname = profile?.nickname ?: member.nickname,
                    avatarLabel = profile?.avatarLabel ?: member.avatarLabel,
                    isOwner = member.isOwner,
                    muted = member.muted,
                )
            }

        return if (conv.kind == ConversationKind.DIRECT) {
            val peer = memberInfos.firstOrNull { it.userId != viewerId } ?: memberInfos.firstOrNull()
            ConversationSummary(
                id = conv.id,
                kind = ConversationKind.DIRECT,
                title = peer?.nickname ?: conv.title,
                avatarLabel = peer?.avatarLabel ?: conv.avatarLabel,
                peerUserId = peer?.userId,
                memberCount = memberInfos.size,
                maxMembers = conv.maxMembers,
                lastPreview = lastPreview,
                lastMessageEpochMillis = latest?.createdAtEpochMillis ?: 0L,
                unreadCount = unreadCount,
                members = memberInfos,
            )
        } else {
            ConversationSummary(
                id = conv.id,
                kind = ConversationKind.GROUP,
                title = conv.title,
                avatarLabel = conv.avatarLabel,
                peerUserId = null,
                memberCount = memberInfos.size,
                maxMembers = conv.maxMembers,
                lastPreview = lastPreview,
                lastMessageEpochMillis = latest?.createdAtEpochMillis ?: 0L,
                unreadCount = unreadCount,
                members = memberInfos,
            )
        }
    }

    private fun MessageRequestRecord.toContract(): DirectMessageRequestItem =
        DirectMessageRequestItem(
            id = id,
            senderId = senderId,
            senderNickname = senderNickname,
            senderAvatarLabel = senderAvatarLabel,
            contextLabel = contextLabel,
            greeting = greeting,
            createdAtEpochMillis = createdAt,
        )

    private fun ReminderRecord.toContract(): CampusReminder =
        CampusReminder(
            id = id,
            kind = kind,
            title = title,
            body = body,
            pinned = pinned,
            read = read,
            target = target,
            createdAtEpochMillis = createdAt,
        )

    private fun SafetyReportRecord.toReceipt(): SafetyReportReceipt =
        SafetyReportReceipt(
            reportId = id,
            status = status,
            triageSummary = triageSummary,
        )
}
