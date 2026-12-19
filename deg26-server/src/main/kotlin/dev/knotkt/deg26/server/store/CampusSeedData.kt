package dev.knotkt.deg26.server.store

import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.contracts.UsedItemStatus

object CampusSeedUsers {
    const val ADMIN_ID: String = "builtin-deg26-admin"
    const val CAPTAIN_ID: String = "builtin-deg26-captain"
    const val PEER_ID: String = "builtin-deg26-peer"
    const val COMPILER_ID: String = "u-compiler"
    const val BADMINTON_ID: String = "u-badminton"
}

fun seedInitialCampusWorld(
    store: CampusStore,
    now: Long = System.currentTimeMillis(),
) {
    // Ensure profiles exist regardless of whether posts are already seeded
    store.getOrCreateProfile(CampusSeedUsers.ADMIN_ID, defaultNickname = "26° 管理员", defaultAvatar = "管")
    store.updateProfile(
        CampusSeedUsers.ADMIN_ID,
        UpdateCampusProfileRequest(
            nickname = "26° 管理员",
            interests = listOf("社区安全", "Kotlin", "松江校区"),
            anonymousByDefault = false,
        ),
    )

    store.getOrCreateProfile(CampusSeedUsers.CAPTAIN_ID, defaultNickname = "松江夜航船", defaultAvatar = "航")
    store.updateProfile(
        CampusSeedUsers.CAPTAIN_ID,
        UpdateCampusProfileRequest(
            nickname = "松江夜航船",
            interests = listOf("松江自习", "数码闲置", "羽毛球"),
            anonymousByDefault = false,
        ),
    )

    store.getOrCreateProfile(CampusSeedUsers.PEER_ID, defaultNickname = "二食堂干饭王", defaultAvatar = "饭")
    store.updateProfile(
        CampusSeedUsers.PEER_ID,
        UpdateCampusProfileRequest(
            nickname = "二食堂干饭王",
            interests = listOf("二食堂探店", "考研408", "外设"),
            anonymousByDefault = false,
        ),
    )

    store.getOrCreateProfile(CampusSeedUsers.COMPILER_ID, defaultNickname = "编译原理受害者", defaultAvatar = "编")
    store.updateProfile(
        CampusSeedUsers.COMPILER_ID,
        UpdateCampusProfileRequest(
            nickname = "编译原理受害者",
            interests = listOf("编译原理", "图文四楼", "失物互助"),
            anonymousByDefault = false,
        ),
    )

    store.getOrCreateProfile(CampusSeedUsers.BADMINTON_ID, defaultNickname = "羽球场气氛组", defaultAvatar = "羽")
    store.updateProfile(
        CampusSeedUsers.BADMINTON_ID,
        UpdateCampusProfileRequest(
            nickname = "羽球场气氛组",
            interests = listOf("羽毛球", "夜跑", "松江体育馆"),
            anonymousByDefault = false,
        ),
    )

    // Idempotency guard: if the seed world has already been populated, do not duplicate
    if (store.listPosts(viewerId = CampusSeedUsers.CAPTAIN_ID, limit = 1).items.isNotEmpty()) {
        return
    }

    // Initial social graph
    store.toggleFollow(CampusSeedUsers.ADMIN_ID, CampusSeedUsers.COMPILER_ID)
    store.toggleFollow(CampusSeedUsers.ADMIN_ID, CampusSeedUsers.BADMINTON_ID)
    store.toggleFollow(CampusSeedUsers.CAPTAIN_ID, CampusSeedUsers.COMPILER_ID)
    store.toggleFollow(CampusSeedUsers.CAPTAIN_ID, CampusSeedUsers.BADMINTON_ID)

    // 1. Lost Sony headphones at 图文信息中心四楼 (with 小猫贴纸 detail for lost-and-found matcher)
    val lostHeadphonesPost = store.createPost(
        authorId = CampusSeedUsers.COMPILER_ID,
        request = CreateCampusPostRequest(
            clientMutationId = "seed-post-lost-sony-headphones",
            topic = CampusTopic.LOST_AND_FOUND,
            content = "昨晚十点在图文信息中心四楼靠窗自习区落了一副黑色索尼 WH-1000XM5 头戴耳机，收纳盒右下角贴了一张橘色小猫贴纸，求好心同学捡到联系，必请二食堂奶茶！",
            anonymous = false,
        ),
        now = now - 3_600_000L * 4,
    )
    store.updatePostEnrichment(
        postId = lostHeadphonesPost.id,
        inferredTags = listOf("索尼耳机", "小猫贴纸", "失物寻回"),
        campusZone = "图文信息中心四楼",
    )

    // 2. Used Logitech MX Master 3S + 408 books (¥165, 九五新, 松江四期宿舍区)
    val usedItemPost = store.createPost(
        authorId = CampusSeedUsers.CAPTAIN_ID,
        request = CreateCampusPostRequest(
            clientMutationId = "seed-post-used-mx-master-408",
            topic = CampusTopic.USED_ITEM,
            content = "毕业清仓打包出罗技 MX Master 3S 静音无线鼠标 + 2026 考研 408 全套真题解析（几乎无划痕），支持松江四期宿舍区当面验货自提。",
            anonymous = false,
            usedItem = UsedItemSpec(
                title = "罗技 MX Master 3S + 408 教材打包",
                priceYuan = 165,
                condition = "九五新",
                pickupZone = "松江四期宿舍区",
                status = UsedItemStatus.ON_SALE,
            ),
        ),
        now = now - 3_600_000L * 3,
    )
    store.updatePostEnrichment(
        postId = usedItemPost.id,
        inferredTags = listOf("罗技鼠标", "考研408", "毕业清仓"),
        campusZone = "松江四期宿舍区",
    )
    store.toggleLike(CampusSeedUsers.PEER_ID, usedItemPost.id, now = now - 3_600_000L * 2)
    store.addComment(
        userId = CampusSeedUsers.PEER_ID,
        postId = usedItemPost.id,
        request = CreateCampusCommentRequest(
            content = "鼠标带原装接收器吗？四期楼下今天傍晚可以自提！",
            anonymous = false,
        ),
        now = now - 3_600_000L * 2 + 120_000L,
    )

    // 3. Anonymous study-room seat-hogging rant
    val rantPost = store.createPost(
        authorId = CampusSeedUsers.PEER_ID,
        request = CreateCampusPostRequest(
            clientMutationId = "seed-post-anon-study-room-rant",
            topic = CampusTopic.RANT,
            content = "图文三楼考研区能不能别用一瓶空矿泉水从早上八点占座到晚上八点啊，真正来背书的同学转了三圈都没位置坐……",
            anonymous = true,
        ),
        now = now - 3_600_000L * 2,
    )
    store.updatePostEnrichment(
        postId = rantPost.id,
        inferredTags = listOf("自习室占座", "匿名吐槽"),
        campusZone = "图文信息中心三楼",
    )

    // 4. Badminton evening group activity
    val badmintonPost = store.createPost(
        authorId = CampusSeedUsers.BADMINTON_ID,
        request = CreateCampusPostRequest(
            clientMutationId = "seed-post-badminton-evening",
            topic = CampusTopic.EVENT,
            content = "周三晚 19:30 松江体育馆 3 号场地羽球养生局缺 2 人，主打出汗社交不卷杀球，AA 场地费 12 元，自带球拍即可！",
            anonymous = false,
        ),
        now = now - 3_600_000L,
    )
    store.updatePostEnrichment(
        postId = badmintonPost.id,
        inferredTags = listOf("羽毛球", "周三晚场", "松江体育馆"),
        campusZone = "松江体育馆",
    )

    // 5. Two pending incoming DirectMessageRequests for builtin-deg26-captain
    store.createMessageRequest(
        senderId = CampusSeedUsers.PEER_ID,
        payload = CreateMessageRequestPayload(
            recipientUserId = CampusSeedUsers.CAPTAIN_ID,
            contextLabel = "来自闲置 · 罗技 MX Master 3S + 408",
            greeting = "学长你好，165 打包我全收！今晚 18:30 在松江四期快递站门口方便交易吗？",
        ),
        now = now - 2_400_000L,
    )
    store.createMessageRequest(
        senderId = CampusSeedUsers.BADMINTON_ID,
        payload = CreateMessageRequestPayload(
            recipientUserId = CampusSeedUsers.CAPTAIN_ID,
            contextLabel = "来自活动 · 周三晚松江羽球养生局",
            greeting = "看到你主页也喜欢打羽毛球，周三晚 3 号场要不要一起组队双打？",
        ),
        now = now - 1_800_000L,
    )

    store.createMessageRequest(
        senderId = CampusSeedUsers.PEER_ID,
        payload = CreateMessageRequestPayload(
            recipientUserId = CampusSeedUsers.ADMIN_ID,
            contextLabel = "来自 26° 联调",
            greeting = "管理员你好！这是通过服务器实时同步过来的私信请求，点接受即可开聊～",
        ),
        now = now - 1_200_000L,
    )

    // 6. Active group chat "周三晚松江羽球养生局" + direct chat with "编译原理受害者"
    val badmintonGroup = store.createGroup(
        ownerId = CampusSeedUsers.BADMINTON_ID,
        payload = CreateGroupPayload(
            name = "周三晚松江羽球养生局",
            initialMemberIds = listOf(CampusSeedUsers.ADMIN_ID, CampusSeedUsers.CAPTAIN_ID, CampusSeedUsers.PEER_ID),
        ),
        now = now - 5_400_000L,
    )
    store.appendChatMessage(
        senderId = CampusSeedUsers.BADMINTON_ID,
        conversationId = badmintonGroup.id,
        payload = SendChatPayload(
            clientMessageId = "seed-msg-group-1",
            content = "3 号场地已经订好啦，大家记得带一双浅色底运动鞋～",
        ),
        now = now - 1_200_000L,
    )
    store.appendChatMessage(
        senderId = CampusSeedUsers.PEER_ID,
        conversationId = badmintonGroup.id,
        payload = SendChatPayload(
            clientMessageId = "seed-msg-group-2",
            content = "收到！我带一筒亚狮龙 5 号球过去。",
        ),
        now = now - 900_000L,
    )

    val directWithCompiler = store.openOrGetDirectConversation(
        userA = CampusSeedUsers.CAPTAIN_ID,
        userB = CampusSeedUsers.COMPILER_ID,
        now = now - 4_000_000L,
    )
    store.appendChatMessage(
        senderId = CampusSeedUsers.COMPILER_ID,
        conversationId = directWithCompiler.id,
        payload = SendChatPayload(
            clientMessageId = "seed-msg-dm-1",
            content = "兄弟，你昨天发的那份 LR(1) 语法分析笔记能借我拍一下吗？",
        ),
        now = now - 600_000L,
    )

    // 7. Pinned library hours announcement + interaction reminder
    store.broadcastAnnouncement(
        payload = CreateAnnouncementPayload(
            title = "松江图文信息中心期末延时开放通知",
            body = "即日起至期末周结束，图文信息中心二至四楼自习区每日延长开放至 23:00，请离座超过 45 分钟及时带走个人物品。",
            pinned = true,
            targetPostId = null,
        ),
        recipientIds = listOf(CampusSeedUsers.ADMIN_ID, CampusSeedUsers.CAPTAIN_ID, CampusSeedUsers.PEER_ID),
        now = now - 7_200_000L,
    )
    store.createReminder(
        recipientUserId = CampusSeedUsers.ADMIN_ID,
        kind = ReminderKind.INTERACTION,
        title = "二食堂干饭王 评论了闲置帖",
        body = "鼠标带原装接收器吗？四期楼下今天傍晚可以自提！",
        pinned = false,
        target = ReminderTarget.PostDetail(usedItemPost.id),
        now = now - 3_600_000L * 2 + 120_000L,
    )
    store.createReminder(
        recipientUserId = CampusSeedUsers.CAPTAIN_ID,
        kind = ReminderKind.INTERACTION,
        title = "二食堂干饭王 评论了你的闲置帖",
        body = "鼠标带原装接收器吗？四期楼下今天傍晚可以自提！",
        pinned = false,
        target = ReminderTarget.PostDetail(usedItemPost.id),
        now = now - 3_600_000L * 2 + 120_000L,
    )
}
