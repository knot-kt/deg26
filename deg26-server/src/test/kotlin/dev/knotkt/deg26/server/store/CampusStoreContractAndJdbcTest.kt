package dev.knotkt.deg26.server.store

import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.contracts.UsedItemStatus
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

abstract class CampusStoreContractTestBase {

    protected abstract fun createStore(): CampusStore

    @Test
    fun seedWorldIsRichAndIdempotent() {
        val store = createStore()
        val now = 1_750_000_000_000L

        seedInitialCampusWorld(store, now = now)
        seedInitialCampusWorld(store, now = now + 5_000L) // second call must be a no-op

        val captain = store.getOrCreateProfile(CampusSeedUsers.CAPTAIN_ID)
        assertEquals("松江夜航船", captain.nickname)

        val feed = store.listPosts(viewerId = CampusSeedUsers.CAPTAIN_ID, limit = 20)
        assertEquals(4, feed.items.size)
        assertTrue(feed.items.any { it.topic == CampusTopic.LOST_AND_FOUND && it.content.contains("小猫贴纸") })
        assertTrue(feed.items.any { it.topic == CampusTopic.USED_ITEM && it.usedItem?.priceYuan == 165 })
        assertTrue(feed.items.any { it.topic == CampusTopic.RANT && it.anonymous })
        assertTrue(feed.items.any { it.topic == CampusTopic.EVENT && it.campusZone == "松江体育馆" })

        val requests = store.listIncomingMessageRequests(CampusSeedUsers.CAPTAIN_ID)
        assertEquals(2, requests.size)

        val convs = store.listConversations(CampusSeedUsers.CAPTAIN_ID)
        assertEquals(2, convs.size)
        assertTrue(convs.any { it.kind == ConversationKind.GROUP && it.title == "周三晚松江羽球养生局" })
        assertTrue(convs.any { it.kind == ConversationKind.DIRECT && it.peerUserId == CampusSeedUsers.COMPILER_ID })

        val reminders = store.listReminders(CampusSeedUsers.CAPTAIN_ID)
        assertEquals(2, reminders.size)
        assertTrue(reminders.first().pinned)
        assertEquals(ReminderKind.SYSTEM_ANNOUNCEMENT, reminders.first().kind)
    }

    @Test
    fun profileUpdateAndSearchRespectsBlocks() {
        val store = createStore()
        store.getOrCreateProfile("u-alice", "爱丽丝", "爱")
        store.updateProfile(
            "u-bob",
            UpdateCampusProfileRequest(
                nickname = "松江摄影师",
                interests = listOf("胶片", "羽毛球"),
                anonymousByDefault = true,
            ),
        )
        store.updateProfile(
            "u-charlie",
            UpdateCampusProfileRequest(
                nickname = "二食堂评测官",
                interests = listOf("美食", "胶片"),
                anonymousByDefault = false,
            ),
        )

        val byInterest = store.searchProfiles(query = "胶片", viewerId = "u-alice")
        assertEquals(setOf("u-bob", "u-charlie"), byInterest.map { it.userId }.toSet())

        store.blockUser("u-alice", "u-bob")
        val afterBlock = store.searchProfiles(query = "胶片", viewerId = "u-alice")
        assertEquals(listOf("u-charlie"), afterBlock.map { it.userId })
    }

