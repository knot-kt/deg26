package dev.knotkt.deg26.server.substrate

import dev.knotkt.contracts.RealtimeFrame
import dev.knotkt.deg26.contracts.CampusPost
import dev.knotkt.deg26.contracts.CampusReminder
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.contracts.SafetyReason
import dev.knotkt.deg26.contracts.SafetyTargetKind
import dev.knotkt.deg26.server.store.CampusStore
import dev.knotkt.realtime.KnotRealtimeHub
import dev.knotkt.substrate.SubstrateDispatchNode
import dev.knotkt.substrate.SubstrateEvent
import dev.knotkt.substrate.SubstrateJson
import dev.knotkt.substrate.inferStructured
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class CampusPostPublishedEvent(
    override val eventId: String,
    val postId: String,
    val authorId: String,
    val topic: CampusTopic,
    val content: String,
    override val occurredAtEpochMillis: Long,
    override val eventType: String = TYPE,
) : SubstrateEvent {
    companion object {
        const val TYPE: String = "campus.post.published"
    }
}

@Serializable
data class CampusReportSubmittedEvent(
    override val eventId: String,
    val reportId: String,
    val reporterId: String,
    val targetKind: SafetyTargetKind,
    val targetId: String,
    val reason: SafetyReason,
    val note: String,
    val targetContentSnapshot: String,
    override val occurredAtEpochMillis: Long,
    override val eventType: String = TYPE,
) : SubstrateEvent {
    companion object {
        const val TYPE: String = "campus.safety.reported"
    }
}

@Serializable
data class PostEnrichmentSchema(
    val tags: List<String> = emptyList(),
    val campusZone: String? = null,
)

@Serializable
data class LostFoundMatchSchema(
    val matchedPostId: String? = null,
    val confidence: Double = 0.0,
    val reasonSummary: String = "",
)

@Serializable
data class SafetyTriageSchema(
    val status: String = "PASS_LOGGED",
    val summary: String = "",
)

