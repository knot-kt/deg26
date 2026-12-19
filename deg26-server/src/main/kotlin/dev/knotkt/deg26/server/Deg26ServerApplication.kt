package dev.knotkt.deg26.server

import dev.knotkt.auth.InMemorySessionStore
import dev.knotkt.auth.KnotAuthResult
import dev.knotkt.auth.KnotAuthService
import dev.knotkt.auth.SessionStore
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.KnotApiError
import dev.knotkt.contracts.MediaKind
import dev.knotkt.contracts.NodeHealth
import dev.knotkt.contracts.RealtimeFrame
import dev.knotkt.contracts.RequestOtpRequest
import dev.knotkt.contracts.SignInRequest
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.GroupInvitePayload
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.server.store.CampusSeedUsers
import dev.knotkt.deg26.server.store.CampusSqlMigrations
import dev.knotkt.deg26.server.store.CampusStore
import dev.knotkt.deg26.server.store.CampusStoreConstants
import dev.knotkt.deg26.server.store.InMemoryCampusStore
import dev.knotkt.deg26.server.store.JdbcCampusStore
import dev.knotkt.deg26.server.store.JdbcSessionStore
import dev.knotkt.deg26.server.store.seedInitialCampusWorld
import dev.knotkt.deg26.server.substrate.CampusPostPublishedEvent
import dev.knotkt.deg26.server.substrate.CampusReportSubmittedEvent
import dev.knotkt.deg26.server.substrate.registerCampusSubstrateHandlers
import dev.knotkt.media.InMemoryMediaStorage
import dev.knotkt.media.LocalDiskMediaStorage
import dev.knotkt.media.MediaStoragePort
import dev.knotkt.realtime.KnotRealtimeHub
import dev.knotkt.realtime.KnotRealtimeWire
import dev.knotkt.substrate.DeepSeekKoogGateway
import dev.knotkt.substrate.InMemoryOutboxStore
import dev.knotkt.substrate.JdbcOutboxStore
import dev.knotkt.substrate.SubstrateAiGateway
import dev.knotkt.substrate.SubstrateDispatchNode
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseSent
import io.ktor.server.application.install
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.userAgent
import io.ktor.util.AttributeKey
import java.time.Instant
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.contentType
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.toByteArray
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import java.nio.file.Path
import java.nio.file.Paths
import java.sql.DriverManager
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class DirectConversationRequest(
    val peerUserId: String,
)

@Serializable
data class MuteGroupMemberRequest(
    val userId: String,
    val muted: Boolean = true,
)

@Serializable
data class FollowToggleResponse(
    val following: Boolean,
)

@Serializable
data class UnreadCountResponse(
    val count: Int,
)

data class Deg26ServerComponents(
    val auth: KnotAuthService,
    val store: CampusStore,
    val media: MediaStoragePort,
    val realtimeHub: KnotRealtimeHub,
    val substrate: SubstrateDispatchNode,
    val substrateMode: String = "fallback:deepseek-koog",
)

val Deg26Json: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

