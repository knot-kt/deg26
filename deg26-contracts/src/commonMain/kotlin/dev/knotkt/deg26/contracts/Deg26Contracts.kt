package dev.knotkt.deg26.contracts

import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.BuiltInAccountSpec
import dev.knotkt.contracts.MediaDescriptor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object Deg26BuiltInAccounts {
    val PRIMARY = BuiltInAccountSpec(
        presetId = "deg26-captain",
        identifier = "demo@26deg.campus",
        channel = AuthChannel.BUILT_IN,
        displayName = "松江夜航船",
        avatarLabel = "航",
        tagline = "内置主体验账号 · 一键直连服务器体验完整社区闭环",
    )

    val PEER = BuiltInAccountSpec(
        presetId = "deg26-peer",
        identifier = "peer@26deg.campus",
        channel = AuthChannel.BUILT_IN,
        displayName = "二食堂干饭王",
        avatarLabel = "饭",
        tagline = "内置同伴联调账号 · 用于第二台设备实时双端互发消息",
    )

    val ADMIN = BuiltInAccountSpec(
        presetId = "deg26-admin",
        identifier = "151219117@sues.edu.cn",
        channel = AuthChannel.EMAIL,
        displayName = "26° 管理员",
        avatarLabel = "管",
        tagline = "151219117@sues.edu.cn · 一键免密进入",
    )

    val ALL: List<BuiltInAccountSpec> = listOf(ADMIN, PRIMARY, PEER)
}

@Serializable
enum class CampusTopic(val label: String) {
    LOST_AND_FOUND("失物"),
    USED_ITEM("闲置"),
    HELP("求助"),
    RANT("吐槽"),
    EVENT("活动"),
    STUDY("学习"),
}

@Serializable
enum class FeedMode(val label: String) {
    RECOMMENDED("推荐"),
    FOLLOWING("关注"),
    LATEST("最新"),
}

@Serializable
enum class UsedItemStatus(val label: String) {
    ON_SALE("在售"),
    RESERVED("已预订"),
    SOLD("已出"),
}

@Serializable
data class UsedItemSpec(
    val title: String,
    val priceYuan: Int,
    val condition: String = "九成新",
    val pickupZone: String = "松江宿舍区",
    val status: UsedItemStatus = UsedItemStatus.ON_SALE,
)

@Serializable
data class CampusPost(
    val id: String,
    val authorId: String,
    val authorAlias: String,
    val authorAvatarLabel: String,
    val anonymous: Boolean = false,
    val followingAuthor: Boolean = false,
    val topic: CampusTopic,
    val content: String,
    val usedItem: UsedItemSpec? = null,
    val media: List<MediaDescriptor> = emptyList(),
    val inferredTags: List<String> = emptyList(),
    val campusZone: String? = null,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val likedByViewer: Boolean = false,
    val createdAtEpochMillis: Long,
)

@Serializable
data class CreateCampusPostRequest(
    val clientMutationId: String,
    val topic: CampusTopic,
    val content: String,
    val anonymous: Boolean = false,
    val usedItem: UsedItemSpec? = null,
    val media: List<MediaDescriptor> = emptyList(),
)

@Serializable
data class CampusComment(
    val id: String,
    val postId: String,
    val authorId: String,
    val authorAlias: String,
    val anonymous: Boolean = false,
    val content: String,
    val createdAtEpochMillis: Long,
)

@Serializable
data class CreateCampusCommentRequest(
    val content: String,
    val anonymous: Boolean = false,
)

@Serializable
data class CampusProfile(
    val userId: String,
    val nickname: String,
    val avatarLabel: String,
    val interests: List<String> = emptyList(),
    val anonymousByDefault: Boolean = false,
)

@Serializable
data class UpdateCampusProfileRequest(
    val nickname: String,
    val interests: List<String> = emptyList(),
    val anonymousByDefault: Boolean = false,
)

@Serializable
enum class ConversationKind {
    DIRECT,
    GROUP,
}

@Serializable
data class GroupMemberInfo(
    val userId: String,
    val nickname: String,
    val avatarLabel: String,
    val isOwner: Boolean = false,
    val muted: Boolean = false,
)

@Serializable
data class ConversationSummary(
    val id: String,
    val kind: ConversationKind,
    val title: String,
    val avatarLabel: String,
    val peerUserId: String? = null,
    val memberCount: Int = 2,
    val maxMembers: Int = 20,
    val lastPreview: String = "",
    val lastMessageEpochMillis: Long = 0L,
    val unreadCount: Int = 0,
    val members: List<GroupMemberInfo> = emptyList(),
)

@Serializable
data class DirectMessageRequestItem(
    val id: String,
    val senderId: String,
    val senderNickname: String,
    val senderAvatarLabel: String,
    val contextLabel: String,
    val greeting: String,
    val createdAtEpochMillis: Long,
)

@Serializable
data class CreateMessageRequestPayload(
    val recipientUserId: String,
    val contextLabel: String = "来自广场动态",
    val greeting: String,
)

@Serializable
data class CreateGroupPayload(
    val name: String,
    val initialMemberIds: List<String> = emptyList(),
)

@Serializable
data class GroupInvitePayload(
    val userId: String,
)

@Serializable
enum class DeliveryState {
    PENDING_LOCAL,
    DELIVERED,
    FAILED,
}

@Serializable
data class CampusChatMessage(
    val id: String,
    val conversationId: String,
    val clientMessageId: String,
    val senderId: String,
    val senderNickname: String,
    val content: String,
    val media: List<MediaDescriptor> = emptyList(),
    val createdAtEpochMillis: Long,
    val deliveryState: DeliveryState = DeliveryState.DELIVERED,
)

@Serializable
data class SendChatPayload(
    val clientMessageId: String,
    val content: String,
    val media: List<MediaDescriptor> = emptyList(),
)

@Serializable
enum class ReminderKind(val label: String) {
    SYSTEM_ANNOUNCEMENT("置顶公告"),
    SIGNAL_DISCOVERY("线索匹配"),
    INTERACTION("互动"),
    GROUP_EVENT("小群动态"),
}

@Serializable
sealed class ReminderTarget {
    @Serializable
    @SerialName("post")
    data class PostDetail(val postId: String) : ReminderTarget()

    @Serializable
    @SerialName("conversation")
    data class Conversation(val conversationId: String) : ReminderTarget()

    @Serializable
    @SerialName("none")
    data object None : ReminderTarget()
}

@Serializable
data class CampusReminder(
    val id: String,
    val kind: ReminderKind,
    val title: String,
    val body: String,
    val pinned: Boolean = false,
    val read: Boolean = false,
    val target: ReminderTarget = ReminderTarget.None,
    val createdAtEpochMillis: Long,
)

@Serializable
data class CreateAnnouncementPayload(
    val title: String,
    val body: String,
    val pinned: Boolean = true,
    val targetPostId: String? = null,
)

@Serializable
enum class SafetyTargetKind {
    POST,
    COMMENT,
    USER,
    GROUP,
}

@Serializable
enum class SafetyReason {
    SPAM_AD,
    HARASSMENT,
    PRIVACY_EXPOSURE,
    SCAM,
    OTHER,
}

@Serializable
data class CreateSafetyReportRequest(
    val targetKind: SafetyTargetKind,
    val targetId: String,
    val reason: SafetyReason = SafetyReason.OTHER,
    val note: String = "",
)

@Serializable
data class SafetyReportReceipt(
    val reportId: String,
    val status: String,
    val triageSummary: String,
)