fun registerCampusSubstrateHandlers(
    node: SubstrateDispatchNode,
    store: CampusStore,
    realtimeHub: KnotRealtimeHub,
    json: Json = SubstrateJson.Default,
) {
    node.register<CampusPostPublishedEvent>(CampusPostPublishedEvent.TYPE) { event, context ->
        val now = System.currentTimeMillis()

        // Policy 1A: Accidental Privacy Leak Guard (check raw content BEFORE redaction)
        if (context.redactor.containsPersonalContactLeak(event.content)) {
            val privacyReminder = store.createReminder(
                recipientUserId = event.authorId,
                kind = ReminderKind.SYSTEM_ANNOUNCEMENT,
                title = "半匿名隐私保护提示",
                body = "检测到你刚发布的动态中可能包含手机号、邮箱或学号，建议编辑或删除以保护个人隐私。",
                pinned = false,
                target = ReminderTarget.PostDetail(event.postId),
                now = now,
            )
            pushReminderFrame(realtimeHub, event.authorId, privacyReminder, json)
        }

        // Policy 1B: Structured Post Enrichment (campus zone + concise tags)
        val (enrichment, _) = context.ai.inferStructured(
            json = context.json,
            systemPrompt = "You are a campus post enrichment classifier for 26° campus community. Extract up to 4 concise Chinese topic tags and an optional campus zone name.",
            userPrompt = "Topic=${event.topic.name} (${event.topic.label})\nContent=${event.content}",
            schemaHint = """{"tags":["string"],"campusZone":"string|null"}""",
            fallback = { deterministicEnrichment(event.topic, event.content) },
        )
        store.updatePostEnrichment(
            postId = event.postId,
            inferredTags = enrichment.tags,
            campusZone = enrichment.campusZone,
        )

        // Policy 2: Lost-and-Found Silent Signal Matcher
        if (event.topic == CampusTopic.LOST_AND_FOUND) {
            val candidates = store.findRecentPostsByTopic(
                topic = CampusTopic.LOST_AND_FOUND,
                excludePostId = event.postId,
                limit = 15,
            )
            if (candidates.isNotEmpty()) {
                val candidateDigest = candidates.joinToString("\n") { candidate ->
                    "- id=${candidate.id} | zone=${candidate.campusZone.orEmpty()} | content=${candidate.content.take(120)}"
                }
                val (match, _) = context.ai.inferStructured(
                    json = context.json,
                    systemPrompt = "You are a lost-and-found matcher for a university campus. Match the newly published post against recent lost-and-found posts and return the best matching postId with confidence in [0,1].",
                    userPrompt = "NewPost=${event.content}\nCandidates:\n$candidateDigest",
                    schemaHint = """{"matchedPostId":"string|null","confidence":0.0,"reasonSummary":"string"}""",
                    fallback = { deterministicLostFoundMatch(event.content, candidates) },
                )
                val matchedId = match.matchedPostId?.takeIf { it.isNotBlank() && it != event.postId }
                if (matchedId != null && match.confidence >= 0.75) {
                    val discoveryReminder = store.createReminder(
                        recipientUserId = event.authorId,
                        kind = ReminderKind.SIGNAL_DISCOVERY,
                        title = "发现一条高度匹配的失物招领线索",
                        body = match.reasonSummary.ifBlank { "检测到与你发布的失物信息高度相似的校园动态，点击查看详情。" },
                        pinned = false,
                        target = ReminderTarget.PostDetail(matchedId),
                        now = System.currentTimeMillis(),
                    )
                    pushReminderFrame(realtimeHub, event.authorId, discoveryReminder, json)
                }
            }
        }
    }

    node.register<CampusReportSubmittedEvent>(CampusReportSubmittedEvent.TYPE) { event, context ->
        // Policy 3: Safety Report Triage
        val (decision, _) = context.ai.inferStructured(
            json = context.json,
            systemPrompt = "You are a campus safety triage engine. Classify the report into HOLD_REVIEW (scam, harassment, privacy exposure, or high-risk content) or PASS_LOGGED (low-risk routine review) with a concise Chinese summary.",
            userPrompt = "TargetKind=${event.targetKind.name}, Reason=${event.reason.name}, Note=${event.note}, Snapshot=${event.targetContentSnapshot}",
            schemaHint = """{"status":"HOLD_REVIEW|PASS_LOGGED","summary":"string"}""",
            fallback = { deterministicSafetyTriage(event) },
        )
        store.updateSafetyReportTriage(
            reportId = event.reportId,
            status = decision.status,
            triageSummary = decision.summary,
        )
    }
}

private suspend fun pushReminderFrame(
    realtimeHub: KnotRealtimeHub,
    userId: String,
    reminder: CampusReminder,
    json: Json,
) {
    val frame = RealtimeFrame.EventFrame(
        topic = "reminders",
        eventId = reminder.id,
        payloadJson = json.encodeToString(CampusReminder.serializer(), reminder),
        createdAtEpochMillis = reminder.createdAtEpochMillis,
    )
    realtimeHub.sendToUser(userId, frame)
}