fun createDefaultDeg26Components(
    databaseUrl: String? = System.getenv("DEG26_DATABASE_URL"),
    databaseUser: String = System.getenv("DEG26_DATABASE_USER") ?: "sa",
    databasePassword: String = System.getenv("DEG26_DATABASE_PASSWORD") ?: "",
    mediaRootDir: Path? = System.getenv("DEG26_MEDIA_DIR")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) },
    aiGateway: SubstrateAiGateway = DeepSeekKoogGateway(),
    autoStartSubstrateWorker: Boolean = true,
    seedWorld: Boolean = true,
    clock: () -> Long = { System.currentTimeMillis() },
): Deg26ServerComponents {
    val (store, outboxStore, sessionStore) = if (!databaseUrl.isNullOrBlank()) {
        val connProvider = { DriverManager.getConnection(databaseUrl, databaseUser, databasePassword) }
        CampusSqlMigrations.applyAll(connProvider)
        Triple(
            JdbcCampusStore(connProvider),
            JdbcOutboxStore(connProvider, clockEpochMillis = clock),
            JdbcSessionStore(connProvider) as SessionStore,
        )
    } else {
        Triple(
            InMemoryCampusStore(),
            InMemoryOutboxStore(clockEpochMillis = clock),
            InMemorySessionStore() as SessionStore,
        )
    }

    val media: MediaStoragePort = if (mediaRootDir != null) {
        LocalDiskMediaStorage(mediaRootDir)
    } else {
        InMemoryMediaStorage()
    }

    val auth = KnotAuthService(
        sessionStore = sessionStore,
        builtInAccounts = Deg26BuiltInAccounts.ALL,
        clock = clock,
    )
    val realtimeHub = KnotRealtimeHub()
    val substrate = SubstrateDispatchNode(
        outboxStore = outboxStore,
        aiGateway = aiGateway,
        json = Deg26Json,
        autoStartWorker = autoStartSubstrateWorker,
    )
    registerCampusSubstrateHandlers(
        node = substrate,
        store = store,
        realtimeHub = realtimeHub,
        json = Deg26Json,
    )

    if (seedWorld) {
        seedInitialCampusWorld(store, now = clock())
    }

    val substrateMode = if (aiGateway.isLiveModelConfigured) {
        "live:${aiGateway.providerName}"
    } else {
        "fallback:${aiGateway.providerName}"
    }

    return Deg26ServerComponents(
        auth = auth,
        store = store,
        media = media,
        realtimeHub = realtimeHub,
        substrate = substrate,
        substrateMode = substrateMode,
    )
}

private val RequestStartKey = AttributeKey<Long>("deg26_req_start_ms")

private val Deg26AccessLogPlugin = createApplicationPlugin("Deg26AccessLog") {
    onCall { call ->
        call.attributes.put(RequestStartKey, System.currentTimeMillis())
    }
    on(ResponseSent) { call ->
        val start = call.attributes.getOrNull(RequestStartKey) ?: System.currentTimeMillis()
        val elapsed = System.currentTimeMillis() - start
        val status = call.response.status()?.value?.toString() ?: "UNKNOWN"
        val clientIp = call.request.headers["X-Forwarded-For"]?.substringBefore(",")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: call.request.local.remoteHost
        val ua = call.request.userAgent()?.take(64) ?: "-"
        println("[HTTP] ${Instant.now()} ${call.request.httpMethod.value} ${call.request.path()} -> $status (${elapsed}ms) ip=$clientIp ua=\"$ua\"")
        System.out.flush()
    }
}