    @Test
    fun pseudonymousAuthorMaskingOnAnonymousPostsAndComments() {
        val store = createStore()
        store.getOrCreateProfile("u-secret", "真实昵称", "真")
        store.getOrCreateProfile("u-viewer", "路人甲", "路")

        val created = store.createPost(
            authorId = "u-secret",
            request = CreateCampusPostRequest(
                clientMutationId = "anon-post-1",
                topic = CampusTopic.RANT,
                content = "匿名的期末周吐槽",
                anonymous = true,
            ),
            now = 1_000L,
        )

        // Author sees their own real authorId so they can manage/delete it
        assertEquals("u-secret", created.authorId)
        assertTrue(created.anonymous)

        // Another viewer sees masked "anonymous" authorId
        val seenByOther = store.getPost(created.id, viewerId = "u-viewer")
        assertNotNull(seenByOther)
        assertEquals(CampusStoreConstants.ANONYMOUS_AUTHOR_ID, seenByOther.authorId)
        assertEquals(CampusStoreConstants.ANONYMOUS_ALIAS, seenByOther.authorAlias)

        val feedItem = store.listPosts(viewerId = "u-viewer").items.single()
        assertEquals(CampusStoreConstants.ANONYMOUS_AUTHOR_ID, feedItem.authorId)

        // Anonymous comment masking
        val cmt = store.addComment(
            userId = "u-secret",
            postId = created.id,
            request = CreateCampusCommentRequest(content = "匿名补充一条", anonymous = true),
            now = 2_000L,
        )
        assertNotNull(cmt)
        assertEquals("u-secret", cmt.authorId)

        val commentsForOther = store.listComments(created.id, viewerId = "u-viewer")
        assertEquals(1, commentsForOther.size)
        assertEquals(CampusStoreConstants.ANONYMOUS_AUTHOR_ID, commentsForOther.single().authorId)
        assertEquals(CampusStoreConstants.ANONYMOUS_ALIAS, commentsForOther.single().authorAlias)
    }

    @Test
    fun cursorPaginationReturnsNonOverlappingOrderedPages() {
        val store = createStore()
        store.getOrCreateProfile("u-writer", "发帖达人", "发")

        val timestamps = listOf(100L, 200L, 200L, 300L, 400L, 500L, 600L)
        timestamps.forEachIndexed { idx, ts ->
            store.createPost(
                authorId = "u-writer",
                request = CreateCampusPostRequest(
                    clientMutationId = "page-mut-$idx",
                    topic = CampusTopic.STUDY,
                    content = "学习打卡 #$idx",
                ),
                now = ts,
            )
        }

        val collectedIds = ArrayList<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = store.listPosts(viewerId = "u-writer", mode = FeedMode.LATEST, cursor = cursor, limit = 3)
            collectedIds.addAll(page.items.map { it.id })
            cursor = page.nextCursor
            pages++
        } while (cursor != null)

