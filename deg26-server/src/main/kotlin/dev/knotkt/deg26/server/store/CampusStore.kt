package dev.knotkt.deg26.server.store

import dev.knotkt.contracts.CursorPage
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusComment
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusProfile
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReportReceipt
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import java.security.MessageDigest

object CampusStoreConstants {
    const val ANONYMOUS_AUTHOR_ID: String = "anonymous"
    const val ANONYMOUS_ALIAS: String = "松江匿名同学"
    const val ANONYMOUS_AVATAR_LABEL: String = "匿"
    const val DEFAULT_MAX_GROUP_MEMBERS: Int = 20

    const val ERR_GROUP_MEMBER_LIMIT_EXCEEDED: String = "GROUP_MEMBER_LIMIT_EXCEEDED"
    const val ERR_NOT_CONVERSATION_MEMBER: String = "NOT_CONVERSATION_MEMBER"
    const val ERR_MEMBER_MUTED: String = "MEMBER_MUTED"
    const val ERR_CONVERSATION_NOT_FOUND: String = "CONVERSATION_NOT_FOUND"
    const val ERR_NOT_A_GROUP: String = "NOT_A_GROUP"
}

internal data class FeedCursor(
    val createdAtEpochMillis: Long,
    val id: String,
) {
    fun encode(): String = "$createdAtEpochMillis:$id"

    companion object {
        fun decode(raw: String?): FeedCursor? {
            if (raw.isNullOrBlank()) return null
            val idx = raw.indexOf(':')
            if (idx <= 0 || idx == raw.lastIndex) return null
            val ts = raw.substring(0, idx).toLongOrNull() ?: return null
            val id = raw.substring(idx + 1)
            return FeedCursor(ts, id)
        }
    }
}

internal fun directConversationId(userA: String, userB: String): String {
    val pair = listOf(userA, userB).sorted().joinToString("|")
    val digest = MessageDigest.getInstance("SHA-256").digest(pair.toByteArray(Charsets.UTF_8))
    val hex = digest.take(12).joinToString("") { "%02x".format(it) }
    return "dm-$hex"
}

internal fun defaultAvatarFor(nickname: String): String =
    nickname.trim().take(1).ifBlank { "同" }

interface CampusStore {

    // -------------------------------------------------------------------------
    // Profiles & Social Graph
    // -------------------------------------------------------------------------

    fun getOrCreateProfile(
        userId: String,
        defaultNickname: String = "松江同学",
        defaultAvatar: String = defaultAvatarFor(defaultNickname),
    ): CampusProfile

    fun updateProfile(
        userId: String,
        request: UpdateCampusProfileRequest,
    ): CampusProfile

    fun searchProfiles(
        query: String,
        viewerId: String,
    ): List<CampusProfile>

    fun toggleFollow(
        viewerId: String,
        targetUserId: String,
    ): Boolean

    fun listFollowingIds(viewerId: String): Set<String>

    fun blockUser(
        viewerId: String,
        targetUserId: String,
    )

    fun unblockUser(
        viewerId: String,
        targetUserId: String,
    )

    fun listBlockedIds(viewerId: String): Set<String>

    // -------------------------------------------------------------------------
    // Plaza Feed & Interactions
    // -------------------------------------------------------------------------

    fun createPost(
        authorId: String,
        request: CreateCampusPostRequest,
        now: Long = System.currentTimeMillis(),
    ): CampusPost

    fun updatePostEnrichment(
        postId: String,
        inferredTags: List<String>,
        campusZone: String?,
    )

    fun getPost(
        postId: String,
        viewerId: String,
    ): CampusPost?

    fun listPosts(
        viewerId: String,
        mode: FeedMode = FeedMode.RECOMMENDED,
        topic: CampusTopic? = null,
        searchQuery: String? = null,
        cursor: String? = null,
        limit: Int = 20,
    ): CursorPage<CampusPost>

    fun findRecentPostsByTopic(
        topic: CampusTopic,
        excludePostId: String,
        limit: Int = 15,
    ): List<CampusPost>