fun Application.configureDeg26Server(
    components: Deg26ServerComponents = createDefaultDeg26Components(),
) {
    val adminEmail = System.getenv("DEG26_ADMIN_EMAIL")?.trim()?.lowercase()
    val adminPassword = System.getenv("DEG26_ADMIN_PASSWORD")?.takeIf { it.isNotBlank() }

    install(Deg26AccessLogPlugin)
    install(ContentNegotiation) {
        json(Deg26Json)
    }
    install(WebSockets)

    routing {
        // ---------------------------------------------------------------------
        // Health & Auth
        // ---------------------------------------------------------------------

        get("/health") {
            call.respond(
                NodeHealth(
                    status = "ok",
                    service = "deg26-server",
                    version = "1.0.0",
                    substrateMode = components.substrateMode,
                ),
            )
        }

        get("/auth/presets") {
            call.respond(components.auth.listBuiltInAccounts())
        }

        post("/auth/otp/request") {
            val request = call.receive<RequestOtpRequest>()
            when (val result = components.auth.requestOtp(request)) {
                is KnotAuthResult.Success -> call.respond(HttpStatusCode.OK, result.value)
                is KnotAuthResult.Failure -> {
                    val status = if (result.code == "OTP_COOLDOWN") HttpStatusCode.TooManyRequests else HttpStatusCode.BadRequest
                    call.respond(status, KnotApiError(result.code, result.message))
                }
            }
        }

        post("/auth/signin") {
            val request = call.receive<SignInRequest>()
            if (
                adminEmail != null &&
                adminPassword != null &&
                request.mode == dev.knotkt.contracts.AuthMode.DIRECT_ACCOUNT &&
                request.identifier.trim().equals(adminEmail, ignoreCase = true) &&
                request.secretOrCode != adminPassword
            ) {
                println("[AUTH] Rejected direct sign-in for admin $adminEmail (invalid password)")
                call.respond(HttpStatusCode.Unauthorized, KnotApiError("INVALID_PASSWORD", "管理员密码不正确"))
                return@post
            }
            when (val result = components.auth.signIn(request)) {
                is KnotAuthResult.Success -> {
                    val session = result.value
                    components.store.getOrCreateProfile(
                        userId = session.userId,
                        defaultNickname = session.displayName,
                        defaultAvatar = session.avatarLabel,
                    )
                    println("[AUTH] Sign-in ok: mode=${request.mode} userId=${session.userId} name=${session.displayName}")
                    System.out.flush()
                    call.respond(HttpStatusCode.OK, session)
                }
                is KnotAuthResult.Failure -> {
                    val status = when (result.code) {
                        "OTP_INVALID", "OTP_EXPIRED", "OTP_LOCKED" -> HttpStatusCode.Unauthorized
                        else -> HttpStatusCode.BadRequest
                    }
                    call.respond(status, KnotApiError(result.code, result.message))
                }
            }
        }

        get("/auth/session") {
            val session = call.requireSession(components.auth) ?: return@get
            call.respond(HttpStatusCode.OK, session)
        }

        post("/auth/signout") {
            components.auth.signOut(call.request.headers[HttpHeaders.Authorization])
            call.respond(HttpStatusCode.NoContent)
        }

        // ---------------------------------------------------------------------
        // Profiles & Social Graph
        // ---------------------------------------------------------------------

        get("/me/profile") {
            val session = call.requireSession(components.auth) ?: return@get
            val profile = components.store.getOrCreateProfile(
                userId = session.userId,
                defaultNickname = session.displayName,
                defaultAvatar = session.avatarLabel,
            )
            call.respond(profile)
        }

        patch("/me/profile") {
            val session = call.requireSession(components.auth) ?: return@patch
            val req = call.receive<UpdateCampusProfileRequest>()
            call.respond(components.store.updateProfile(session.userId, req))
        }

        get("/users/search") {
            val session = call.requireSession(components.auth) ?: return@get
            val q = call.request.queryParameters["q"].orEmpty()
            call.respond(components.store.searchProfiles(query = q, viewerId = session.userId))
        }

        post("/users/{id}/follow") {
            val session = call.requireSession(components.auth) ?: return@post
            val targetId = call.parameters["id"] ?: return@post call.respond(
                HttpStatusCode.BadRequest,
                KnotApiError("MISSING_ID", "Missing user id"),
            )
            val following = components.store.toggleFollow(session.userId, targetId)
            call.respond(FollowToggleResponse(following = following))
        }

        get("/me/blocks") {
            val session = call.requireSession(components.auth) ?: return@get
            call.respond(components.store.listBlockedIds(session.userId).toList())
        }

        post("/users/{id}/block") {
            val session = call.requireSession(components.auth) ?: return@post
            val targetId = call.parameters["id"] ?: return@post call.respond(
                HttpStatusCode.BadRequest,
                KnotApiError("MISSING_ID", "Missing user id"),
            )
            components.store.blockUser(session.userId, targetId)
            call.respond(HttpStatusCode.NoContent)
        }

        delete("/users/{id}/block") {
            val session = call.requireSession(components.auth) ?: return@delete
            val targetId = call.parameters["id"] ?: return@delete call.respond(
                HttpStatusCode.BadRequest,
                KnotApiError("MISSING_ID", "Missing user id"),
            )
            components.store.unblockUser(session.userId, targetId)
            call.respond(HttpStatusCode.NoContent)
        }

        // ---------------------------------------------------------------------
        // Plaza Feed & Interactions
        // ---------------------------------------------------------------------

        get("/posts") {
            val session = call.requireSession(components.auth) ?: return@get
            val mode = call.request.queryParameters["mode"]?.let { raw ->
                runCatching { FeedMode.valueOf(raw.uppercase()) }.getOrNull()
            } ?: FeedMode.RECOMMENDED
            val topic = call.request.queryParameters["topic"]?.let { raw ->
                runCatching { CampusTopic.valueOf(raw.uppercase()) }.getOrNull()
            }
            val q = call.request.queryParameters["q"]
            val cursor = call.request.queryParameters["cursor"]
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 20

            call.respond(
                components.store.listPosts(
                    viewerId = session.userId,
                    mode = mode,
                    topic = topic,
                    searchQuery = q,
                    cursor = cursor,
                    limit = limit,
                ),
            )
        }

        post("/posts") {
            val session = call.requireSession(components.auth) ?: return@post
            val req = call.receive<CreateCampusPostRequest>()
            if (req.content.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, KnotApiError("EMPTY_CONTENT", "动态内容不能为空"))
                return@post
            }
            val now = System.currentTimeMillis()
            val created = components.store.createPost(session.userId, req, now = now)
            components.substrate.publish(
                CampusPostPublishedEvent(
                    eventId = "evt-post-${created.id}-${UUID.randomUUID().toString().take(8)}",
                    postId = created.id,
                    authorId = session.userId,
                    topic = created.topic,
                    content = created.content,
                    occurredAtEpochMillis = now,
                ),
            )
            call.respond(HttpStatusCode.Created, created)
        }

        get("/posts/{id}") {
            val session = call.requireSession(components.auth) ?: return@get
            val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val post = components.store.getPost(id, viewerId = session.userId)
                ?: return@get call.respond(HttpStatusCode.NotFound, KnotApiError("POST_NOT_FOUND", "动态不存在"))
            call.respond(post)
        }

        delete("/posts/{id}") {
            val session = call.requireSession(components.auth) ?: return@delete
            val id = call.parameters["id"] ?: return@delete call.respond(HttpStatusCode.BadRequest)
            if (components.store.deleteOwnPost(session.userId, id)) {
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respond(HttpStatusCode.NotFound, KnotApiError("POST_NOT_FOUND", "无权删除或动态不存在"))
            }
        }

        post("/posts/{id}/like") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val now = System.currentTimeMillis()
            val updated = components.store.toggleLike(session.userId, id, now = now)
                ?: return@post call.respond(HttpStatusCode.NotFound, KnotApiError("POST_NOT_FOUND", "动态不存在"))

            if (updated.likedByViewer &&
                updated.authorId != session.userId &&
                updated.authorId != CampusStoreConstants.ANONYMOUS_AUTHOR_ID
            ) {
                val likerProfile = components.store.getOrCreateProfile(session.userId, session.displayName, session.avatarLabel)
                val reminder = components.store.createReminder(
                    recipientUserId = updated.authorId,
                    kind = ReminderKind.INTERACTION,
                    title = "${likerProfile.nickname} 赞了你的动态",
                    body = updated.content.take(60),
                    pinned = false,
                    target = ReminderTarget.PostDetail(updated.id),
                    now = now,
                )
                pushReminder(components.realtimeHub, updated.authorId, reminder)
            }
            call.respond(updated)
        }

        get("/posts/{id}/comments") {
            val session = call.requireSession(components.auth) ?: return@get
            val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            call.respond(components.store.listComments(id, viewerId = session.userId))
        }

        post("/posts/{id}/comments") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = call.receive<CreateCampusCommentRequest>()
            if (req.content.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, KnotApiError("EMPTY_COMMENT", "评论内容不能为空"))
                return@post
            }
            val now = System.currentTimeMillis()
            val post = components.store.getPost(id, viewerId = session.userId)
            val comment = components.store.addComment(session.userId, id, req, now = now)
                ?: return@post call.respond(HttpStatusCode.NotFound, KnotApiError("POST_NOT_FOUND", "动态不存在"))

            if (post != null &&
                post.authorId != session.userId &&
                post.authorId != CampusStoreConstants.ANONYMOUS_AUTHOR_ID
            ) {
                val reminder = components.store.createReminder(
                    recipientUserId = post.authorId,
                    kind = ReminderKind.INTERACTION,
                    title = "${comment.authorAlias} 评论了你的动态",
                    body = comment.content.take(80),
                    pinned = false,
                    target = ReminderTarget.PostDetail(post.id),
                    now = now,
                )
                pushReminder(components.realtimeHub, post.authorId, reminder)
            }
            call.respond(HttpStatusCode.Created, comment)
        }

        // ---------------------------------------------------------------------
        // Media Upload & Authenticated Download
        // ---------------------------------------------------------------------

        post("/media/upload") {
            val session = call.requireSession(components.auth) ?: return@post
            var kind = call.request.headers["X-Media-Kind"]
                ?.let { runCatching { MediaKind.valueOf(it.trim().uppercase()) }.getOrNull() }
                ?: MediaKind.IMAGE
            var mimeType = call.request.contentType().withoutParameters().toString()
                .takeIf { it.isNotBlank() && it != "*/*" && !it.startsWith("multipart/") }
                ?: "image/jpeg"
            var durationMillis = call.request.headers["X-Media-Duration"]?.toLongOrNull()
            var caption = call.request.headers["X-Media-Caption"]
            var payloadBytes: ByteArray? = null

            if (call.request.contentType().match(ContentType.MultiPart.FormData)) {
                val multipart = call.receiveMultipart()
                multipart.forEachPart { part ->
                    when (part) {
                        is PartData.FormItem -> {
                            when (part.name) {
                                "kind" -> runCatching { MediaKind.valueOf(part.value.trim().uppercase()) }
                                    .getOrNull()?.let { kind = it }
                                "mimeType" -> part.value.trim().takeIf { it.isNotEmpty() }?.let { mimeType = it }
                                "durationMillis" -> durationMillis = part.value.toLongOrNull()
                                "caption" -> caption = part.value
                            }
                        }
                        is PartData.FileItem -> {
                            part.contentType?.withoutParameters()?.toString()?.takeIf { it.isNotBlank() }?.let {
                                mimeType = it
                            }
                            payloadBytes = part.provider().toByteArray()
                        }
                        else -> Unit
                    }
                    part.release()
                }
            } else {
                payloadBytes = call.receiveChannel().toByteArray()
            }

            val bytes = payloadBytes ?: ByteArray(0)
            try {
                val descriptor = components.media.put(
                    ownerUserId = session.userId,
                    kind = kind,
                    mimeType = mimeType,
                    bytes = bytes,
                    durationMillis = durationMillis,
                    caption = caption,
                )
                call.respond(HttpStatusCode.Created, descriptor)
            } catch (e: IllegalArgumentException) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    KnotApiError("INVALID_MEDIA", e.message ?: "不支持的媒体格式或大小"),
                )
            }
        }

        get("/media/{path...}") {
            val token = call.request.headers[HttpHeaders.Authorization]
                ?: call.request.queryParameters["token"]
            if (components.auth.authenticateBearer(token) == null) {
                call.respond(HttpStatusCode.Unauthorized, KnotApiError("UNAUTHORIZED", "请先登录"))
                return@get
            }
            val objectKey = call.parameters.getAll("path")?.joinToString("/").orEmpty()
            if (objectKey.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, KnotApiError("MISSING_OBJECT_KEY", "缺少媒体路径"))
                return@get
            }
            val stored = components.media.get(objectKey)
                ?: return@get call.respond(HttpStatusCode.NotFound, KnotApiError("MEDIA_NOT_FOUND", "媒体不存在"))
            val contentType = runCatching { ContentType.parse(stored.descriptor.mimeType) }
                .getOrDefault(ContentType.Application.OctetStream)
            call.respondBytes(bytes = stored.bytes, contentType = contentType)
        }

        // ---------------------------------------------------------------------
        // Conversations, Consent Requests & 20-Member Groups
        // ---------------------------------------------------------------------

        get("/conversations") {
            val session = call.requireSession(components.auth) ?: return@get
            call.respond(components.store.listConversations(session.userId))
        }

        post("/conversations/direct") {
            val session = call.requireSession(components.auth) ?: return@post
            val req = call.receive<DirectConversationRequest>()
            val summary = components.store.openOrGetDirectConversation(
                userA = session.userId,
                userB = req.peerUserId,
            )
            call.respond(HttpStatusCode.OK, summary)
        }

        get("/conversations/requests") {
            val session = call.requireSession(components.auth) ?: return@get
            call.respond(components.store.listIncomingMessageRequests(session.userId))
        }

        post("/conversations/requests") {
            val session = call.requireSession(components.auth) ?: return@post
            val req = call.receive<CreateMessageRequestPayload>()
            val item = components.store.createMessageRequest(session.userId, req)
            call.respond(HttpStatusCode.Created, item)
        }

        post("/conversations/requests/{id}/accept") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val conv = components.store.acceptMessageRequest(session.userId, id)
                ?: return@post call.respond(HttpStatusCode.NotFound, KnotApiError("REQUEST_NOT_FOUND", "私信请求不存在"))
            call.respond(HttpStatusCode.OK, conv)
        }

        delete("/conversations/requests/{id}") {
            val session = call.requireSession(components.auth) ?: return@delete
            val id = call.parameters["id"] ?: return@delete call.respond(HttpStatusCode.BadRequest)
            if (components.store.declineMessageRequest(session.userId, id)) {
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respond(HttpStatusCode.NotFound, KnotApiError("REQUEST_NOT_FOUND", "私信请求不存在"))
            }
        }

        post("/groups") {
            val session = call.requireSession(components.auth) ?: return@post
            val req = call.receive<CreateGroupPayload>()
            try {
                val created = components.store.createGroup(session.userId, req)
                call.respond(HttpStatusCode.Created, created)
            } catch (e: IllegalStateException) {
                call.respondStoreError(e)
            }
        }

        post("/groups/{id}/invites") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = call.receive<GroupInvitePayload>()
            try {
                val updated = components.store.inviteToGroup(session.userId, id, req.userId)
                call.respond(HttpStatusCode.OK, updated)
            } catch (e: IllegalStateException) {
                call.respondStoreError(e)
            }
        }

        post("/groups/{id}/leave") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            if (components.store.leaveGroup(session.userId, id)) {
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respond(HttpStatusCode.NotFound, KnotApiError("GROUP_NOT_FOUND", "小群不存在或已退出"))
            }
        }

        delete("/groups/{id}/members/{userId}") {
            val session = call.requireSession(components.auth) ?: return@delete
            val id = call.parameters["id"] ?: return@delete call.respond(HttpStatusCode.BadRequest)
            val targetUserId = call.parameters["userId"] ?: return@delete call.respond(HttpStatusCode.BadRequest)
            if (components.store.removeGroupMember(session.userId, id, targetUserId)) {
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respond(HttpStatusCode.Forbidden, KnotApiError("FORBIDDEN", "仅群主可移除成员"))
            }
        }

        post("/groups/{id}/mute") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = call.receive<MuteGroupMemberRequest>()
            if (components.store.toggleMuteMember(session.userId, id, req.userId, req.muted)) {
                call.respond(HttpStatusCode.NoContent)
            } else {
                call.respond(HttpStatusCode.Forbidden, KnotApiError("FORBIDDEN", "仅群主可设置禁言"))
            }
        }

        get("/conversations/{id}/messages") {
            val session = call.requireSession(components.auth) ?: return@get
            val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 50
            call.respond(components.store.listChatMessages(session.userId, id, limit))
        }

        post("/conversations/{id}/messages") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val payload = call.receive<SendChatPayload>()
            try {
                val (message, created) = components.store.appendChatMessage(session.userId, id, payload)
                if (created) {
                    val frame = RealtimeFrame.EventFrame(
                        topic = "chat:$id",
                        eventId = message.id,
                        payloadJson = Deg26Json.encodeToString(CampusChatMessage.serializer(), message),
                        createdAtEpochMillis = message.createdAtEpochMillis,
                    )
                    val conv = components.store.listConversations(session.userId).firstOrNull { it.id == id }
                    conv?.members?.forEach { member ->
                        components.realtimeHub.sendToUser(member.userId, frame)
                    }
                }
                call.respond(if (created) HttpStatusCode.Created else HttpStatusCode.OK, message)
            } catch (e: IllegalStateException) {
                call.respondStoreError(e)
            }
        }

        post("/conversations/{id}/read") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            components.store.markConversationRead(session.userId, id)
            call.respond(HttpStatusCode.NoContent)
        }

        // ---------------------------------------------------------------------
        // Reminders & Announcements
        // ---------------------------------------------------------------------

        get("/reminders") {
            val session = call.requireSession(components.auth) ?: return@get
            val kind = call.request.queryParameters["kind"]?.let { raw ->
                runCatching { ReminderKind.valueOf(raw.uppercase()) }.getOrNull()
            }
            call.respond(components.store.listReminders(session.userId, kind))
        }

        get("/reminders/unread-count") {
            val session = call.requireSession(components.auth) ?: return@get
            call.respond(UnreadCountResponse(count = components.store.unreadReminderCount(session.userId)))
        }

        post("/reminders/{id}/read") {
            val session = call.requireSession(components.auth) ?: return@post
            val id = call.parameters["id"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            components.store.markReminderRead(session.userId, id)
            call.respond(HttpStatusCode.NoContent)
        }

        post("/reminders/read-all") {
            val session = call.requireSession(components.auth) ?: return@post
            components.store.markAllRemindersRead(session.userId)
            call.respond(HttpStatusCode.NoContent)
        }

        post("/announcements") {
            val session = call.requireSession(components.auth) ?: return@post
            val payload = call.receive<CreateAnnouncementPayload>()
            val recipients = buildSet {
                add(session.userId)
                add(CampusSeedUsers.CAPTAIN_ID)
                add(CampusSeedUsers.PEER_ID)
                components.store.searchProfiles(query = "", viewerId = session.userId).forEach { add(it.userId) }
            }
            val created = components.store.broadcastAnnouncement(payload, recipients)
            recipients.zip(created).forEach { (recipientId, reminder) ->
                pushReminder(components.realtimeHub, recipientId, reminder)
            }
            call.respond(HttpStatusCode.Created, created)
        }

        // ---------------------------------------------------------------------
        // Safety Reports
        // ---------------------------------------------------------------------

        post("/safety/reports") {
            val session = call.requireSession(components.auth) ?: return@post
            val req = call.receive<CreateSafetyReportRequest>()
            val now = System.currentTimeMillis()
            val snapshot = if (req.targetKind == SafetyTargetKind.POST) {
                components.store.getPost(req.targetId, viewerId = session.userId)?.content.orEmpty()
            } else {
                ""
            }
            val receipt = components.store.createSafetyReport(
                reporterId = session.userId,
                request = req,
                status = "PENDING_REVIEW",
                triageSummary = "已收到举报，正在进行后台安全分诊",
                now = now,
            )
            components.substrate.publish(
                CampusReportSubmittedEvent(
                    eventId = "evt-rep-${receipt.reportId}",
                    reportId = receipt.reportId,
                    reporterId = session.userId,
                    targetKind = req.targetKind,
                    targetId = req.targetId,
                    reason = req.reason,
                    note = req.note,
                    targetContentSnapshot = snapshot,
                    occurredAtEpochMillis = now,
                ),
            )
            call.respond(HttpStatusCode.Created, receipt)
        }

        get("/safety/reports/{id}") {
            call.requireSession(components.auth) ?: return@get
            val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val receipt = components.store.getSafetyReport(id)
                ?: return@get call.respond(HttpStatusCode.NotFound, KnotApiError("REPORT_NOT_FOUND", "举报记录不存在"))
            call.respond(receipt)
        }

        // ---------------------------------------------------------------------
        // Live Realtime WebSocket
        // ---------------------------------------------------------------------

        webSocket("/realtime") {
            val rawToken = call.request.queryParameters["token"]
                ?: call.request.headers[HttpHeaders.Authorization]
            val session = components.auth.authenticateBearer(rawToken)
            if (session == null) {
                close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "UNAUTHORIZED"))
                return@webSocket
            }

            components.realtimeHub.registerUserSession(session.userId, this)
            components.realtimeHub.subscribeTopic("user:${session.userId}", this)
            println("[WS] Connected: userId=${session.userId}")
            System.out.flush()
            try {
                for (frame in incoming) {
                    if (frame is Frame.Text) {
                        val decoded = KnotRealtimeWire.decodeOrNull(frame.readText())
                        if (decoded is RealtimeFrame.PingFrame) {
                            send(
                                Frame.Text(
                                    KnotRealtimeWire.encode(
                                        RealtimeFrame.PingFrame(System.currentTimeMillis()),
                                    ),
                                ),
                            )
                        }
                    }
                }
            } finally {
                println("[WS] Disconnected: userId=${session.userId}")
                System.out.flush()
                components.realtimeHub.unregisterSessionAll(this)
            }
        }
    }
}

