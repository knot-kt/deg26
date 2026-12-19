package dev.knotkt.deg26.contracts

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test

class Deg26ContractsTest {
    private val json = Json { encodeDefaults = true }

    @Test
    fun builtInAccountsProvideAdminPrimaryAndPeerIdentities() {
        Deg26BuiltInAccounts.ALL shouldHaveSize 3
        Deg26BuiltInAccounts.ADMIN.identifier shouldBe "151219117@sues.edu.cn"
        Deg26BuiltInAccounts.PRIMARY.displayName shouldBe "松江夜航船"
        Deg26BuiltInAccounts.PEER.displayName shouldBe "二食堂干饭王"
    }

    @Test
    fun reminderTargetAndUsedItemPostRoundTripCleanly() {
        val reminder = CampusReminder(
            id = "rem-1",
            kind = ReminderKind.SIGNAL_DISCOVERY,
            title = "发现一条可能相关的失物招领",
            body = "图文信息中心四楼索尼耳机特征高度吻合",
            target = ReminderTarget.PostDetail("p-101"),
            createdAtEpochMillis = 1700000000000L,
        )
        val decoded = json.decodeFromString<CampusReminder>(json.encodeToString(reminder))
        decoded shouldBe reminder
    }
}