    fun deleteOwnPost(
        userId: String,
        postId: String,
    ): Boolean

    fun toggleLike(
        userId: String,
        postId: String,
        now: Long = System.currentTimeMillis(),
    ): CampusPost?

    fun addComment(
        userId: String,
        postId: String,
        request: CreateCampusCommentRequest,
        now: Long = System.currentTimeMillis(),
    ): CampusComment?

    fun listComments(
        postId: String,
        viewerId: String,
    ): List<CampusComment>

    // -------------------------------------------------------------------------
    // Messages, Consent Requests & 20-Member Groups
    // -------------------------------------------------------------------------

    fun listConversations(userId: String): List<ConversationSummary>

    fun openOrGetDirectConversation(
        userA: String,
        userB: String,
        now: Long = System.currentTimeMillis(),
    ): ConversationSummary

    fun createMessageRequest(
        senderId: String,
        payload: CreateMessageRequestPayload,
        now: Long = System.currentTimeMillis(),
    ): DirectMessageRequestItem

    fun listIncomingMessageRequests(userId: String): List<DirectMessageRequestItem>

    fun acceptMessageRequest(
        userId: String,
        requestId: String,
        now: Long = System.currentTimeMillis(),
    ): ConversationSummary?

    fun declineMessageRequest(
        userId: String,
        requestId: String,
    ): Boolean

    fun createGroup(
        ownerId: String,
        payload: CreateGroupPayload,
        now: Long = System.currentTimeMillis(),
        maxGroupMembers: Int = CampusStoreConstants.DEFAULT_MAX_GROUP_MEMBERS,
    ): ConversationSummary

    fun inviteToGroup(
        inviterId: String,
        conversationId: String,
        targetUserId: String,
        now: Long = System.currentTimeMillis(),
        maxGroupMembers: Int = CampusStoreConstants.DEFAULT_MAX_GROUP_MEMBERS,
    ): ConversationSummary

    fun removeGroupMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
    ): Boolean

    fun toggleMuteMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
        muted: Boolean,
    ): Boolean

    fun leaveGroup(
        userId: String,
        conversationId: String,
    ): Boolean

    fun appendChatMessage(
        senderId: String,
        conversationId: String,
        payload: SendChatPayload,
        now: Long = System.currentTimeMillis(),
    ): Pair<CampusChatMessage, Boolean>

    fun listChatMessages(
        userId: String,
        conversationId: String,
        limit: Int = 50,
    ): List<CampusChatMessage>

    fun markConversationRead(
        userId: String,
        conversationId: String,
        now: Long = System.currentTimeMillis(),
    )

    // -------------------------------------------------------------------------
    // Reminders & Safety
    // -------------------------------------------------------------------------

    fun createReminder(
        recipientUserId: String,
        kind: ReminderKind,
        title: String,
        body: String,
        pinned: Boolean = false,
        target: ReminderTarget = ReminderTarget.None,
        now: Long = System.currentTimeMillis(),
    ): CampusReminder

    fun broadcastAnnouncement(
        payload: CreateAnnouncementPayload,
        recipientIds: Collection<String>,
        now: Long = System.currentTimeMillis(),
    ): List<CampusReminder>

    fun listReminders(
        userId: String,
        kind: ReminderKind? = null,
    ): List<CampusReminder>

    fun unreadReminderCount(userId: String): Int

    fun markReminderRead(
        userId: String,
        reminderId: String,
    )

    fun markAllRemindersRead(userId: String)

    fun createSafetyReport(
        reporterId: String,
        request: CreateSafetyReportRequest,
        status: String = "PENDING_REVIEW",
        triageSummary: String = "",
        now: Long = System.currentTimeMillis(),
    ): SafetyReportReceipt

    fun updateSafetyReportTriage(
        reportId: String,
        status: String,
        triageSummary: String,
    ): SafetyReportReceipt?

    fun getSafetyReport(reportId: String): SafetyReportReceipt?
}