private suspend fun ApplicationCall.requireSession(auth: KnotAuthService): AuthSession? {
    val session = auth.authenticateBearer(request.headers[HttpHeaders.Authorization])
    if (session == null) {
        respond(HttpStatusCode.Unauthorized, KnotApiError("UNAUTHORIZED", "请先登录后再访问"))
    }
    return session
}

private suspend fun ApplicationCall.respondStoreError(e: IllegalStateException) {
    when (e.message) {
        CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED -> respond(
            HttpStatusCode.Conflict,
            KnotApiError(CampusStoreConstants.ERR_GROUP_MEMBER_LIMIT_EXCEEDED, "小群人数已达到 20 人上限"),
        )
        CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND -> respond(
            HttpStatusCode.NotFound,
            KnotApiError(CampusStoreConstants.ERR_CONVERSATION_NOT_FOUND, "会话不存在"),
        )
        CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER -> respond(
            HttpStatusCode.Forbidden,
            KnotApiError(CampusStoreConstants.ERR_NOT_CONVERSATION_MEMBER, "你不是该会话成员"),
        )
        CampusStoreConstants.ERR_MEMBER_MUTED -> respond(
            HttpStatusCode.Forbidden,
            KnotApiError(CampusStoreConstants.ERR_MEMBER_MUTED, "你已被群主禁言"),
        )
        else -> respond(
            HttpStatusCode.BadRequest,
            KnotApiError("INVALID_OPERATION", e.message ?: "请求操作无效"),
        )
    }
}

private suspend fun pushReminder(
    hub: KnotRealtimeHub,
    userId: String,
    reminder: CampusReminder,
) {
    val frame = RealtimeFrame.EventFrame(
        topic = "reminders",
        eventId = reminder.id,
        payloadJson = Deg26Json.encodeToString(CampusReminder.serializer(), reminder),
        createdAtEpochMillis = reminder.createdAtEpochMillis,
    )
    hub.sendToUser(userId, frame)
}