        assertEquals(3, pages)
        assertEquals(7, collectedIds.size)
        assertEquals(7, collectedIds.toSet().size)
    }

    @Test
    fun topicSearchAndFollowingFiltersWorkAccurately() {
        val store = createStore()
        store.getOrCreateProfile("u-viewer", "观察者", "观")
        store.getOrCreateProfile("u-friend", "好友", "好")
        store.getOrCreateProfile("u-stranger", "陌生人", "陌")
        store.toggleFollow("u-viewer", "u-friend")

        val friendPost = store.createPost(
            authorId = "u-friend",
            request = CreateCampusPostRequest(
                clientMutationId = "f-1",
                topic = CampusTopic.USED_ITEM,
                content = "出二手显示器",
                usedItem = UsedItemSpec(
                    title = "Dell 27寸 4K 显示器",
                    priceYuan = 900,
                    condition = "九成新",
                    pickupZone = "松江三期",
                    status = UsedItemStatus.ON_SALE,
                ),
            ),
            now = 1_000L,
        )
        store.updatePostEnrichment(friendPost.id, inferredTags = listOf("数码", "护眼"), campusZone = "松江三期")

        // Friend's anonymous post should not leak identity in FOLLOWING feed
        store.createPost(
            authorId = "u-friend",
            request = CreateCampusPostRequest(
                clientMutationId = "f-anon",
                topic = CampusTopic.RANT,
                content = "好友的匿名吐槽",
                anonymous = true,
            ),
            now = 2_000L,
        )

        store.createPost(
            authorId = "u-stranger",
            request = CreateCampusPostRequest(
                clientMutationId = "s-1",
                topic = CampusTopic.HELP,
                content = "求助高数题",
            ),
            now = 3_000L,
        )

        val followingFeed = store.listPosts(viewerId = "u-viewer", mode = FeedMode.FOLLOWING)
        assertEquals(listOf(friendPost.id), followingFeed.items.map { it.id })
        assertTrue(followingFeed.items.single().followingAuthor)

        val topicFeed = store.listPosts(viewerId = "u-viewer", topic = CampusTopic.HELP)
        assertEquals(1, topicFeed.items.size)
        assertEquals("求助高数题", topicFeed.items.single().content)

        val searchByTag = store.listPosts(viewerId = "u-viewer", searchQuery = "护眼")
        assertEquals(listOf(friendPost.id), searchByTag.items.map { it.id })

        val searchByUsedTitle = store.listPosts(viewerId = "u-viewer", searchQuery = "dell")
        assertEquals(listOf(friendPost.id), searchByUsedTitle.items.map { it.id })
    }

    @Test
    fun blockingUserHidesPostsCommentsAndMessageRequests() {
        val store = createStore()
        store.getOrCreateProfile("u-me", "我", "我")
        store.getOrCreateProfile("u-noisy", "刷屏号", "刷")

        val myPost = store.createPost(
            authorId = "u-me",
            request = CreateCampusPostRequest(clientMutationId = "m1", topic = CampusTopic.STUDY, content = "自习组队"),
            now = 1_000L,
        )
        val noisyPost = store.createPost(
            authorId = "u-noisy",
            request = CreateCampusPostRequest(clientMutationId = "n1", topic = CampusTopic.RANT, content = "刷屏内容"),
            now = 2_000L,
        )
        store.addComment("u-noisy", myPost.id, CreateCampusCommentRequest("刷屏评论"), now = 2_500L)
        store.createMessageRequest(
            senderId = "u-noisy",
            payload = CreateMessageRequestPayload(recipientUserId = "u-me", greeting = "加个好友吗"),
            now = 3_000L,
        )

        store.blockUser("u-me", "u-noisy")

        assertNull(store.getPost(noisyPost.id, viewerId = "u-me"))
        assertEquals(listOf(myPost.id), store.listPosts(viewerId = "u-me").items.map { it.id })
        assertTrue(store.listComments(myPost.id, viewerId = "u-me").isEmpty())
        assertTrue(store.listIncomingMessageRequests("u-me").isEmpty())

        store.unblockUser("u-me", "u-noisy")
        assertNotNull(store.getPost(noisyPost.id, viewerId = "u-me"))
        assertEquals(1, store.listComments(myPost.id, viewerId = "u-me").size)
        assertEquals(1, store.listIncomingMessageRequests("u-me").size)
    }

    @Test
    fun createPostIsIdempotentOnClientMutationId() {
        val store = createStore()
        val req = CreateCampusPostRequest(
            clientMutationId = "same-mutation-id-001",
            topic = CampusTopic.LOST_AND_FOUND,
            content = "捡到校园卡一张",
        )
        val first = store.createPost("u-finder", req, now = 1_000L)
        val second = store.createPost("u-finder", req, now = 2_000L)

        assertEquals(first.id, second.id)
        assertEquals(1, store.listPosts("u-finder").items.size)
    }

    @Test
    fun likeAndCommentCountersAndDeleteOwnPost() {
        val store = createStore()
        val post = store.createPost(
            authorId = "u-owner",
            request = CreateCampusPostRequest(clientMutationId = "p-1", topic = CampusTopic.STUDY, content = "分享笔记"),
            now = 1_000L,
        )

        val liked = store.toggleLike("u-fan", post.id, now = 1_100L)
        assertNotNull(liked)
        assertEquals(1, liked.likeCount)
        assertTrue(liked.likedByViewer)

        val unliked = store.toggleLike("u-fan", post.id, now = 1_200L)
        assertNotNull(unliked)
        assertEquals(0, unliked.likeCount)
        assertFalse(unliked.likedByViewer)

        assertNotNull(store.addComment("u-fan", post.id, CreateCampusCommentRequest("感谢分享！"), now = 1_300L))
        val refreshed = store.getPost(post.id, viewerId = "u-owner")
        assertNotNull(refreshed)
        assertEquals(1, refreshed.commentCount)

        // Non-owner cannot delete
        assertFalse(store.deleteOwnPost("u-fan", post.id))
        assertNotNull(store.getPost(post.id, viewerId = "u-owner"))

        // Owner can delete
        assertTrue(store.deleteOwnPost("u-owner", post.id))
        assertNull(store.getPost(post.id, viewerId = "u-owner"))
    }

    @Test
    fun findRecentPostsByTopicExcludesSelfAndRespectsLimit() {
        val store = createStore()
        val p1 = store.createPost(
            "u-1",
            CreateCampusPostRequest("m1", CampusTopic.LOST_AND_FOUND, "丢了钥匙"),
            now = 1_000L,
        )
        val p2 = store.createPost(
            "u-2",
            CreateCampusPostRequest("m2", CampusTopic.LOST_AND_FOUND, "捡到钥匙"),
            now = 2_000L,
        )
        val p3 = store.createPost(
            "u-3",
            CreateCampusPostRequest("m3", CampusTopic.LOST_AND_FOUND, "丢了雨伞"),
            now = 3_000L,
        )

        val candidates = store.findRecentPostsByTopic(CampusTopic.LOST_AND_FOUND, excludePostId = p3.id, limit = 1)
        assertEquals(listOf(p2.id), candidates.map { it.id })

        val allOther = store.findRecentPostsByTopic(CampusTopic.LOST_AND_FOUND, excludePostId = p3.id, limit = 10)
        assertEquals(listOf(p2.id, p1.id), allOther.map { it.id })
    }

    @Test
    fun consentFirstMessageRequestAcceptAndDeclineFlow() {
        val store = createStore()
        store.getOrCreateProfile("u-alice", "爱丽丝", "爱")
        store.getOrCreateProfile("u-bob", "鲍勃", "鲍")
        store.getOrCreateProfile("u-carol", "卡罗尔", "卡")

        val reqToDecline = store.createMessageRequest(
            senderId = "u-bob",
            payload = CreateMessageRequestPayload(
                recipientUserId = "u-alice",
                contextLabel = "来自闲置",
                greeting = "可以便宜点吗",
            ),
            now = 1_000L,
        )
        val reqToAccept = store.createMessageRequest(
            senderId = "u-carol",
            payload = CreateMessageRequestPayload(
                recipientUserId = "u-alice",
                contextLabel = "来自失物",
                greeting = "我捡到你的耳机了！",
            ),
            now = 2_000L,
        )

        assertEquals(2, store.listIncomingMessageRequests("u-alice").size)

        // Decline removes request and creates no conversation
        assertTrue(store.declineMessageRequest("u-alice", reqToDecline.id))
        assertEquals(1, store.listIncomingMessageRequests("u-alice").size)
        assertTrue(store.listConversations("u-alice").isEmpty())

        // Accept removes request and opens direct conversation
        val conv = store.acceptMessageRequest("u-alice", reqToAccept.id, now = 3_000L)
        assertNotNull(conv)
        assertEquals(ConversationKind.DIRECT, conv.kind)
        assertEquals("u-carol", conv.peerUserId)
        assertTrue(store.listIncomingMessageRequests("u-alice").isEmpty())
        assertEquals(1, store.listConversations("u-alice").size)
        assertEquals(1, store.listConversations("u-carol").size)
    }

    @Test
    fun groupEnforcesStrictTwentyMemberCapRejectingTwentyFirst() {
        val store = createStore()
        val initialMembers = (1..19).map { "u-member-$it" }

        // Creating a group with 21 members (owner + 20) must be rejected immediately
        val createEx = assertFailsWith<IllegalStateException> {
            store.createGroup(
                ownerId = "u-owner",
                payload = CreateGroupPayload(
                    name = "超员小群",
                    initialMemberIds = (1..20).map { "u-overflow-$it" },
                ),
                now = 1_000L,
            )
        }
        assertEquals(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED, createEx.message)

        // Creating a group with 19 initial members + owner = 20 succeeds
        val group = store.createGroup(
            ownerId = "u-owner",
            payload = CreateGroupPayload(
                name = "满员羽球群",
                initialMemberIds = initialMembers,
            ),
            now = 2_000L,
        )
        assertEquals(20, group.memberCount)
        assertEquals(20, group.maxMembers)

        // Re-inviting an existing member is idempotent
        val idempotent = store.inviteToGroup("u-owner", group.id, "u-member-1", now = 2_500L)
        assertEquals(20, idempotent.memberCount)

        // Inviting the 21st member MUST be rejected with GROUP_MEMBER_LIMIT_EXCEEDED
        val inviteEx = assertFailsWith<IllegalStateException> {
            store.inviteToGroup("u-owner", group.id, "u-member-21", now = 3_000L)
        }
        assertEquals(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED, inviteEx.message)
    }

    @Test
    fun groupModerationMuteRemoveAndLeaveRejectsUnauthorizedSenders() {
        val store = createStore()
        val group = store.createGroup(
            ownerId = "u-owner",
            payload = CreateGroupPayload(
                name = "自习监督群",
                initialMemberIds = listOf("u-a", "u-b"),
            ),
            now = 1_000L,
        )

        // Mute u-a -> sending fails with MEMBER_MUTED
        assertTrue(store.toggleMuteMember("u-owner", group.id, "u-a", muted = true))
        val mutedEx = assertFailsWith<IllegalStateException> {
            store.appendChatMessage("u-a", group.id, SendChatPayload("cm-1", "我能说话吗"), now = 2_000L)
        }
        assertEquals(CampusStoreConstants.ERR_MEMBER_MUTED, mutedEx.message)

        // Unmute u-a -> sending succeeds
        assertTrue(store.toggleMuteMember("u-owner", group.id, "u-a", muted = false))
        val (sent, created) = store.appendChatMessage("u-a", group.id, SendChatPayload("cm-2", "解禁啦"), now = 3_000L)
        assertTrue(created)
        assertEquals("解禁啦", sent.content)

        // Remove u-a -> sending fails with NOT_CONVERSATION_MEMBER & cannot read messages
        assertTrue(store.removeGroupMember("u-owner", group.id, "u-a"))
        val removedEx = assertFailsWith<IllegalStateException> {
            store.appendChatMessage("u-a", group.id, SendChatPayload("cm-3", "还能发吗"), now = 4_000L)
        }
        assertEquals(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER, removedEx.message)
        assertTrue(store.listChatMessages("u-a", group.id).isEmpty())

        // Owner leaves -> u-b remains and becomes owner
        assertTrue(store.leaveGroup("u-owner", group.id))
        val remaining = store.listConversations("u-b").single()
        assertEquals(1, remaining.memberCount)
        assertTrue(remaining.members.single().isOwner)
    }

    @Test
    fun chatMessageIdempotencyOnConversationAndClientMessageId() {
        val store = createStore()
        val dm = store.openOrGetDirectConversation("u-a", "u-b", now = 1_000L)

        val payload = SendChatPayload(clientMessageId = "client-msg-999", content = "你好呀")
        val (first, firstCreated) = store.appendChatMessage("u-a", dm.id, payload, now = 2_000L)
        val (second, secondCreated) = store.appendChatMessage("u-a", dm.id, payload, now = 3_000L)

        assertTrue(firstCreated)
        assertFalse(secondCreated)
        assertEquals(first.id, second.id)
        assertEquals(1, store.listChatMessages("u-a", dm.id).size)
    }

    @Test
    fun conversationUnreadCountAndReadMarkers() {
        val store = createStore()
        val dm1 = store.openOrGetDirectConversation("u-a", "u-b", now = 1_000L)
        val dm2 = store.openOrGetDirectConversation("u-a", "u-c", now = 1_100L)

        store.appendChatMessage("u-b", dm1.id, SendChatPayload("m1", "第一条"), now = 2_000L)
        store.appendChatMessage("u-b", dm1.id, SendChatPayload("m2", "第二条"), now = 3_000L)
        store.appendChatMessage("u-c", dm2.id, SendChatPayload("m3", "最新一条"), now = 4_000L)

        val listForA = store.listConversations("u-a")
        assertEquals(listOf(dm2.id, dm1.id), listForA.map { it.id })
        assertEquals(1, listForA[0].unreadCount)
        assertEquals(2, listForA[1].unreadCount)

        // Sender has 0 unread
        val listForB = store.listConversations("u-b")
        assertEquals(0, listForB.single().unreadCount)

        // Mark dm1 read at t=3_000L -> unread becomes 0
        store.markConversationRead("u-a", dm1.id, now = 3_000L)
        assertEquals(0, store.listConversations("u-a").first { it.id == dm1.id }.unreadCount)

        // New message after read marker increments unread to 1
        store.appendChatMessage("u-b", dm1.id, SendChatPayload("m4", "又发了一条"), now = 5_000L)
        assertEquals(1, store.listConversations("u-a").first { it.id == dm1.id }.unreadCount)
    }

    @Test
    fun remindersOrderPinnedFirstAndTrackUnreadReadState() {
        val store = createStore()
        val unpinnedNew = store.createReminder(
            recipientUserId = "u-1",
            kind = ReminderKind.INTERACTION,
            title = "最新点赞",
            body = "有人赞了你的帖子",
            pinned = false,
            target = ReminderTarget.PostDetail("post-1"),
            now = 5_000L,
        )
        val pinnedOlder = store.broadcastAnnouncement(
            payload = CreateAnnouncementPayload(
                title = "置顶公告",
                body = "图书馆延时开放",
                pinned = true,
            ),
            recipientIds = listOf("u-1"),
            now = 1_000L,
        ).single()

        val ordered = store.listReminders("u-1")
        assertEquals(listOf(pinnedOlder.id, unpinnedNew.id), ordered.map { it.id })
        assertEquals(2, store.unreadReminderCount("u-1"))

        store.markReminderRead("u-1", pinnedOlder.id)
        assertEquals(1, store.unreadReminderCount("u-1"))

        val filtered = store.listReminders("u-1", kind = ReminderKind.INTERACTION)
        assertEquals(listOf(unpinnedNew.id), filtered.map { it.id })

        store.markAllRemindersRead("u-1")
        assertEquals(0, store.unreadReminderCount("u-1"))
    }

    @Test
    fun safetyReportCreationAndTriageUpdate() {
        val store = createStore()
        val created = store.createSafetyReport(
            reporterId = "u-reporter",
            request = CreateSafetyReportRequest(
                targetKind = SafetyTargetKind.POST,
                targetId = "post-spam-1",
                reason = SafetyReason.SPAM_AD,
                note = "疑似校外培训广告",
            ),
            status = "PENDING_REVIEW",
            triageSummary = "等待分诊",
            now = 1_000L,
        )
        assertEquals("PENDING_REVIEW", created.status)

        val updated = store.updateSafetyReportTriage(
            reportId = created.reportId,
            status = "TRIAGED_HIGH_PRIORITY",
            triageSummary = "AI 分诊命中广告关键词，建议折叠处理",
        )
        assertNotNull(updated)
        assertEquals("TRIAGED_HIGH_PRIORITY", updated.status)
        assertEquals("AI 分诊命中广告关键词，建议折叠处理", updated.triageSummary)

        val loaded = store.getSafetyReport(created.reportId)
        assertEquals(updated, loaded)
    }
}

