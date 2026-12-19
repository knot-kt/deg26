package dev.knotkt.deg26.server

import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.AuthMode
import dev.knotkt.contracts.AuthSession
import dev.knotkt.contracts.BuiltInAccountSpec
import dev.knotkt.contracts.CursorPage
import dev.knotkt.contracts.MediaDescriptor
import dev.knotkt.contracts.MediaKind
import dev.knotkt.contracts.NodeHealth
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
import dev.knotkt.deg26.contracts.CreateAnnouncementPayload
import dev.knotkt.deg26.contracts.CreateCampusCommentRequest
import dev.knotkt.deg26.contracts.CreateCampusPostRequest
import dev.knotkt.deg26.contracts.CreateGroupPayload
import dev.knotkt.deg26.contracts.CreateMessageRequestPayload
import dev.knotkt.deg26.contracts.CreateSafetyReportRequest
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.DirectMessageRequestItem
import dev.knotkt.deg26.contracts.GroupInvitePayload
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SafetyReportReceipt
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.contracts.SendChatPayload
import dev.knotkt.deg26.contracts.UpdateCampusProfileRequest
import dev.knotkt.deg26.contracts.UsedItemSpec
import dev.knotkt.deg26.contracts.UsedItemStatus
import dev.knotkt.deg26.server.store.CampusSeedUsers
import dev.knotkt.deg26.server.store.CampusStoreConstants
import dev.knotkt.deg26.server.store.InMemoryCampusStore
import dev.knotkt.deg26.server.store.seedInitialCampusWorld
import dev.knotkt.realtime.KnotRealtimeWire
import dev.knotkt.substrate.DeepSeekKoogGateway
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation as ClientContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Deg26ServerApiAndSubstrateTest {

    private fun testComponents(seedWorld: Boolean = true): Deg26ServerComponents =
        createDefaultDeg26Components(
            databaseUrl = null,
            mediaRootDir = null,
            aiGateway = DeepSeekKoogGateway(apiKey = null),
            autoStartSubstrateWorker = false,
            seedWorld = seedWorld,
        )

    private fun ApplicationTestBuilder.jsonClient(): HttpClient = createClient {
        install(ClientContentNegotiation) {
            json(Deg26Json)
        }
        install(ClientWebSockets)
    }

    private suspend fun HttpClient.signInPreset(presetId: String): AuthSession {
        val resp = post("/auth/signin") {
            contentType(ContentType.Application.Json)
            setBody(
                SignInRequest(
                    mode = AuthMode.BUILT_IN_PRESET,
                    identifier = "",
                    channel = AuthChannel.BUILT_IN,
                    presetId = presetId,
                ),
            )
        }
        assertEquals(HttpStatusCode.OK, resp.status)
        return resp.body()
    }

    @Test
    fun healthAndAuthPresetsExposeBuiltInAccounts() = testApplication {
        val components = testComponents()
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val healthResp = client.get("/health")
        assertEquals(HttpStatusCode.OK, healthResp.status)
        val health = healthResp.body<NodeHealth>()
        assertEquals("ok", health.status)
        assertEquals("deg26-server", health.service)
        assertTrue(health.substrateMode.startsWith("fallback:"))

        val presetsResp = client.get("/auth/presets")
        assertEquals(HttpStatusCode.OK, presetsResp.status)
        val presets = presetsResp.body<List<BuiltInAccountSpec>>()
        assertEquals(3, presets.size)
        assertEquals(setOf("26° 管理员", "松江夜航船", "二食堂干饭王"), presets.map { it.displayName }.toSet())
    }

    @Test
    fun builtInOneTapSignInReturnsSessionAndSeededFeed() = testApplication {
        val components = testComponents()
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val session = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        assertEquals("builtin-deg26-captain", session.userId)
        assertEquals("松江夜航船", session.displayName)
        assertTrue(session.isBuiltIn)

        val feedResp = client.get("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${session.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, feedResp.status)
        val page = feedResp.body<CursorPage<CampusPost>>()
        assertEquals(4, page.items.size)
        assertTrue(page.items.any { it.topic == CampusTopic.LOST_AND_FOUND && it.content.contains("小猫贴纸") })
    }

    @Test
    fun otpRequestSignInDirectAccountAndSignOutRevocation() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        // 1. OTP request + sign-in
        val otpResp = client.post("/auth/otp/request") {
            contentType(ContentType.Application.Json)
            setBody(RequestOtpRequest(identifier = "13900001111", channel = AuthChannel.PHONE))
        }
        assertEquals(HttpStatusCode.OK, otpResp.status)
        val otp = otpResp.body<RequestOtpResponse>()
        assertNotNull(otp.previewCode)

        val otpSignInResp = client.post("/auth/signin") {
            contentType(ContentType.Application.Json)
            setBody(
                SignInRequest(
                    mode = AuthMode.OTP_CODE,
                    identifier = "13900001111",
                    channel = AuthChannel.PHONE,
                    secretOrCode = otp.previewCode!!,
                ),
            )
        }
        assertEquals(HttpStatusCode.OK, otpSignInResp.status)
        val otpSession = otpSignInResp.body<AuthSession>()
        assertFalse(otpSession.isBuiltIn)

        // 2. Direct account sign-in
        val directResp = client.post("/auth/signin") {
            contentType(ContentType.Application.Json)
            setBody(
                SignInRequest(
                    mode = AuthMode.DIRECT_ACCOUNT,
                    identifier = "student@sues.edu.cn",
                    channel = AuthChannel.EMAIL,
                    secretOrCode = "pass2026",
                ),
            )
        }
        assertEquals(HttpStatusCode.OK, directResp.status)
        val directSession = directResp.body<AuthSession>()

        // 3. Session check -> sign-out -> revoked 401
        val meBefore = client.get("/auth/session") {
            header(HttpHeaders.Authorization, "Bearer ${directSession.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, meBefore.status)

        val signOutResp = client.post("/auth/signout") {
            header(HttpHeaders.Authorization, "Bearer ${directSession.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, signOutResp.status)

        val meAfter = client.get("/auth/session") {
            header(HttpHeaders.Authorization, "Bearer ${directSession.accessToken}")
        }
        assertEquals(HttpStatusCode.Unauthorized, meAfter.status)
    }

    @Test
    fun publishingLostAndFoundHeadphonesTriggersEnrichmentAndSignalDiscoveryMatch() = testApplication {
        val components = testComponents()
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val seededLost = client.get("/posts?topic=LOST_AND_FOUND") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<CursorPage<CampusPost>>().items.single()

        // Publish matching post -> returns immediately (201)
        val createResp = client.post("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateCampusPostRequest(
                    clientMutationId = "mut-lost-sony-match",
                    topic = CampusTopic.LOST_AND_FOUND,
                    content = "在图文四楼丢了黑色索尼耳机，带小猫贴纸，求好心人联系！",
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val created = createResp.body<CampusPost>()

        // Drain substrate deterministically
        val drained = components.substrate.drainNow()
        assertEquals(1, drained)

        // Verify PostEnrichment
        val enriched = client.get("/posts/${created.id}") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<CampusPost>()
        assertEquals("图文信息中心", enriched.campusZone)
        assertTrue(enriched.inferredTags.isNotEmpty())

        // Verify LostFoundSignalMatch created a SIGNAL_DISCOVERY reminder pointing to the seeded post
        val reminders = client.get("/reminders?kind=SIGNAL_DISCOVERY") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<List<CampusReminder>>()
        assertEquals(1, reminders.size)
        val discovery = reminders.single()
        assertEquals("发现一条高度匹配的失物招领线索", discovery.title)
        val target = assertIs<ReminderTarget.PostDetail>(discovery.target)
        assertEquals(seededLost.id, target.postId)
    }

    @Test
    fun publishingPostWithMobileNumberTriggersPrivacyProtectionReminder() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val createResp = client.post("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateCampusPostRequest(
                    clientMutationId = "mut-privacy-leak",
                    topic = CampusTopic.HELP,
                    content = "急求高数复习资料，联系我 13812345678",
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val created = createResp.body<CampusPost>()

        components.substrate.drainNow()

        val reminders = client.get("/reminders") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<List<CampusReminder>>()
        assertTrue(reminders.any { it.title == "半匿名隐私保护提示" && it.target == ReminderTarget.PostDetail(created.id) })
    }

    @Test
    fun scamSafetyReportTriggersHoldReviewTriage() = testApplication {
        val components = testComponents()
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val reportResp = client.post("/safety/reports") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateSafetyReportRequest(
                    targetKind = SafetyTargetKind.POST,
                    targetId = "post-fake-scam",
                    reason = SafetyReason.SCAM,
                    note = "引导校外转账刷单诈骗",
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, reportResp.status)
        val initial = reportResp.body<SafetyReportReceipt>()
        assertEquals("PENDING_REVIEW", initial.status)

        components.substrate.drainNow()

        val triaged = client.get("/safety/reports/${initial.reportId}") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<SafetyReportReceipt>()
        assertEquals("HOLD_REVIEW", triaged.status)
        assertTrue(triaged.triageSummary.isNotBlank())
    }

    @Test
    fun lowRiskSafetyReportTriggersPassLoggedTriage() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val reportResp = client.post("/safety/reports") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateSafetyReportRequest(
                    targetKind = SafetyTargetKind.POST,
                    targetId = "post-minor",
                    reason = SafetyReason.OTHER,
                    note = "话题分类似乎选错了",
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, reportResp.status)
        val initial = reportResp.body<SafetyReportReceipt>()

        components.substrate.drainNow()

        val triaged = client.get("/safety/reports/${initial.reportId}") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<SafetyReportReceipt>()
        assertEquals("PASS_LOGGED", triaged.status)
    }

    @Test
    fun structuredUsedItemPostTopicFilterAndSearchQuery() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val postResp = client.post("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateCampusPostRequest(
                    clientMutationId = "mut-used-kindle",
                    topic = CampusTopic.USED_ITEM,
                    content = "出 Kindle Paperwhite 5 电子书阅读器",
                    usedItem = UsedItemSpec(
                        title = "Kindle Paperwhite 5",
                        priceYuan = 480,
                        condition = "九八新",
                        pickupZone = "松江四期宿舍区",
                        status = UsedItemStatus.ON_SALE,
                    ),
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, postResp.status)

        val byTopic = client.get("/posts?topic=USED_ITEM&q=Kindle") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<CursorPage<CampusPost>>()
        assertEquals(1, byTopic.items.size)
        assertEquals(480, byTopic.items.single().usedItem?.priceYuan)
    }

    @Test
    fun likeAndCommentGenerateInteractionRemindersAndAnonymousAuthorIsMasked() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val peer = client.signInPreset(Deg26BuiltInAccounts.PEER.presetId)

        // Normal post by captain
        val normalPost = client.post("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateCampusPostRequest(
                    clientMutationId = "mut-normal",
                    topic = CampusTopic.STUDY,
                    content = "今晚图文四楼一起复习操作系统",
                ),
            )
        }.body<CampusPost>()

        // Peer likes & comments -> generates 2 interaction reminders for captain
        val liked = client.post("/posts/${normalPost.id}/like") {
            header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
        }.body<CampusPost>()
        assertEquals(1, liked.likeCount)
        assertTrue(liked.likedByViewer)

        val commentResp = client.post("/posts/${normalPost.id}/comments") {
            header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(CreateCampusCommentRequest(content = "算我一个！"))
        }
        assertEquals(HttpStatusCode.Created, commentResp.status)
        assertEquals("算我一个！", commentResp.body<CampusComment>().content)

        val reminders = client.get("/reminders?kind=INTERACTION") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<List<CampusReminder>>()
        assertEquals(2, reminders.size)

        // Anonymous post by peer -> masked for captain
        val anonPost = client.post("/posts") {
            header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateCampusPostRequest(
                    clientMutationId = "mut-anon",
                    topic = CampusTopic.RANT,
                    content = "匿名吐槽早八",
                    anonymous = true,
                ),
            )
        }.body<CampusPost>()

        val viewedByCaptain = client.get("/posts/${anonPost.id}") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<CampusPost>()
        assertEquals(CampusStoreConstants.ANONYMOUS_AUTHOR_ID, viewedByCaptain.authorId)
    }

    @Test
    fun profileUpdateFollowToggleAndBlockFlow() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val peer = client.signInPreset(Deg26BuiltInAccounts.PEER.presetId)

        val updated = client.patch("/me/profile") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                UpdateCampusProfileRequest(
                    nickname = "松江夜航船·改",
                    interests = listOf("摄影", "羽毛球"),
                    anonymousByDefault = true,
                ),
            )
        }.body<CampusProfile>()
        assertEquals("松江夜航船·改", updated.nickname)
        assertTrue(updated.anonymousByDefault)

        val followOn = client.post("/users/${peer.userId}/follow") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<FollowToggleResponse>()
        assertTrue(followOn.following)

        val blockResp = client.post("/users/${peer.userId}/block") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }
        assertEquals(HttpStatusCode.NoContent, blockResp.status)

        val blocked = client.get("/me/blocks") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<List<String>>()
        assertEquals(listOf(peer.userId), blocked)
    }

    @Test
    fun consentFirstMessageRequestAcceptDeclineAndIdempotentChatSend() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val peer = client.signInPreset(Deg26BuiltInAccounts.PEER.presetId)

        // Peer sends consent-first DM request to captain
        val reqResp = client.post("/conversations/requests") {
            header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateMessageRequestPayload(
                    recipientUserId = captain.userId,
                    contextLabel = "来自闲置",
                    greeting = "学长鼠标还在吗？",
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, reqResp.status)
        val dmReq = reqResp.body<DirectMessageRequestItem>()

        // Captain accepts -> creates direct conversation
        val acceptResp = client.post("/conversations/requests/${dmReq.id}/accept") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, acceptResp.status)
        val conv = acceptResp.body<ConversationSummary>()
        assertEquals(ConversationKind.DIRECT, conv.kind)

        // Idempotent message send with same clientMessageId
        val payload = SendChatPayload(clientMessageId = "chat-idem-001", content = "还在的，今晚四期见")
        val firstResp = client.post("/conversations/${conv.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        assertEquals(HttpStatusCode.Created, firstResp.status)
        val firstMsg = firstResp.body<CampusChatMessage>()

        val retryResp = client.post("/conversations/${conv.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(payload)
        }
        assertEquals(HttpStatusCode.OK, retryResp.status)
        val retryMsg = retryResp.body<CampusChatMessage>()
        assertEquals(firstMsg.id, retryMsg.id)

        val messages = client.get("/conversations/${conv.id}/messages") {
            header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
        }.body<List<CampusChatMessage>>()
        assertEquals(1, messages.size)
    }

    @Test
    fun groupCreationAndStrictTwentyMemberHardLimitReturnsConflict() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val createResp = client.post("/groups") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateGroupPayload(
                    name = "20人羽球满员局",
                    initialMemberIds = (1..19).map { "u-player-$it" },
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, createResp.status)
        val group = createResp.body<ConversationSummary>()
        assertEquals(20, group.memberCount)

        // Inviting 21st member MUST return 409 Conflict
        val overflowResp = client.post("/groups/${group.id}/invites") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(GroupInvitePayload(userId = "u-player-21"))
        }
        assertEquals(HttpStatusCode.Conflict, overflowResp.status)
    }

    @Test
    fun groupMuteAndRemoveMemberRejectsChatMessages() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val peer = client.signInPreset(Deg26BuiltInAccounts.PEER.presetId)

        val group = client.post("/groups") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(CreateGroupPayload(name = "学习监督小组", initialMemberIds = listOf(peer.userId)))
        }.body<ConversationSummary>()

        // Mute peer -> 403 on send
        assertEquals(
            HttpStatusCode.NoContent,
            client.post("/groups/${group.id}/mute") {
                header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(MuteGroupMemberRequest(userId = peer.userId, muted = true))
            }.status,
        )
        assertEquals(
            HttpStatusCode.Forbidden,
            client.post("/conversations/${group.id}/messages") {
                header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(SendChatPayload("cm-muted", "测试禁言"))
            }.status,
        )

        // Remove peer -> 403 on send
        assertEquals(
            HttpStatusCode.NoContent,
            client.delete("/groups/${group.id}/members/${peer.userId}") {
                header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            }.status,
        )
        assertEquals(
            HttpStatusCode.Forbidden,
            client.post("/conversations/${group.id}/messages") {
                header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(SendChatPayload("cm-removed", "测试移出"))
            }.status,
        )
    }

    @Test
    fun mediaUploadAndAuthenticatedByteExactDownload() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val rawPngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03)

        val uploadResp = client.post("/media/upload") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            header("X-Media-Kind", MediaKind.IMAGE.name)
            header("X-Media-Caption", "松江落日")
            contentType(ContentType.Image.PNG)
            setBody(rawPngBytes)
        }
        assertEquals(HttpStatusCode.Created, uploadResp.status)
        val descriptor = uploadResp.body<MediaDescriptor>()
        assertEquals(MediaKind.IMAGE, descriptor.kind)
        assertEquals("image/png", descriptor.mimeType)
        assertEquals(rawPngBytes.size.toLong(), descriptor.sizeBytes)

        // Unauthenticated download is rejected
        val unauthResp = client.get("/media/${descriptor.objectKey}")
        assertEquals(HttpStatusCode.Unauthorized, unauthResp.status)

        // Authenticated download returns exact bytes
        val downloadResp = client.get("/media/${descriptor.objectKey}") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }
        assertEquals(HttpStatusCode.OK, downloadResp.status)
        assertContentEquals(rawPngBytes, downloadResp.readRawBytes())
    }

    @Test
    fun announcementsAndReminderReadStateEndpoints() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)

        val annResp = client.post("/announcements") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(
                CreateAnnouncementPayload(
                    title = "二食堂夜宵档恢复营业",
                    body = "每晚 20:30 - 23:00 开放烧烤与砂锅窗口。",
                    pinned = true,
                ),
            )
        }
        assertEquals(HttpStatusCode.Created, annResp.status)

        val unreadBefore = client.get("/reminders/unread-count") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<UnreadCountResponse>()
        assertEquals(1, unreadBefore.count)

        assertEquals(
            HttpStatusCode.NoContent,
            client.post("/reminders/read-all") {
                header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            }.status,
        )

        val unreadAfter = client.get("/reminders/unread-count") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
        }.body<UnreadCountResponse>()
        assertEquals(0, unreadAfter.count)
    }

    @Test
    fun realtimeWebSocketReceivesPushedChatAndReminderEventFrames() = testApplication {
        val components = testComponents(seedWorld = false)
        application { configureDeg26Server(components) }
        val client = jsonClient()

        val captain = client.signInPreset(Deg26BuiltInAccounts.PRIMARY.presetId)
        val peer = client.signInPreset(Deg26BuiltInAccounts.PEER.presetId)

        val dm = client.post("/conversations/direct") {
            header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(DirectConversationRequest(peerUserId = peer.userId))
        }.body<ConversationSummary>()

        client.webSocket("/realtime?token=${captain.accessToken}") {
            // 1. Ping/Pong frame check
            send(Frame.Text(KnotRealtimeWire.encode(RealtimeFrame.PingFrame(12345L))))
            val pongRaw = withTimeout(5_000L) { (incoming.receive() as Frame.Text).readText() }
            assertIs<RealtimeFrame.PingFrame>(KnotRealtimeWire.decodeOrNull(pongRaw))

            // 2. Peer sends chat message -> Captain receives instant EventFrame("chat:<id>")
            val sendResp = client.post("/conversations/${dm.id}/messages") {
                header(HttpHeaders.Authorization, "Bearer ${peer.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(SendChatPayload(clientMessageId = "ws-msg-1", content = "实时推送测试"))
            }
            assertEquals(HttpStatusCode.Created, sendResp.status)

            val chatFrameRaw = withTimeout(5_000L) { (incoming.receive() as Frame.Text).readText() }
            val chatEvent = assertIs<RealtimeFrame.EventFrame>(KnotRealtimeWire.decodeOrNull(chatFrameRaw))
            assertEquals("chat:${dm.id}", chatEvent.topic)
            val decodedChat = Deg26Json.decodeFromString(CampusChatMessage.serializer(), chatEvent.payloadJson)
            assertEquals("实时推送测试", decodedChat.content)

            // 3. Captain publishes post with phone number + substrate drain -> Captain receives EventFrame("reminders")
            client.post("/posts") {
                header(HttpHeaders.Authorization, "Bearer ${captain.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(
                    CreateCampusPostRequest(
                        clientMutationId = "ws-privacy-post",
                        topic = CampusTopic.HELP,
                        content = "请打我电话 13812345678",
                    ),
                )
            }
            components.substrate.drainNow()

            val remFrameRaw = withTimeout(5_000L) { (incoming.receive() as Frame.Text).readText() }
            val remEvent = assertIs<RealtimeFrame.EventFrame>(KnotRealtimeWire.decodeOrNull(remFrameRaw))
            assertEquals("reminders", remEvent.topic)
            val decodedRem = Deg26Json.decodeFromString(CampusReminder.serializer(), remEvent.payloadJson)
            assertEquals("半匿名隐私保护提示", decodedRem.title)
        }
    }

    @Test
    fun seedProfilesPreserveCustomAvatarLabelsAcrossProfileUpdates() {
        val inMemory = InMemoryCampusStore()
        seedInitialCampusWorld(inMemory)
        assertEquals("管", inMemory.getOrCreateProfile(CampusSeedUsers.ADMIN_ID).avatarLabel)
        assertEquals("航", inMemory.getOrCreateProfile(CampusSeedUsers.CAPTAIN_ID).avatarLabel)
        assertEquals("饭", inMemory.getOrCreateProfile(CampusSeedUsers.PEER_ID).avatarLabel)

        val updated = inMemory.updateProfile(
            CampusSeedUsers.ADMIN_ID,
            UpdateCampusProfileRequest(
                nickname = "26° 管理员",
                interests = listOf("新标签"),
                anonymousByDefault = false,
            ),
        )
        assertEquals("管", updated.avatarLabel)

        val h2Url = "jdbc:h2:mem:avatar_persist_${System.nanoTime()};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        val connProvider = { java.sql.DriverManager.getConnection(h2Url, "sa", "") }
        dev.knotkt.deg26.server.store.CampusSqlMigrations.applyAll(connProvider)
        val jdbc = dev.knotkt.deg26.server.store.JdbcCampusStore(connProvider)
        seedInitialCampusWorld(jdbc)
        assertEquals("管", jdbc.getOrCreateProfile(CampusSeedUsers.ADMIN_ID).avatarLabel)
        assertEquals("航", jdbc.getOrCreateProfile(CampusSeedUsers.CAPTAIN_ID).avatarLabel)
        assertEquals("饭", jdbc.getOrCreateProfile(CampusSeedUsers.PEER_ID).avatarLabel)
    }

    @Test
    fun jdbcSessionStorePersistsBearerTokenAcrossAuthServiceRestart() {
        val h2Url = "jdbc:h2:mem:session_persist_${System.nanoTime()};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        val connProvider = { java.sql.DriverManager.getConnection(h2Url, "sa", "") }
        val store1 = dev.knotkt.deg26.server.store.JdbcSessionStore(connProvider)
        val auth1 = dev.knotkt.auth.KnotAuthService(
            sessionStore = store1,
            builtInAccounts = Deg26BuiltInAccounts.ALL,
        )
        val signIn = auth1.signIn(
            SignInRequest(
                mode = AuthMode.BUILT_IN_PRESET,
                identifier = Deg26BuiltInAccounts.ADMIN.identifier,
                channel = AuthChannel.BUILT_IN,
                presetId = Deg26BuiltInAccounts.ADMIN.presetId,
            ),
        )
        assertIs<dev.knotkt.auth.KnotAuthResult.Success<AuthSession>>(signIn)
        val token = signIn.value.accessToken

        // Simulate server restart with a brand new AuthService & JdbcSessionStore against the same DB
        val store2 = dev.knotkt.deg26.server.store.JdbcSessionStore(connProvider)
        val auth2 = dev.knotkt.auth.KnotAuthService(
            sessionStore = store2,
            builtInAccounts = Deg26BuiltInAccounts.ALL,
        )
        val restored = auth2.authenticateBearer("Bearer $token")
        assertNotNull(restored)
        assertEquals(signIn.value.userId, restored.userId)
        assertEquals("管", restored.avatarLabel)

        auth2.signOut(token)
        assertEquals(null, auth2.authenticateBearer("Bearer $token"))
    }
}
