package dev.knotkt.deg26.shared.data

import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.CursorPage
import dev.knotkt.contracts.KnotApiError
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.contracts.MediaKind
import dev.knotkt.contracts.RequestOtpRequest
import dev.knotkt.contracts.RequestOtpResponse
import dev.knotkt.contracts.SignInRequest
import dev.knotkt.deg26.contracts.CampusChatMessage
import dev.knotkt.deg26.contracts.CampusComment
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusProfile
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationSummary
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SafetyReportReceipt
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.endpoint
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlin.concurrent.Volatile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val Deg26ClientJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

class Deg26ApiException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String,
) : RuntimeException(message)

/**
 * Multiplatform Ktor HTTP & WebSocket API client targeting `deg26-server`.
 */
class Deg26ApiClient(
    val baseUrl: String = DEFAULT_BASE_URL,
    tokenProvider: () -> String? = { null },
    val json: Json = Deg26ClientJson,
    httpClient: HttpClient? = null,
) : AutoCloseable {

    @Serializable
    private data class DirectConversationPayload(
        val peerUserId: String,
    )

    @Serializable
    private data class FollowTogglePayload(
        val following: Boolean,
    )

    private val normalizedBaseUrl: String = baseUrl.trim().trimEnd('/')
    private val ownsHttpClient: Boolean = httpClient == null

    @Volatile
    private var activeTokenProvider: () -> String? = tokenProvider

    val httpClient: HttpClient = httpClient ?: HttpClient(CIO) {
        expectSuccess = false
        engine {
            requestTimeout = 5_000L
            endpoint {
                connectTimeout = 2_500L
                connectAttempts = 1
            }
        }
        install(ContentNegotiation) {
            json(this@Deg26ApiClient.json)
        }
        install(WebSockets)
    }

    fun bindTokenProvider(provider: () -> String?) {
        activeTokenProvider = provider
    }

    fun realtimeWsUrl(): String {
        val wsBase = when {
            normalizedBaseUrl.startsWith("https://", ignoreCase = true) ->
                "wss://" + normalizedBaseUrl.substringAfter("://")
            normalizedBaseUrl.startsWith("http://", ignoreCase = true) ->
                "ws://" + normalizedBaseUrl.substringAfter("://")
            normalizedBaseUrl.startsWith("wss://", ignoreCase = true) ||
                normalizedBaseUrl.startsWith("ws://", ignoreCase = true) ->
                normalizedBaseUrl
            else -> "ws://$normalizedBaseUrl"
        }
        return "$wsBase/realtime"
    }

    // -------------------------------------------------------------------------
    // Health & Auth
    // -------------------------------------------------------------------------

    suspend fun checkHealth(): Boolean = runCatching {
        val response = httpClient.get("$normalizedBaseUrl/health")
        response.status.isSuccess()
    }.getOrDefault(false)

    suspend fun requestOtp(request: RequestOtpRequest): RequestOtpResponse {
        val response = httpClient.post("$normalizedBaseUrl/auth/otp/request") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return decodeOrThrow(response)
    }

    suspend fun signIn(request: SignInRequest): AuthSession {
        val response = httpClient.post("$normalizedBaseUrl/auth/signin") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return decodeOrThrow(response)
    }

    suspend fun signOut() {
        val response = httpClient.post("$normalizedBaseUrl/auth/signout") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    // -------------------------------------------------------------------------
    // Profile & Social Graph
    // -------------------------------------------------------------------------

    suspend fun fetchProfile(): CampusProfile {
        val response = httpClient.get("$normalizedBaseUrl/me/profile") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun updateProfile(request: UpdateCampusProfileRequest): CampusProfile {
        val response = httpClient.patch("$normalizedBaseUrl/me/profile") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return decodeOrThrow(response)
    }

    suspend fun toggleFollow(targetUserId: String): Boolean {
        val response = httpClient.post("$normalizedBaseUrl/users/$targetUserId/follow") {
            applyAuthHeader()
        }
        return decodeOrThrow<FollowTogglePayload>(response).following
    }

    suspend fun fetchBlockedUserIds(): List<String> {
        val response = httpClient.get("$normalizedBaseUrl/me/blocks") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun blockUser(targetUserId: String) {
        val response = httpClient.post("$normalizedBaseUrl/users/$targetUserId/block") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    suspend fun unblockUser(targetUserId: String) {
        val response = httpClient.delete("$normalizedBaseUrl/users/$targetUserId/block") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    // -------------------------------------------------------------------------
    // Plaza Feed, Likes, Comments, Safety & Media
    // -------------------------------------------------------------------------

    suspend fun fetchPosts(
        mode: FeedMode = FeedMode.RECOMMENDED,
        topic: CampusTopic? = null,
        searchQuery: String? = null,
        cursor: String? = null,
        limit: Int = 20,
    ): CursorPage<CampusPost> {
        val response = httpClient.get("$normalizedBaseUrl/posts") {
            applyAuthHeader()
            parameter("mode", mode.name)
            if (topic != null) parameter("topic", topic.name)
            if (!searchQuery.isNullOrBlank()) parameter("q", searchQuery)
            if (!cursor.isNullOrBlank()) parameter("cursor", cursor)
            parameter("limit", limit)
        }
        return decodeOrThrow(response)
    }

    suspend fun fetchPost(postId: String): CampusPost {
        val response = httpClient.get("$normalizedBaseUrl/posts/$postId") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun createPost(request: CreateCampusPostRequest): CampusPost {
        val response = httpClient.post("$normalizedBaseUrl/posts") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return decodeOrThrow(response)
    }

    suspend fun toggleLike(postId: String): CampusPost {
        val response = httpClient.post("$normalizedBaseUrl/posts/$postId/like") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun fetchComments(postId: String): List<CampusComment> {
        val response = httpClient.get("$normalizedBaseUrl/posts/$postId/comments") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun addComment(
        postId: String,
        request: CreateCampusCommentRequest,
    ): CampusComment {
        val response = httpClient.post("$normalizedBaseUrl/posts/$postId/comments") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        return decodeOrThrow(response)
    }

    suspend fun reportPost(
        postId: String,
        reason: SafetyReason = SafetyReason.OTHER,
        note: String = "",
    ): SafetyReportReceipt {
        val response = httpClient.post("$normalizedBaseUrl/safety/reports") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(
                CreateSafetyReportRequest(
                    targetKind = SafetyTargetKind.POST,
                    targetId = postId,
                    reason = reason,
                    note = note,
                ),
            )
        }
        return decodeOrThrow(response)
    }

    suspend fun uploadMedia(
        kind: MediaKind,
        mimeType: String,
        bytes: ByteArray,
        durationMillis: Long? = null,
        caption: String? = null,
    ): MediaDescriptor {
        val parsedContentType = runCatching { ContentType.parse(mimeType) }
            .getOrDefault(ContentType.Application.OctetStream)
        val response = httpClient.post("$normalizedBaseUrl/media/upload") {
            applyAuthHeader()
            header("X-Media-Kind", kind.name)
            if (durationMillis != null) {
                header("X-Media-Duration", durationMillis.toString())
            }
            if (!caption.isNullOrBlank()) {
                val sanitizedCaption = caption.replace('\r', ' ').replace('\n', ' ').trim()
                header("X-Media-Caption", sanitizedCaption)
            }
            contentType(parsedContentType)
            setBody(bytes)
        }
        return decodeOrThrow(response)
    }

    // -------------------------------------------------------------------------
    // Conversations, Consent Requests & 20-Member Groups
    // -------------------------------------------------------------------------

    suspend fun fetchConversations(): List<ConversationSummary> {
        val response = httpClient.get("$normalizedBaseUrl/conversations") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun openDirectConversation(peerUserId: String): ConversationSummary {
        val response = httpClient.post("$normalizedBaseUrl/conversations/direct") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(DirectConversationPayload(peerUserId = peerUserId))
        }
        return decodeOrThrow(response)
    }

    suspend fun fetchMessageRequests(): List<DirectMessageRequestItem> {
        val response = httpClient.get("$normalizedBaseUrl/conversations/requests") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun createMessageRequest(payload: CreateMessageRequestPayload): DirectMessageRequestItem {
        val response = httpClient.post("$normalizedBaseUrl/conversations/requests") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        return decodeOrThrow(response)
    }

    suspend fun acceptMessageRequest(requestId: String): ConversationSummary {
        val response = httpClient.post("$normalizedBaseUrl/conversations/requests/$requestId/accept") {
            applyAuthHeader()
        }
        return decodeOrThrow(response)
    }

    suspend fun declineMessageRequest(requestId: String) {
        val response = httpClient.delete("$normalizedBaseUrl/conversations/requests/$requestId") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    suspend fun createGroup(payload: CreateGroupPayload): ConversationSummary {
        val response = httpClient.post("$normalizedBaseUrl/groups") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        return decodeOrThrow(response)
    }

    suspend fun fetchMessages(
        conversationId: String,
        limit: Int = 50,
    ): List<CampusChatMessage> {
        val response = httpClient.get("$normalizedBaseUrl/conversations/$conversationId/messages") {
            applyAuthHeader()
            parameter("limit", limit)
        }
        return decodeOrThrow(response)
    }

    suspend fun sendMessage(
        conversationId: String,
        payload: SendChatPayload,
    ): CampusChatMessage {
        val response = httpClient.post("$normalizedBaseUrl/conversations/$conversationId/messages") {
            applyAuthHeader()
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        return decodeOrThrow(response)
    }

    suspend fun markConversationRead(conversationId: String) {
        val response = httpClient.post("$normalizedBaseUrl/conversations/$conversationId/read") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    // -------------------------------------------------------------------------
    // Reminders
    // -------------------------------------------------------------------------

    suspend fun fetchReminders(kind: ReminderKind? = null): List<CampusReminder> {
        val response = httpClient.get("$normalizedBaseUrl/reminders") {
            applyAuthHeader()
            if (kind != null) parameter("kind", kind.name)
        }
        return decodeOrThrow(response)
    }

    suspend fun markReminderRead(reminderId: String) {
        val response = httpClient.post("$normalizedBaseUrl/reminders/$reminderId/read") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    suspend fun markAllRemindersRead() {
        val response = httpClient.post("$normalizedBaseUrl/reminders/read-all") {
            applyAuthHeader()
        }
        ensureSuccessOrThrow(response)
    }

    override fun close() {
        if (ownsHttpClient) {
            httpClient.close()
        }
    }

    private fun HttpRequestBuilder.applyAuthHeader() {
        val token = activeTokenProvider()?.trim()
        if (!token.isNullOrEmpty()) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
    }

    private suspend fun ensureSuccessOrThrow(response: HttpResponse) {
        if (response.status.isSuccess()) return
        throw parseApiException(response)
    }

    private suspend inline fun <reified T> decodeOrThrow(response: HttpResponse): T {
        val rawText = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw parseApiExceptionFromBody(response.status.value, rawText)
        }
        return json.decodeFromString(rawText)
    }

    private suspend fun parseApiException(response: HttpResponse): Deg26ApiException =
        parseApiExceptionFromBody(response.status.value, response.bodyAsText())

    private fun parseApiExceptionFromBody(statusCode: Int, rawText: String): Deg26ApiException {
        val parsed = runCatching {
            json.decodeFromString<KnotApiError>(rawText)
        }.getOrNull()
        return Deg26ApiException(
            statusCode = statusCode,
            errorCode = parsed?.code ?: "HTTP_$statusCode",
            message = parsed?.message?.ifBlank { "请求失败 ($statusCode)" } ?: "请求失败 ($statusCode)",
        )
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "http://10.0.2.2:8080"
    }
}
