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
import dev.knotkt.deg26.contracts.SafetyReportReceipt
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object CampusSqlMigrations {
    private val migrationResources = listOf(
        "/db/migration/V1__profiles_and_follows.sql",
        "/db/migration/V2__campus_posts_and_interactions.sql",
        "/db/migration/V3__conversations_groups_and_messages.sql",
        "/db/migration/V4__reminders_and_safety.sql",
    )

    fun applyAll(connectionProvider: () -> Connection) {
        connectionProvider().use { conn ->
            val previousAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                for (resourcePath in migrationResources) {
                    val sqlText = CampusSqlMigrations::class.java.getResourceAsStream(resourcePath)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Missing SQL migration resource: $resourcePath")

                    val cleaned = sqlText
                        .lineSequence()
                        .filterNot { it.trimStart().startsWith("--") }
                        .joinToString("\n")

                    val statements = cleaned
                        .split(';')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }

                    conn.createStatement().use { stmt ->
                        for (sql in statements) {
                            stmt.execute(sql)
                        }
                    }
                }
                conn.commit()
            } catch (t: Throwable) {
                runCatching { conn.rollback() }
                throw t
            } finally {
                runCatching { conn.autoCommit = previousAutoCommit }
            }
        }
    }
}

class JdbcCampusStore(
    private val connectionProvider: () -> Connection,
) : CampusStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private inline fun <T> withConnection(block: (Connection) -> T): T =
        connectionProvider().use { conn -> block(conn) }

    private inline fun <T> inTransaction(block: (Connection) -> T): T =
        connectionProvider().use { conn ->
            val previousAutoCommit = conn.autoCommit
            conn.autoCommit = false
            try {
                val result = block(conn)
                conn.commit()
                result
            } catch (t: Throwable) {
                runCatching { conn.rollback() }
                throw t
            } finally {
                runCatching { conn.autoCommit = previousAutoCommit }
            }
        }

    // -------------------------------------------------------------------------
    // Profiles & Social Graph
    // -------------------------------------------------------------------------

    override fun getOrCreateProfile(
        userId: String,
        defaultNickname: String,
        defaultAvatar: String,
    ): CampusProfile = inTransaction { conn ->
        getOrCreateProfileTx(conn, userId, defaultNickname, defaultAvatar)
    }

    private fun getOrCreateProfileTx(
        conn: Connection,
        userId: String,
        defaultNickname: String = "松江同学",
        defaultAvatar: String = defaultAvatarFor(defaultNickname),
    ): CampusProfile {
        findProfileTx(conn, userId)?.let { return it }
        val cleanNickname = defaultNickname.trim().ifBlank { "松江同学" }
        val cleanAvatar = defaultAvatar.trim().ifBlank { defaultAvatarFor(cleanNickname) }
        val now = System.currentTimeMillis()
        conn.prepareStatement(
            """
            INSERT INTO campus_profiles (user_id, nickname, avatar_label, interests_json, anonymous_by_default, updated_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, userId)
            ps.setString(2, cleanNickname)
            ps.setString(3, cleanAvatar)
            ps.setString(4, "[]")
            ps.setBoolean(5, false)
            ps.setLong(6, now)
            ps.executeUpdate()
        }
        return CampusProfile(
            userId = userId,
            nickname = cleanNickname,
            avatarLabel = cleanAvatar,
            interests = emptyList(),
            anonymousByDefault = false,
        )
    }

    private fun findProfileTx(conn: Connection, userId: String): CampusProfile? {
        conn.prepareStatement(
            """
            SELECT user_id, nickname, avatar_label, interests_json, anonymous_by_default
            FROM campus_profiles
            WHERE user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                return if (rs.next()) readProfile(rs) else null
            }
        }
    }

    override fun updateProfile(
        userId: String,
        request: UpdateCampusProfileRequest,
    ): CampusProfile = inTransaction { conn ->
        val existing = getOrCreateProfileTx(conn, userId)
        val cleanNickname = request.nickname.trim().ifBlank { existing.nickname }
        val cleanAvatar = if (cleanNickname == existing.nickname && existing.avatarLabel.isNotBlank()) {
            existing.avatarLabel
        } else {
            defaultAvatarFor(cleanNickname)
        }
        val cleanInterests = request.interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val now = System.currentTimeMillis()

        conn.prepareStatement(
            """
            UPDATE campus_profiles
            SET nickname = ?, avatar_label = ?, interests_json = ?, anonymous_by_default = ?, updated_at = ?
            WHERE user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, cleanNickname)
            ps.setString(2, cleanAvatar)
            ps.setString(3, json.encodeToString(cleanInterests))
            ps.setBoolean(4, request.anonymousByDefault)
            ps.setLong(5, now)
            ps.setString(6, userId)
            ps.executeUpdate()
        }

        conn.prepareStatement(
            """
            UPDATE campus_conversation_members
            SET nickname = ?, avatar_label = ?
            WHERE user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, cleanNickname)
            ps.setString(2, cleanAvatar)
            ps.setString(3, userId)
            ps.executeUpdate()
        }

        CampusProfile(
            userId = userId,
            nickname = cleanNickname,
            avatarLabel = cleanAvatar,
            interests = cleanInterests,
            anonymousByDefault = request.anonymousByDefault,
        )
    }

    override fun searchProfiles(
        query: String,
        viewerId: String,
    ): List<CampusProfile> = withConnection { conn ->
        val blocked = listBlockedIdsTx(conn, viewerId)
        val needle = query.trim().lowercase()
        val results = ArrayList<CampusProfile>()
        conn.prepareStatement(
            """
            SELECT user_id, nickname, avatar_label, interests_json, anonymous_by_default
            FROM campus_profiles
            WHERE user_id <> ?
            ORDER BY nickname ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, viewerId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val profile = readProfile(rs)
                    if (profile.userId in blocked) continue
                    val matches = needle.isEmpty() ||
                        profile.nickname.lowercase().contains(needle) ||
                        profile.userId.lowercase().contains(needle) ||
                        profile.interests.any { it.lowercase().contains(needle) }
                    if (matches) {
                        results.add(profile)
                        if (results.size >= 20) break
                    }
                }
            }
        }
        results
    }

    override fun toggleFollow(
        viewerId: String,
        targetUserId: String,
    ): Boolean = inTransaction { conn ->
        if (viewerId == targetUserId) return@inTransaction false
        val deleted = conn.prepareStatement(
            "DELETE FROM campus_follows WHERE follower_id = ? AND followee_id = ?",
        ).use { ps ->
            ps.setString(1, viewerId)
            ps.setString(2, targetUserId)
            ps.executeUpdate()
        }
        if (deleted > 0) {
            false
        } else {
            conn.prepareStatement(
                "INSERT INTO campus_follows (follower_id, followee_id, created_at) VALUES (?, ?, ?)",
            ).use { ps ->
                ps.setString(1, viewerId)
                ps.setString(2, targetUserId)
                ps.setLong(3, System.currentTimeMillis())
                ps.executeUpdate()
            }
            true
        }
    }

    override fun listFollowingIds(viewerId: String): Set<String> = withConnection { conn ->
        listFollowingIdsTx(conn, viewerId)
    }

    private fun listFollowingIdsTx(conn: Connection, viewerId: String): Set<String> {
        val result = LinkedHashSet<String>()
        conn.prepareStatement(
            "SELECT followee_id FROM campus_follows WHERE follower_id = ?",
        ).use { ps ->
            ps.setString(1, viewerId)
            ps.executeQuery().use { rs ->
                while (rs.next()) result.add(rs.getString(1))
            }
        }
        return result
    }

    override fun blockUser(
        viewerId: String,
        targetUserId: String,
    ) {
        if (viewerId == targetUserId) return
        inTransaction { conn ->
            val exists = conn.prepareStatement(
                "SELECT 1 FROM campus_blocks WHERE blocker_id = ? AND blocked_id = ?",
            ).use { ps ->
                ps.setString(1, viewerId)
                ps.setString(2, targetUserId)
                ps.executeQuery().use { it.next() }
            }
            if (!exists) {
                conn.prepareStatement(
                    "INSERT INTO campus_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, ?)",
                ).use { ps ->
                    ps.setString(1, viewerId)
                    ps.setString(2, targetUserId)
                    ps.setLong(3, System.currentTimeMillis())
                    ps.executeUpdate()
                }
            }
            conn.prepareStatement(
                "DELETE FROM campus_follows WHERE follower_id = ? AND followee_id = ?",
            ).use { ps ->
                ps.setString(1, viewerId)
                ps.setString(2, targetUserId)
                ps.executeUpdate()
            }
        }
    }

    override fun unblockUser(
        viewerId: String,
        targetUserId: String,
    ) {
        inTransaction { conn ->
            conn.prepareStatement(
                "DELETE FROM campus_blocks WHERE blocker_id = ? AND blocked_id = ?",
            ).use { ps ->
                ps.setString(1, viewerId)
                ps.setString(2, targetUserId)
                ps.executeUpdate()
            }
        }
    }

    override fun listBlockedIds(viewerId: String): Set<String> = withConnection { conn ->
        listBlockedIdsTx(conn, viewerId)
    }

    private fun listBlockedIdsTx(conn: Connection, viewerId: String): Set<String> {
        val result = LinkedHashSet<String>()
        conn.prepareStatement(
            "SELECT blocked_id FROM campus_blocks WHERE blocker_id = ?",
        ).use { ps ->
            ps.setString(1, viewerId)
            ps.executeQuery().use { rs ->
                while (rs.next()) result.add(rs.getString(1))
            }
        }
        return result
    }

    // -------------------------------------------------------------------------
    // Plaza Feed & Interactions
    // -------------------------------------------------------------------------

    override fun createPost(
        authorId: String,
        request: CreateCampusPostRequest,
        now: Long,
    ): CampusPost = inTransaction { conn ->
        val existingId = conn.prepareStatement(
            "SELECT id FROM campus_posts WHERE author_id = ? AND client_mutation_id = ?",
        ).use { ps ->
            ps.setString(1, authorId)
            ps.setString(2, request.clientMutationId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
        if (existingId != null) {
            return@inTransaction getPostTx(conn, existingId, viewerId = authorId, ignoreBlocks = true)!!
        }

        getOrCreateProfileTx(conn, authorId)
        val postId = "post-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val usedItemJson = request.usedItem?.let { json.encodeToString(it) }
        val mediaJson = json.encodeToString(request.media)
        val campusZone = request.usedItem?.pickupZone

        conn.prepareStatement(
            """
            INSERT INTO campus_posts (
                id, author_id, client_mutation_id, topic, content, anonymous,
                used_item_json, media_json, inferred_tags_json, campus_zone, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, postId)
            ps.setString(2, authorId)
            ps.setString(3, request.clientMutationId)
            ps.setString(4, request.topic.name)
            ps.setString(5, request.content)
            ps.setBoolean(6, request.anonymous)
            ps.setString(7, usedItemJson)
            ps.setString(8, mediaJson)
            ps.setString(9, "[]")
            ps.setString(10, campusZone)
            ps.setLong(11, now)
            ps.executeUpdate()
        }

        getPostTx(conn, postId, viewerId = authorId, ignoreBlocks = true)!!
    }

    override fun updatePostEnrichment(
        postId: String,
        inferredTags: List<String>,
        campusZone: String?,
    ) {
        inTransaction { conn ->
            val cleanTags = inferredTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val cleanZone = campusZone?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanZone != null) {
                conn.prepareStatement(
                    "UPDATE campus_posts SET inferred_tags_json = ?, campus_zone = ? WHERE id = ?",
                ).use { ps ->
                    ps.setString(1, json.encodeToString(cleanTags))
                    ps.setString(2, cleanZone)
                    ps.setString(3, postId)
                    ps.executeUpdate()
                }
            } else {
                conn.prepareStatement(
                    "UPDATE campus_posts SET inferred_tags_json = ? WHERE id = ?",
                ).use { ps ->
                    ps.setString(1, json.encodeToString(cleanTags))
                    ps.setString(2, postId)
                    ps.executeUpdate()
                }
            }
        }
    }

    override fun getPost(
        postId: String,
        viewerId: String,
    ): CampusPost? = withConnection { conn ->
        getPostTx(conn, postId, viewerId, ignoreBlocks = false)
    }

    private fun getPostTx(
        conn: Connection,
        postId: String,
        viewerId: String,
        ignoreBlocks: Boolean,
    ): CampusPost? {
        val blocked = if (ignoreBlocks) emptySet() else listBlockedIdsTx(conn, viewerId)
        val following = listFollowingIdsTx(conn, viewerId)
        conn.prepareStatement(
            """
            SELECT p.id, p.author_id, p.topic, p.content, p.anonymous, p.used_item_json,
                   p.media_json, p.inferred_tags_json, p.campus_zone, p.created_at,
                   pr.nickname, pr.avatar_label
            FROM campus_posts p
            LEFT JOIN campus_profiles pr ON pr.user_id = p.author_id
            WHERE p.id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return null
                val realAuthorId = rs.getString("author_id")
                if (realAuthorId in blocked) return null
                return readPost(conn, rs, viewerId, following)
            }
        }
    }

    override fun listPosts(
        viewerId: String,
        mode: FeedMode,
        topic: CampusTopic?,
        searchQuery: String?,
        cursor: String?,
        limit: Int,
    ): CursorPage<CampusPost> = withConnection { conn ->
        val safeLimit = limit.coerceIn(1, 100)
        val blocked = listBlockedIdsTx(conn, viewerId)
        val following = listFollowingIdsTx(conn, viewerId)
        val decodedCursor = FeedCursor.decode(cursor)
        val needle = searchQuery?.trim()?.lowercase().orEmpty()

        val sql = StringBuilder(
            """
            SELECT p.id, p.author_id, p.topic, p.content, p.anonymous, p.used_item_json,
                   p.media_json, p.inferred_tags_json, p.campus_zone, p.created_at,
                   pr.nickname, pr.avatar_label
            FROM campus_posts p
            LEFT JOIN campus_profiles pr ON pr.user_id = p.author_id
            WHERE 1 = 1
            """.trimIndent(),
        )
        val params = ArrayList<Any>()

        if (topic != null) {
            sql.append(" AND p.topic = ?")
            params.add(topic.name)
        }
        if (decodedCursor != null) {
            sql.append(" AND (p.created_at < ? OR (p.created_at = ? AND p.id < ?))")
            params.add(decodedCursor.createdAtEpochMillis)
            params.add(decodedCursor.createdAtEpochMillis)
            params.add(decodedCursor.id)
        }
        sql.append(" ORDER BY p.created_at DESC, p.id DESC")

        val matched = ArrayList<CampusPost>()
        conn.prepareStatement(sql.toString()).use { ps ->
            params.forEachIndexed { idx, value ->
                when (value) {
                    is String -> ps.setString(idx + 1, value)
                    is Long -> ps.setLong(idx + 1, value)
                }
            }
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val realAuthorId = rs.getString("author_id")
                    val anonymous = rs.getBoolean("anonymous")
                    if (realAuthorId in blocked) continue
                    if (mode == FeedMode.FOLLOWING) {
                        if (realAuthorId !in following) continue
                        if (anonymous && realAuthorId != viewerId) continue
                    }
                    val post = readPost(conn, rs, viewerId, following)
                    if (needle.isNotEmpty()) {
                        val matches = post.content.lowercase().contains(needle) ||
                            post.campusZone.orEmpty().lowercase().contains(needle) ||
                            post.usedItem?.title.orEmpty().lowercase().contains(needle) ||
                            post.usedItem?.pickupZone.orEmpty().lowercase().contains(needle) ||
                            post.inferredTags.any { it.lowercase().contains(needle) } ||
                            post.authorAlias.lowercase().contains(needle)
                        if (!matches) continue
                    }
                    matched.add(post)
                    if (matched.size > safeLimit) break
                }
            }
        }

        val hasMore = matched.size > safeLimit
        val pageItems = if (hasMore) matched.take(safeLimit) else matched
        val nextCursor = if (hasMore && pageItems.isNotEmpty()) {
            val last = pageItems.last()
            FeedCursor(last.createdAtEpochMillis, last.id).encode()
        } else {
            null
        }
        CursorPage(items = pageItems, nextCursor = nextCursor)
    }

    override fun findRecentPostsByTopic(
        topic: CampusTopic,
        excludePostId: String,
        limit: Int,
    ): List<CampusPost> = withConnection { conn ->
        val safeLimit = limit.coerceIn(1, 100)
        val result = ArrayList<CampusPost>()
        conn.prepareStatement(
            """
            SELECT p.id, p.author_id, p.topic, p.content, p.anonymous, p.used_item_json,
                   p.media_json, p.inferred_tags_json, p.campus_zone, p.created_at,
                   pr.nickname, pr.avatar_label
            FROM campus_posts p
            LEFT JOIN campus_profiles pr ON pr.user_id = p.author_id
            WHERE p.topic = ? AND p.id <> ?
            ORDER BY p.created_at DESC, p.id DESC
            LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, topic.name)
            ps.setString(2, excludePostId)
            ps.setInt(3, safeLimit)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    result.add(readPost(conn, rs, viewerId = "", following = emptySet()))
                }
            }
        }
        result
    }

    override fun deleteOwnPost(
        userId: String,
        postId: String,
    ): Boolean = inTransaction { conn ->
        val deleted = conn.prepareStatement(
            "DELETE FROM campus_posts WHERE id = ? AND author_id = ?",
        ).use { ps ->
            ps.setString(1, postId)
            ps.setString(2, userId)
            ps.executeUpdate()
        }
        deleted > 0
    }

    override fun toggleLike(
        userId: String,
        postId: String,
        now: Long,
    ): CampusPost? = inTransaction { conn ->
        val exists = conn.prepareStatement("SELECT 1 FROM campus_posts WHERE id = ?").use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { it.next() }
        }
        if (!exists) return@inTransaction null

        val removed = conn.prepareStatement(
            "DELETE FROM campus_post_likes WHERE post_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, postId)
            ps.setString(2, userId)
            ps.executeUpdate()
        }
        if (removed == 0) {
            conn.prepareStatement(
                "INSERT INTO campus_post_likes (post_id, user_id, created_at) VALUES (?, ?, ?)",
            ).use { ps ->
                ps.setString(1, postId)
                ps.setString(2, userId)
                ps.setLong(3, now)
                ps.executeUpdate()
            }
        }
        getPostTx(conn, postId, viewerId = userId, ignoreBlocks = true)
    }

    override fun addComment(
        userId: String,
        postId: String,
        request: CreateCampusCommentRequest,
        now: Long,
    ): CampusComment? = inTransaction { conn ->
        val exists = conn.prepareStatement("SELECT 1 FROM campus_posts WHERE id = ?").use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { it.next() }
        }
        if (!exists) return@inTransaction null

        val profile = getOrCreateProfileTx(conn, userId)
        val alias = if (request.anonymous) CampusStoreConstants.ANONYMOUS_ALIAS else profile.nickname
        val id = "cmt-${UUID.randomUUID().toString().replace("-", "").take(16)}"

        conn.prepareStatement(
            """
            INSERT INTO campus_comments (id, post_id, author_id, author_alias, anonymous, content, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, postId)
            ps.setString(3, userId)
            ps.setString(4, alias)
            ps.setBoolean(5, request.anonymous)
            ps.setString(6, request.content)
            ps.setLong(7, now)
            ps.executeUpdate()
        }

        CampusComment(
            id = id,
            postId = postId,
            authorId = userId,
            authorAlias = alias,
            anonymous = request.anonymous,
            content = request.content,
            createdAtEpochMillis = now,
        )
    }

    override fun listComments(
        postId: String,
        viewerId: String,
    ): List<CampusComment> = withConnection { conn ->
        val blocked = listBlockedIdsTx(conn, viewerId)
        val result = ArrayList<CampusComment>()
        conn.prepareStatement(
            """
            SELECT id, post_id, author_id, author_alias, anonymous, content, created_at
            FROM campus_comments
            WHERE post_id = ?
            ORDER BY created_at ASC, id ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val realAuthorId = rs.getString("author_id")
                    if (realAuthorId in blocked) continue
                    val anonymous = rs.getBoolean("anonymous")
                    val exposedAuthorId = if (anonymous && realAuthorId != viewerId) {
                        CampusStoreConstants.ANONYMOUS_AUTHOR_ID
                    } else {
                        realAuthorId
                    }
                    result.add(
                        CampusComment(
                            id = rs.getString("id"),
                            postId = rs.getString("post_id"),
                            authorId = exposedAuthorId,
                            authorAlias = rs.getString("author_alias"),
                            anonymous = anonymous,
                            content = rs.getString("content"),
                            createdAtEpochMillis = rs.getLong("created_at"),
                        ),
                    )
                }
            }
        }
        result
    }

    // -------------------------------------------------------------------------
    // Messages, Consent Requests & 20-Member Groups
    // -------------------------------------------------------------------------

    override fun listConversations(userId: String): List<ConversationSummary> = withConnection { conn ->
        val convIds = ArrayList<Pair<String, Long>>()
        conn.prepareStatement(
            """
            SELECT c.id, c.created_at
            FROM campus_conversations c
            INNER JOIN campus_conversation_members m ON m.conversation_id = c.id
            WHERE m.user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    convIds.add(rs.getString(1) to rs.getLong(2))
                }
            }
        }
        convIds
            .mapNotNull { (convId, createdAt) ->
                renderConversationTx(conn, convId, viewerId = userId)?.let { it to createdAt }
            }
            .sortedWith(
                compareByDescending<Pair<ConversationSummary, Long>> { it.first.lastMessageEpochMillis }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.id },
            )
            .map { it.first }
    }

    override fun openOrGetDirectConversation(
        userA: String,
        userB: String,
        now: Long,
    ): ConversationSummary = inTransaction { conn ->
        openOrGetDirectConversationTx(conn, userA, userB, now)
    }

    private fun openOrGetDirectConversationTx(
        conn: Connection,
        userA: String,
        userB: String,
        now: Long,
    ): ConversationSummary {
        val convId = directConversationId(userA, userB)
        renderConversationTx(conn, convId, viewerId = userA)?.let { return it }

        val profileA = getOrCreateProfileTx(conn, userA)
        val profileB = getOrCreateProfileTx(conn, userB)

        conn.prepareStatement(
            """
            INSERT INTO campus_conversations (id, kind, title, avatar_label, owner_id, max_members, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, convId)
            ps.setString(2, ConversationKind.DIRECT.name)
            ps.setString(3, profileB.nickname)
            ps.setString(4, profileB.avatarLabel)
            ps.setString(5, null)
            ps.setInt(6, 2)
            ps.setLong(7, now)
            ps.executeUpdate()
        }

        insertConversationMemberTx(conn, convId, profileA, isOwner = false, lastReadAt = now)
        if (userB != userA) {
            insertConversationMemberTx(conn, convId, profileB, isOwner = false, lastReadAt = now)
        }
        return renderConversationTx(conn, convId, viewerId = userA)!!
    }

    override fun createMessageRequest(
        senderId: String,
        payload: CreateMessageRequestPayload,
        now: Long,
    ): DirectMessageRequestItem = inTransaction { conn ->
        val senderProfile = getOrCreateProfileTx(conn, senderId)
        val id = "mreq-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val contextLabel = payload.contextLabel.trim().ifBlank { "来自广场动态" }
        val greeting = payload.greeting.trim()

        conn.prepareStatement(
            """
            INSERT INTO campus_message_requests (
                id, sender_id, recipient_id, sender_nickname, sender_avatar_label, context_label, greeting, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, senderId)
            ps.setString(3, payload.recipientUserId)
            ps.setString(4, senderProfile.nickname)
            ps.setString(5, senderProfile.avatarLabel)
            ps.setString(6, contextLabel)
            ps.setString(7, greeting)
            ps.setLong(8, now)
            ps.executeUpdate()
        }

        DirectMessageRequestItem(
            id = id,
            senderId = senderId,
            senderNickname = senderProfile.nickname,
            senderAvatarLabel = senderProfile.avatarLabel,
            contextLabel = contextLabel,
            greeting = greeting,
            createdAtEpochMillis = now,
        )
    }

    override fun listIncomingMessageRequests(userId: String): List<DirectMessageRequestItem> = withConnection { conn ->
        val blocked = listBlockedIdsTx(conn, userId)
        val result = ArrayList<DirectMessageRequestItem>()
        conn.prepareStatement(
            """
            SELECT id, sender_id, sender_nickname, sender_avatar_label, context_label, greeting, created_at
            FROM campus_message_requests
            WHERE recipient_id = ?
            ORDER BY created_at DESC, id DESC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val senderId = rs.getString("sender_id")
                    if (senderId in blocked) continue
                    result.add(
                        DirectMessageRequestItem(
                            id = rs.getString("id"),
                            senderId = senderId,
                            senderNickname = rs.getString("sender_nickname"),
                            senderAvatarLabel = rs.getString("sender_avatar_label"),
                            contextLabel = rs.getString("context_label"),
                            greeting = rs.getString("greeting"),
                            createdAtEpochMillis = rs.getLong("created_at"),
                        ),
                    )
                }
            }
        }
        result
    }

    override fun acceptMessageRequest(
        userId: String,
        requestId: String,
        now: Long,
    ): ConversationSummary? = inTransaction { conn ->
        val senderId = conn.prepareStatement(
            "SELECT sender_id FROM campus_message_requests WHERE id = ? AND recipient_id = ?",
        ).use { ps ->
            ps.setString(1, requestId)
            ps.setString(2, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        } ?: return@inTransaction null

        conn.prepareStatement("DELETE FROM campus_message_requests WHERE id = ?").use { ps ->
            ps.setString(1, requestId)
            ps.executeUpdate()
        }
        openOrGetDirectConversationTx(conn, userA = userId, userB = senderId, now = now)
    }

    override fun declineMessageRequest(
        userId: String,
        requestId: String,
    ): Boolean = inTransaction { conn ->
        val deleted = conn.prepareStatement(
            "DELETE FROM campus_message_requests WHERE id = ? AND recipient_id = ?",
        ).use { ps ->
            ps.setString(1, requestId)
            ps.setString(2, userId)
            ps.executeUpdate()
        }
        deleted > 0
    }

    override fun createGroup(
        ownerId: String,
        payload: CreateGroupPayload,
        now: Long,
        maxGroupMembers: Int,
    ): ConversationSummary = inTransaction { conn ->
        val memberIds = (listOf(ownerId) + payload.initialMemberIds).distinct()
        if (memberIds.size > maxGroupMembers) {
            throw IllegalStateException(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED)
        }
        val cleanTitle = payload.name.trim().ifBlank { "松江小群" }
        val convId = "grp-${UUID.randomUUID().toString().replace("-", "").take(16)}"

        conn.prepareStatement(
            """
            INSERT INTO campus_conversations (id, kind, title, avatar_label, owner_id, max_members, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, convId)
            ps.setString(2, ConversationKind.GROUP.name)
            ps.setString(3, cleanTitle)
            ps.setString(4, defaultAvatarFor(cleanTitle))
            ps.setString(5, ownerId)
            ps.setInt(6, maxGroupMembers)
            ps.setLong(7, now)
            ps.executeUpdate()
        }

        memberIds.forEach { memberId ->
            val profile = getOrCreateProfileTx(conn, memberId)
            insertConversationMemberTx(conn, convId, profile, isOwner = (memberId == ownerId), lastReadAt = now)
        }

        renderConversationTx(conn, convId, viewerId = ownerId)!!
    }

    override fun inviteToGroup(
        inviterId: String,
        conversationId: String,
        targetUserId: String,
        now: Long,
        maxGroupMembers: Int,
    ): ConversationSummary = inTransaction { conn ->
        val convMeta = conn.prepareStatement(
            "SELECT kind, max_members FROM campus_conversations WHERE id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    ConversationKind.valueOf(rs.getString("kind")) to rs.getInt("max_members")
                } else {
                    null
                }
            }
        } ?: throw IllegalStateException(CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND)

        if (convMeta.first != ConversationKind.GROUP) {
            throw IllegalStateException(CampusStoreConstants.ERR_NOT_A_GROUP)
        }

        val memberIds = LinkedHashSet<String>()
        conn.prepareStatement(
            "SELECT user_id FROM campus_conversation_members WHERE conversation_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs ->
                while (rs.next()) memberIds.add(rs.getString(1))
            }
        }

        if (inviterId !in memberIds) {
            throw IllegalStateException(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER)
        }
        if (targetUserId in memberIds) {
            return@inTransaction renderConversationTx(conn, conversationId, viewerId = inviterId)!!
        }

        val cap = minOf(convMeta.second, maxGroupMembers)
        if (memberIds.size >= cap) {
            throw IllegalStateException(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED)
        }

        val targetProfile = getOrCreateProfileTx(conn, targetUserId)
        insertConversationMemberTx(conn, conversationId, targetProfile, isOwner = false, lastReadAt = now)
        renderConversationTx(conn, conversationId, viewerId = inviterId)!!
    }

    override fun removeGroupMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
    ): Boolean = inTransaction { conn ->
        if (actorId == targetUserId) return@inTransaction false
        if (!isGroupOwnerTx(conn, conversationId, actorId)) return@inTransaction false
        val deleted = conn.prepareStatement(
            "DELETE FROM campus_conversation_members WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, targetUserId)
            ps.executeUpdate()
        }
        deleted > 0
    }

    override fun toggleMuteMember(
        actorId: String,
        conversationId: String,
        targetUserId: String,
        muted: Boolean,
    ): Boolean = inTransaction { conn ->
        if (actorId == targetUserId) return@inTransaction false
        if (!isGroupOwnerTx(conn, conversationId, actorId)) return@inTransaction false
        val updated = conn.prepareStatement(
            "UPDATE campus_conversation_members SET muted = ? WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setBoolean(1, muted)
            ps.setString(2, conversationId)
            ps.setString(3, targetUserId)
            ps.executeUpdate()
        }
        updated > 0
    }

    override fun leaveGroup(
        userId: String,
        conversationId: String,
    ): Boolean = inTransaction { conn ->
        val kind = conn.prepareStatement(
            "SELECT kind FROM campus_conversations WHERE id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs -> if (rs.next()) ConversationKind.valueOf(rs.getString(1)) else null }
        } ?: return@inTransaction false
        if (kind != ConversationKind.GROUP) return@inTransaction false

        val wasOwner = conn.prepareStatement(
            "SELECT is_owner FROM campus_conversation_members WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getBoolean(1) else null }
        } ?: return@inTransaction false

        conn.prepareStatement(
            "DELETE FROM campus_conversation_members WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, userId)
            ps.executeUpdate()
        }

        if (wasOwner) {
            val nextOwnerId = conn.prepareStatement(
                "SELECT user_id FROM campus_conversation_members WHERE conversation_id = ? ORDER BY user_id ASC LIMIT 1",
            ).use { ps ->
                ps.setString(1, conversationId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
            if (nextOwnerId != null) {
                conn.prepareStatement(
                    "UPDATE campus_conversation_members SET is_owner = TRUE WHERE conversation_id = ? AND user_id = ?",
                ).use { ps ->
                    ps.setString(1, conversationId)
                    ps.setString(2, nextOwnerId)
                    ps.executeUpdate()
                }
                conn.prepareStatement(
                    "UPDATE campus_conversations SET owner_id = ? WHERE id = ?",
                ).use { ps ->
                    ps.setString(1, nextOwnerId)
                    ps.setString(2, conversationId)
                    ps.executeUpdate()
                }
            }
        }
        true
    }

    override fun appendChatMessage(
        senderId: String,
        conversationId: String,
        payload: SendChatPayload,
        now: Long,
    ): Pair<CampusChatMessage, Boolean> = inTransaction { conn ->
        val convExists = conn.prepareStatement("SELECT 1 FROM campus_conversations WHERE id = ?").use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { it.next() }
        }
        if (!convExists) {
            throw IllegalStateException(CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND)
        }

        val memberRow = conn.prepareStatement(
            "SELECT nickname, avatar_label, muted FROM campus_conversation_members WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, senderId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    Triple(rs.getString("nickname"), rs.getString("avatar_label"), rs.getBoolean("muted"))
                } else {
                    null
                }
            }
        } ?: throw IllegalStateException(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER)

        if (memberRow.third) {
            throw IllegalStateException(CampusStoreConstants.ERR_MEMBER_MUTED)
        }

        // Check (conversation_id, client_message_id) idempotency
        conn.prepareStatement(
            """
            SELECT id, conversation_id, client_message_id, sender_id, sender_nickname, content, media_json, created_at
            FROM campus_chat_messages
            WHERE conversation_id = ? AND client_message_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, payload.clientMessageId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    return@inTransaction readChatMessage(rs) to false
                }
            }
        }

        val profile = getOrCreateProfileTx(conn, senderId, defaultNickname = memberRow.first, defaultAvatar = memberRow.second)
        val msgId = "msg-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val mediaJson = json.encodeToString(payload.media)

        conn.prepareStatement(
            """
            INSERT INTO campus_chat_messages (
                id, conversation_id, client_message_id, sender_id, sender_nickname, content, media_json, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, msgId)
            ps.setString(2, conversationId)
            ps.setString(3, payload.clientMessageId)
            ps.setString(4, senderId)
            ps.setString(5, profile.nickname)
            ps.setString(6, payload.content)
            ps.setString(7, mediaJson)
            ps.setLong(8, now)
            ps.executeUpdate()
        }

        conn.prepareStatement(
            """
            UPDATE campus_conversation_members
            SET last_read_at = CASE WHEN ? > last_read_at THEN ? ELSE last_read_at END
            WHERE conversation_id = ? AND user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setLong(1, now)
            ps.setLong(2, now)
            ps.setString(3, conversationId)
            ps.setString(4, senderId)
            ps.executeUpdate()
        }

        CampusChatMessage(
            id = msgId,
            conversationId = conversationId,
            clientMessageId = payload.clientMessageId,
            senderId = senderId,
            senderNickname = profile.nickname,
            content = payload.content,
            media = payload.media,
            createdAtEpochMillis = now,
            deliveryState = DeliveryState.DELIVERED,
        ) to true
    }

    override fun listChatMessages(
        userId: String,
        conversationId: String,
        limit: Int,
    ): List<CampusChatMessage> = withConnection { conn ->
        val isMember = conn.prepareStatement(
            "SELECT 1 FROM campus_conversation_members WHERE conversation_id = ? AND user_id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, userId)
            ps.executeQuery().use { it.next() }
        }
        if (!isMember) return@withConnection emptyList()

        val safeLimit = limit.coerceIn(1, 200)
        val descending = ArrayList<CampusChatMessage>()
        conn.prepareStatement(
            """
            SELECT id, conversation_id, client_message_id, sender_id, sender_nickname, content, media_json, created_at
            FROM campus_chat_messages
            WHERE conversation_id = ?
            ORDER BY created_at DESC, id DESC
            LIMIT ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setInt(2, safeLimit)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    descending.add(readChatMessage(rs))
                }
            }
        }
        descending.reversed()
    }

    override fun markConversationRead(
        userId: String,
        conversationId: String,
        now: Long,
    ) {
        inTransaction { conn ->
            conn.prepareStatement(
                """
                UPDATE campus_conversation_members
                SET last_read_at = CASE WHEN ? > last_read_at THEN ? ELSE last_read_at END
                WHERE conversation_id = ? AND user_id = ?
                """.trimIndent(),
            ).use { ps ->
                ps.setLong(1, now)
                ps.setLong(2, now)
                ps.setString(3, conversationId)
                ps.setString(4, userId)
                ps.executeUpdate()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Reminders & Safety
    // -------------------------------------------------------------------------

    override fun createReminder(
        recipientUserId: String,
        kind: ReminderKind,
        title: String,
        body: String,
        pinned: Boolean,
        target: ReminderTarget,
        now: Long,
    ): CampusReminder = inTransaction { conn ->
        createReminderTx(conn, recipientUserId, kind, title, body, pinned, target, now)
    }

    private fun createReminderTx(
        conn: Connection,
        recipientUserId: String,
        kind: ReminderKind,
        title: String,
        body: String,
        pinned: Boolean,
        target: ReminderTarget,
        now: Long,
    ): CampusReminder {
        val id = "rem-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val targetJson = json.encodeToString(ReminderTarget.serializer(), target)
        conn.prepareStatement(
            """
            INSERT INTO campus_reminders (
                id, recipient_user_id, kind, title, body, pinned, is_read, target_json, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, recipientUserId)
            ps.setString(3, kind.name)
            ps.setString(4, title)
            ps.setString(5, body)
            ps.setBoolean(6, pinned)
            ps.setBoolean(7, false)
            ps.setString(8, targetJson)
            ps.setLong(9, now)
            ps.executeUpdate()
        }
        return CampusReminder(
            id = id,
            kind = kind,
            title = title,
            body = body,
            pinned = pinned,
            read = false,
            target = target,
            createdAtEpochMillis = now,
        )
    }

    override fun broadcastAnnouncement(
        payload: CreateAnnouncementPayload,
        recipientIds: Collection<String>,
        now: Long,
    ): List<CampusReminder> = inTransaction { conn ->
        val target = payload.targetPostId?.takeIf { it.isNotBlank() }?.let { ReminderTarget.PostDetail(it) }
            ?: ReminderTarget.None
        recipientIds.distinct().map { recipientId ->
            createReminderTx(
                conn = conn,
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

    override fun listReminders(
        userId: String,
        kind: ReminderKind?,
    ): List<CampusReminder> = withConnection { conn ->
        val sql = if (kind != null) {
            """
            SELECT id, kind, title, body, pinned, is_read, target_json, created_at
            FROM campus_reminders
            WHERE recipient_user_id = ? AND kind = ?
            ORDER BY pinned DESC, created_at DESC, id DESC
            """.trimIndent()
        } else {
            """
            SELECT id, kind, title, body, pinned, is_read, target_json, created_at
            FROM campus_reminders
            WHERE recipient_user_id = ?
            ORDER BY pinned DESC, created_at DESC, id DESC
            """.trimIndent()
        }
        val result = ArrayList<CampusReminder>()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, userId)
            if (kind != null) {
                ps.setString(2, kind.name)
            }
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    result.add(
                        CampusReminder(
                            id = rs.getString("id"),
                            kind = ReminderKind.valueOf(rs.getString("kind")),
                            title = rs.getString("title"),
                            body = rs.getString("body"),
                            pinned = rs.getBoolean("pinned"),
                            read = rs.getBoolean("is_read"),
                            target = json.decodeFromString(ReminderTarget.serializer(), rs.getString("target_json")),
                            createdAtEpochMillis = rs.getLong("created_at"),
                        ),
                    )
                }
            }
        }
        result
    }

    override fun unreadReminderCount(userId: String): Int = withConnection { conn ->
        conn.prepareStatement(
            "SELECT COUNT(*) FROM campus_reminders WHERE recipient_user_id = ? AND is_read = FALSE",
        ).use { ps ->
            ps.setString(1, userId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
    }

    override fun markReminderRead(
        userId: String,
        reminderId: String,
    ) {
        inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE campus_reminders SET is_read = TRUE WHERE id = ? AND recipient_user_id = ?",
            ).use { ps ->
                ps.setString(1, reminderId)
                ps.setString(2, userId)
                ps.executeUpdate()
            }
        }
    }

    override fun markAllRemindersRead(userId: String) {
        inTransaction { conn ->
            conn.prepareStatement(
                "UPDATE campus_reminders SET is_read = TRUE WHERE recipient_user_id = ?",
            ).use { ps ->
                ps.setString(1, userId)
                ps.executeUpdate()
            }
        }
    }

    override fun createSafetyReport(
        reporterId: String,
        request: CreateSafetyReportRequest,
        status: String,
        triageSummary: String,
        now: Long,
    ): SafetyReportReceipt = inTransaction { conn ->
        val id = "rep-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        conn.prepareStatement(
            """
            INSERT INTO campus_safety_reports (
                id, reporter_id, target_kind, target_id, reason, note, status, triage_summary, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, reporterId)
            ps.setString(3, request.targetKind.name)
            ps.setString(4, request.targetId)
            ps.setString(5, request.reason.name)
            ps.setString(6, request.note)
            ps.setString(7, status)
            ps.setString(8, triageSummary)
            ps.setLong(9, now)
            ps.executeUpdate()
        }
        SafetyReportReceipt(
            reportId = id,
            status = status,
            triageSummary = triageSummary,
        )
    }

    override fun updateSafetyReportTriage(
        reportId: String,
        status: String,
        triageSummary: String,
    ): SafetyReportReceipt? = inTransaction { conn ->
        val updated = conn.prepareStatement(
            "UPDATE campus_safety_reports SET status = ?, triage_summary = ? WHERE id = ?",
        ).use { ps ->
            ps.setString(1, status)
            ps.setString(2, triageSummary)
            ps.setString(3, reportId)
            ps.executeUpdate()
        }
        if (updated > 0) {
            SafetyReportReceipt(
                reportId = reportId,
                status = status,
                triageSummary = triageSummary,
            )
        } else {
            null
        }
    }

    override fun getSafetyReport(reportId: String): SafetyReportReceipt? = withConnection { conn ->
        conn.prepareStatement(
            "SELECT id, status, triage_summary FROM campus_safety_reports WHERE id = ?",
        ).use { ps ->
            ps.setString(1, reportId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    SafetyReportReceipt(
                        reportId = rs.getString("id"),
                        status = rs.getString("status"),
                        triageSummary = rs.getString("triage_summary"),
                    )
                } else {
                    null
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private fun readProfile(rs: ResultSet): CampusProfile =
        CampusProfile(
            userId = rs.getString("user_id"),
            nickname = rs.getString("nickname"),
            avatarLabel = rs.getString("avatar_label"),
            interests = json.decodeFromString(rs.getString("interests_json")),
            anonymousByDefault = rs.getBoolean("anonymous_by_default"),
        )

    private fun readPost(
        conn: Connection,
        rs: ResultSet,
        viewerId: String,
        following: Set<String>,
    ): CampusPost {
        val postId = rs.getString("id")
        val realAuthorId = rs.getString("author_id")
        val anonymous = rs.getBoolean("anonymous")
        val isOwner = realAuthorId == viewerId

        val profileNickname = rs.getString("nickname") ?: "松江同学"
        val profileAvatar = rs.getString("avatar_label") ?: defaultAvatarFor(profileNickname)

        val exposedAuthorId = if (anonymous && !isOwner) CampusStoreConstants.ANONYMOUS_AUTHOR_ID else realAuthorId
        val authorAlias = if (anonymous) CampusStoreConstants.ANONYMOUS_ALIAS else profileNickname
        val authorAvatar = if (anonymous) CampusStoreConstants.ANONYMOUS_AVATAR_LABEL else profileAvatar
        val followingAuthor = if (anonymous && !isOwner) false else (realAuthorId in following)

        val usedItemRaw = rs.getString("used_item_json")
        val usedItem = usedItemRaw?.takeIf { it.isNotBlank() }?.let { json.decodeFromString<UsedItemSpec>(it) }
        val media = json.decodeFromString<List<MediaDescriptor>>(rs.getString("media_json"))
        val inferredTags = json.decodeFromString<List<String>>(rs.getString("inferred_tags_json"))

        val likeCount = conn.prepareStatement("SELECT COUNT(*) FROM campus_post_likes WHERE post_id = ?").use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { countRs -> if (countRs.next()) countRs.getInt(1) else 0 }
        }
        val likedByViewer = if (viewerId.isBlank()) {
            false
        } else {
            conn.prepareStatement("SELECT 1 FROM campus_post_likes WHERE post_id = ? AND user_id = ?").use { ps ->
                ps.setString(1, postId)
                ps.setString(2, viewerId)
                ps.executeQuery().use { it.next() }
            }
        }
        val commentCount = conn.prepareStatement("SELECT COUNT(*) FROM campus_comments WHERE post_id = ?").use { ps ->
            ps.setString(1, postId)
            ps.executeQuery().use { countRs -> if (countRs.next()) countRs.getInt(1) else 0 }
        }

        return CampusPost(
            id = postId,
            authorId = exposedAuthorId,
            authorAlias = authorAlias,
            authorAvatarLabel = authorAvatar,
            anonymous = anonymous,
            followingAuthor = followingAuthor,
            topic = CampusTopic.valueOf(rs.getString("topic")),
            content = rs.getString("content"),
            usedItem = usedItem,
            media = media,
            inferredTags = inferredTags,
            campusZone = rs.getString("campus_zone"),
            likeCount = likeCount,
            commentCount = commentCount,
            likedByViewer = likedByViewer,
            createdAtEpochMillis = rs.getLong("created_at"),
        )
    }

    private fun readChatMessage(rs: ResultSet): CampusChatMessage =
        CampusChatMessage(
            id = rs.getString("id"),
            conversationId = rs.getString("conversation_id"),
            clientMessageId = rs.getString("client_message_id"),
            senderId = rs.getString("sender_id"),
            senderNickname = rs.getString("sender_nickname"),
            content = rs.getString("content"),
            media = json.decodeFromString(rs.getString("media_json")),
            createdAtEpochMillis = rs.getLong("created_at"),
            deliveryState = DeliveryState.DELIVERED,
        )

    private fun insertConversationMemberTx(
        conn: Connection,
        conversationId: String,
        profile: CampusProfile,
        isOwner: Boolean,
        lastReadAt: Long,
    ) {
        conn.prepareStatement(
            """
            INSERT INTO campus_conversation_members (
                conversation_id, user_id, nickname, avatar_label, is_owner, muted, last_read_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, profile.userId)
            ps.setString(3, profile.nickname)
            ps.setString(4, profile.avatarLabel)
            ps.setBoolean(5, isOwner)
            ps.setBoolean(6, false)
            ps.setLong(7, lastReadAt)
            ps.executeUpdate()
        }
    }

    private fun isGroupOwnerTx(
        conn: Connection,
        conversationId: String,
        userId: String,
    ): Boolean {
        conn.prepareStatement(
            """
            SELECT c.kind, m.is_owner
            FROM campus_conversations c
            INNER JOIN campus_conversation_members m ON m.conversation_id = c.id
            WHERE c.id = ? AND m.user_id = ?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.setString(2, userId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return false
                return ConversationKind.valueOf(rs.getString("kind")) == ConversationKind.GROUP &&
                    rs.getBoolean("is_owner")
            }
        }
    }

    private fun renderConversationTx(
        conn: Connection,
        conversationId: String,
        viewerId: String,
    ): ConversationSummary? {
        val convRow = conn.prepareStatement(
            "SELECT id, kind, title, avatar_label, max_members FROM campus_conversations WHERE id = ?",
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    Triple(
                        ConversationKind.valueOf(rs.getString("kind")),
                        rs.getString("title") to rs.getString("avatar_label"),
                        rs.getInt("max_members"),
                    )
                } else {
                    null
                }
            }
        } ?: return null

        val members = ArrayList<GroupMemberInfo>()
        var viewerLastReadAt: Long? = null
        conn.prepareStatement(
            """
            SELECT m.user_id,
                   COALESCE(p.nickname, m.nickname) AS nickname,
                   COALESCE(p.avatar_label, m.avatar_label) AS avatar_label,
                   m.is_owner, m.muted, m.last_read_at
            FROM campus_conversation_members m
            LEFT JOIN campus_profiles p ON p.user_id = m.user_id
            WHERE m.conversation_id = ?
            ORDER BY m.is_owner DESC, m.user_id ASC
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val uid = rs.getString("user_id")
                    if (uid == viewerId) {
                        viewerLastReadAt = rs.getLong("last_read_at")
                    }
                    members.add(
                        GroupMemberInfo(
                            userId = uid,
                            nickname = rs.getString("nickname"),
                            avatarLabel = rs.getString("avatar_label"),
                            isOwner = rs.getBoolean("is_owner"),
                            muted = rs.getBoolean("muted"),
                        ),
                    )
                }
            }
        }

        val latest = conn.prepareStatement(
            """
            SELECT content, media_json, created_at
            FROM campus_chat_messages
            WHERE conversation_id = ?
            ORDER BY created_at DESC, id DESC
            LIMIT 1
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, conversationId)
            ps.executeQuery().use { rs ->
                if (rs.next()) {
                    val content = rs.getString("content")
                    val media = json.decodeFromString<List<MediaDescriptor>>(rs.getString("media_json"))
                    val preview = when {
                        content.isNotBlank() -> content
                        media.isNotEmpty() -> "[媒体消息]"
                        else -> ""
                    }
                    preview to rs.getLong("created_at")
                } else {
                    "" to 0L
                }
            }
        }

        val unreadCount = if (viewerLastReadAt == null) {
            0
        } else {
            conn.prepareStatement(
                """
                SELECT COUNT(*)
                FROM campus_chat_messages
                WHERE conversation_id = ? AND created_at > ? AND sender_id <> ?
                """.trimIndent(),
            ).use { ps ->
                ps.setString(1, conversationId)
                ps.setLong(2, viewerLastReadAt!!)
                ps.setString(3, viewerId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        }

        return if (convRow.first == ConversationKind.DIRECT) {
            val peer = members.firstOrNull { it.userId != viewerId } ?: members.firstOrNull()
            ConversationSummary(
                id = conversationId,
                kind = ConversationKind.DIRECT,
                title = peer?.nickname ?: convRow.second.first,
                avatarLabel = peer?.avatarLabel ?: convRow.second.second,
                peerUserId = peer?.userId,
                memberCount = members.size,
                maxMembers = convRow.third,
                lastPreview = latest.first,
                lastMessageEpochMillis = latest.second,
                unreadCount = unreadCount,
                members = members,
            )
        } else {
            ConversationSummary(
                id = conversationId,
                kind = ConversationKind.GROUP,
                title = convRow.second.first,
                avatarLabel = convRow.second.second,
                peerUserId = null,
                memberCount = members.size,
                maxMembers = convRow.third,
                lastPreview = latest.first,
                lastMessageEpochMillis = latest.second,
                unreadCount = unreadCount,
                members = members,
            )
        }
    }
}