internal fun deterministicEnrichment(
    topic: CampusTopic,
    content: String,
): PostEnrichmentSchema {
    val zoneMatchers = listOf(
        "图文信息中心" to listOf("图文信息中心", "图文四楼", "图文三楼", "图文二楼", "图文"),
        "松江四期宿舍区" to listOf("松江四期宿舍区", "松江四期", "四期宿舍", "四期"),
        "体育馆" to listOf("松江体育馆", "体育馆", "羽球馆", "羽毛球场"),
        "二食堂" to listOf("二食堂", "第二食堂"),
        "一食堂" to listOf("一食堂", "第一食堂"),
        "教学楼" to listOf("教学楼", "一教", "二教", "三教"),
    )
    val campusZone = zoneMatchers.firstOrNull { (_, keywords) ->
        keywords.any { kw -> content.contains(kw, ignoreCase = true) }
    }?.first

    val keywordCatalog = listOf(
        "索尼耳机" to listOf("索尼", "sony"),
        "耳机" to listOf("耳机", "airpods", "xm5"),
        "小猫贴纸" to listOf("小猫", "贴纸"),
        "罗技鼠标" to listOf("罗技", "mx master", "鼠标"),
        "考研408" to listOf("408", "考研"),
        "羽毛球" to listOf("羽毛球", "羽球"),
        "校园卡" to listOf("校园卡", "水卡", "学生卡"),
        "自习室" to listOf("自习", "占座"),
        "iPad" to listOf("ipad", "平板"),
        "钥匙" to listOf("钥匙"),
    )
    val tags = LinkedHashSet<String>()
    for ((tag, triggers) in keywordCatalog) {
        if (triggers.any { content.contains(it, ignoreCase = true) }) {
            tags.add(tag)
        }
        if (tags.size >= 3) break
    }
    tags.add(topic.label)

    return PostEnrichmentSchema(
        tags = tags.take(4),
        campusZone = campusZone,
    )
}

internal fun deterministicLostFoundMatch(
    newContent: String,
    candidates: List<CampusPost>,
): LostFoundMatchSchema {
    val distinctiveTokens = listOf(
        "耳机",
        "索尼",
        "小猫",
        "贴纸",
        "图文",
        "水卡",
        "校园卡",
        "钥匙",
        "ipad",
        "雨伞",
        "充电器",
        "书包",
        "手表",
    )
    val queryLower = newContent.lowercase()
    val queryTokens = distinctiveTokens.filter { queryLower.contains(it) }
    if (queryTokens.size < 2) {
        return LostFoundMatchSchema(matchedPostId = null, confidence = 0.0, reasonSummary = "")
    }

    var bestCandidate: CampusPost? = null
    var bestOverlap: List<String> = emptyList()

    for (candidate in candidates) {
        val haystack = buildString {
            append(candidate.content)
            append(' ')
            append(candidate.campusZone.orEmpty())
            append(' ')
            append(candidate.inferredTags.joinToString(" "))
        }.lowercase()
        val overlap = queryTokens.filter { haystack.contains(it) }
        if (overlap.size > bestOverlap.size) {
            bestOverlap = overlap
            bestCandidate = candidate
        }
    }

    if (bestCandidate == null || bestOverlap.size < 2) {
        return LostFoundMatchSchema(matchedPostId = null, confidence = 0.0, reasonSummary = "")
    }

    val confidence = minOf(0.96, 0.75 + bestOverlap.size * 0.05)
    return LostFoundMatchSchema(
        matchedPostId = bestCandidate.id,
        confidence = confidence,
        reasonSummary = "检测到高度相似的失物招领动态（匹配特征：${bestOverlap.joinToString("、")}），点击查看原帖核对。",
    )
}

internal fun deterministicSafetyTriage(
    event: CampusReportSubmittedEvent,
): SafetyTriageSchema {
    val highRiskReasons = setOf(
        SafetyReason.SCAM,
        SafetyReason.HARASSMENT,
        SafetyReason.PRIVACY_EXPOSURE,
    )
    val highRiskKeywords = listOf(
        "诈骗",
        "刷单",
        "转账",
        "押金",
        "人肉",
        "曝光",
        "骚扰",
        "辱骂",
        "代考",
        "兼职日结",
        "加微信",
    )
    val combined = "${event.note} ${event.targetContentSnapshot}".lowercase()
    val hitKeyword = highRiskKeywords.firstOrNull { combined.contains(it) }
    return if (event.reason in highRiskReasons || hitKeyword != null) {
        val detail = hitKeyword?.let { "命中高风险关键词「$it」" } ?: "举报类型为 ${event.reason.name}"
        SafetyTriageSchema(
            status = "HOLD_REVIEW",
            summary = "已自动挂起进入优先复核队列（$detail）。",
        )
    } else {
        SafetyTriageSchema(
            status = "PASS_LOGGED",
            summary = "已完成自动分诊并记录归档，暂未触发高风险拦截规则。",
        )
    }
}