class InMemoryCampusStoreContractTest : CampusStoreContractTestBase() {
    override fun createStore(): CampusStore = InMemoryCampusStore()
}

class JdbcCampusStoreContractTest : CampusStoreContractTestBase() {

    override fun createStore(): CampusStore {
        val dbName = "deg26_${UUID.randomUUID().toString().replace("-", "")}"
        val jdbcUrl = "jdbc:h2:mem:$dbName;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
        val provider = { DriverManager.getConnection(jdbcUrl, "sa", "") }
        CampusSqlMigrations.applyAll(provider)
        return JdbcCampusStore(provider)
    }

    @Test
    fun migrationsAreIdempotentAcrossRepeatedRuns() {
        val dbName = "deg26_mig_${UUID.randomUUID().toString().replace("-", "")}"
        val jdbcUrl = "jdbc:h2:mem:$dbName;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
        val provider = { DriverManager.getConnection(jdbcUrl, "sa", "") }

        CampusSqlMigrations.applyAll(provider)
        CampusSqlMigrations.applyAll(provider)

        val store = JdbcCampusStore(provider)
        seedInitialCampusWorld(store, now = 1_750_000_000_000L)
        assertEquals(4, store.listPosts(CampusSeedUsers.CAPTAIN_ID).items.size)
    }
}
