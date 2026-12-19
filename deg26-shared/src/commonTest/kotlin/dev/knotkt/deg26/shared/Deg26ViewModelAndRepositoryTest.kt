package dev.knotkt.deg26.shared

import dev.knotkt.auth.InMemoryClientSessionVault
import dev.knotkt.contracts.AuthChannel
import dev.knotkt.contracts.AuthMode
import dev.knotkt.contracts.MediaKind
import dev.knotkt.deg26.contracts.CampusTopic
import dev.knotkt.deg26.contracts.ConversationKind
import dev.knotkt.deg26.contracts.Deg26BuiltInAccounts
import dev.knotkt.deg26.contracts.FeedMode
import dev.knotkt.deg26.contracts.ReminderKind
import dev.knotkt.deg26.contracts.ReminderTarget
import dev.knotkt.deg26.shared.data.Deg26ApiClient
import dev.knotkt.deg26.shared.data.Deg26Repository
import dev.knotkt.deg26.shared.model.Deg26NavRoute
import dev.knotkt.deg26.shared.model.Deg26TopTab
import dev.knotkt.deg26.shared.viewmodel.Deg26RootViewModel
import dev.knotkt.design.m3.KnotColorSeed
import dev.knotkt.syncdb.KnotLocalSqlite
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotBeBlank
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class Deg26ViewModelAndRepositoryTest {

    private class TestHarness(
        val sqlite: KnotLocalSqlite,
        val vault: InMemoryClientSessionVault,
        val repository: Deg26Repository,
        val viewModel: Deg26RootViewModel,
        private val vmScope: CoroutineScope,
    ) : AutoCloseable {
        override fun close() {
            vmScope.cancel()
            repository.close()
            sqlite.close()
        }
    }

    private fun TestScope.createHarness(
        sqlite: KnotLocalSqlite = KnotLocalSqlite(":memory:"),
        vault: InMemoryClientSessionVault = InMemoryClientSessionVault(),
        forceOfflineMode: Boolean = true,
        baseUrl: String = "http://127.0.0.1:1",
    ): TestHarness {
        var tick = 1_766_500_000_000L
        val apiClient = Deg26ApiClient(baseUrl = baseUrl)
        val repo = Deg26Repository(
            localDb = sqlite,
            sessionVault = vault,
            apiClient = apiClient,
            forceOfflineMode = forceOfflineMode,
            clock = {
                tick += 100L
                tick
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val vm = Deg26RootViewModel(
            repository = repo,
            coroutineScope = vmScope,
        )
        return TestHarness(
            sqlite = sqlite,
            vault = vault,
            repository = repo,
            viewModel = vm,
            vmScope = vmScope,
        )
    }

    @Test
    fun builtInAccountOneTapSignInPersistsSessionInVaultAndSeedsCampusWorld() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val session = h.authSessionOrFail()
            session.userId shouldBe "builtin-deg26-captain"
            session.displayName shouldBe "松江夜航船"
            h.vault.load()?.userId shouldBe "builtin-deg26-captain"
            h.viewModel.authState.value.isOfflineFallback shouldBe true

            val postIds = h.viewModel.plazaState.value.posts.map { it.id }
            postIds shouldContain "p-seed-101"
            postIds shouldContain "p-seed-102"
            postIds shouldContain "p-seed-103"
            postIds shouldContain "p-seed-104"

            h.viewModel.messagesState.value.incomingRequests.size shouldBe 2
            h.viewModel.messagesState.value.conversations.size shouldBe 2
            h.viewModel.remindersState.value.reminders.first().pinned shouldBe true
            h.viewModel.profileState.value.drafts.shouldNotBeEmpty()
        }
    }

    @Test
    fun otpSignInRejectsInvalidCodeAndAcceptsValidDeterministicCode() = runTest {
        createHarness().use { h ->
            h.viewModel.onAuthModeChange(AuthMode.OTP_CODE)
            h.viewModel.onAuthChannelChange(AuthChannel.PHONE)
            h.viewModel.onAuthIdentifierChange("13800262026")
            h.viewModel.onRequestOtp()

            h.viewModel.authState.value.otpPreviewHint.shouldNotBeNull() shouldContain "123456"

            // Invalid code fails cleanly with error message
            h.viewModel.onAuthSecretChange("000000")
            h.viewModel.onSubmitCredentials()
            h.viewModel.authState.value.session.shouldBeNull()
            h.viewModel.authState.value.errorMessage.shouldNotBeNull().shouldNotBeBlank()

            // Valid code 123456 succeeds and stores session in vault
            h.viewModel.onAuthSecretChange("123456")
            h.viewModel.onSubmitCredentials()
            val session = h.authSessionOrFail()
            session.channel shouldBe AuthChannel.PHONE
            h.viewModel.authState.value.errorMessage.shouldBeNull()
            h.vault.load()?.accessToken shouldBe session.accessToken
        }
    }

    @Test
    fun directPhoneAndEmailAccountSignInWorksCleanly() = runTest {
        createHarness().use { h ->
            h.viewModel.onAuthModeChange(AuthMode.DIRECT_ACCOUNT)
            h.viewModel.onAuthChannelChange(AuthChannel.EMAIL)
            h.viewModel.onAuthIdentifierChange("maker26@sues.edu.cn")

            // Weak secret (< 4 chars when non-blank) is rejected
            h.viewModel.onAuthSecretChange("123")
            h.viewModel.onSubmitCredentials()
            h.viewModel.authState.value.session.shouldBeNull()
            h.viewModel.authState.value.errorMessage.shouldNotBeNull().shouldNotBeBlank()

            // Valid direct sign-in succeeds
            h.viewModel.onAuthSecretChange("deg26pass")
            h.viewModel.onSubmitCredentials()
            val session = h.authSessionOrFail()
            session.channel shouldBe AuthChannel.EMAIL
            session.displayName shouldContain "maker26"
        }
    }

    @Test
    fun unreachableLiveServerSeamlesslyFallsBackToOfflineSqliteMode() = runTest {
        createHarness(forceOfflineMode = false, baseUrl = "http://127.0.0.1:1").use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PEER.presetId)

            val settledAuth = withContext(Dispatchers.Default) {
                withTimeout(5_000L) {
                    h.viewModel.authState.first {
                        !it.isSubmitting && (it.session != null || it.errorMessage != null)
                    }
                }
            }
            val session = settledAuth.session.shouldNotBeNull()
            session.userId shouldBe "builtin-deg26-peer"
            session.displayName shouldBe "二食堂干饭王"
            settledAuth.isOfflineFallback shouldBe true
            h.viewModel.plazaState.value.posts.shouldNotBeEmpty()
        }
    }

    @Test
    fun plazaTopicSearchAndFollowingFeedModeFiltersOperateOverSqlite() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            // 1. Topic filter
            h.viewModel.onSelectTopic(CampusTopic.USED_ITEM)
            h.viewModel.plazaState.value.posts.map { it.id }.shouldContainExactly("p-seed-102")

            // Reset topic filter
            h.viewModel.onSelectTopic(null)
            h.viewModel.plazaState.value.posts.size shouldBe 4

            // 2. Search query filter
            h.viewModel.onSearchQueryChange("小猫贴纸")
            h.viewModel.plazaState.value.posts.map { it.id }.shouldContainExactly("p-seed-101")
            h.viewModel.onToggleSearch() // closes search & clears query
            h.viewModel.plazaState.value.posts.size shouldBe 4

            // 3. FOLLOWING feed mode excludes anonymous & unfollowed posts
            h.viewModel.onSelectFeedMode(FeedMode.FOLLOWING)
            val followingIds = h.viewModel.plazaState.value.posts.map { it.id }
            followingIds shouldContain "p-seed-101"
            followingIds shouldContain "p-seed-104"
            followingIds shouldNotContain "p-seed-103"
            followingIds shouldNotContain "p-seed-102"
        }
    }

    @Test
    fun plazaLikeAndCommentMutationsPersistInLocalSqliteAndOutbox() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val initialPost = h.viewModel.plazaState.value.posts.first { it.id == "p-seed-101" }
            val initialLikes = initialPost.likeCount
            initialPost.likedByViewer shouldBe false

            h.viewModel.onToggleLike("p-seed-101")
            val likedPost = h.viewModel.plazaState.value.posts.first { it.id == "p-seed-101" }
            likedPost.likedByViewer shouldBe true
            likedPost.likeCount shouldBe initialLikes + 1

            // Verify SQLite persistence directly
            h.sqlite.getEntityJson("posts", "p-seed-101").shouldNotBeNull() shouldContain "\"likedByViewer\":true"

            // Open detail & add comment
            h.viewModel.onOpenPostDetail("p-seed-101")
            val beforeComments = h.viewModel.plazaState.value.activeDetailComments.size
            h.viewModel.onCommentInputChange("我在四楼东侧窗台看到过类似收纳盒！")
            h.viewModel.onSubmitComment("p-seed-101")

            h.viewModel.plazaState.value.commentInput shouldBe ""
            h.viewModel.plazaState.value.activeDetailComments.size shouldBe beforeComments + 1
            h.viewModel.plazaState.value.activeDetailComments.last().content shouldBe "我在四楼东侧窗台看到过类似收纳盒！"
            h.viewModel.plazaState.value.activeDetailPost?.commentCount shouldBe initialPost.commentCount + 1
            h.sqlite.listPendingOutbox().shouldNotBeEmpty()
        }
    }

    @Test
    fun lostHeadphoneDemoPublishDispatchesSignalDiscoveryAndDeepLinksToMatchedPost() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val initialPostCount = h.viewModel.plazaState.value.posts.size
            h.viewModel.onFillLostHeadphoneDemo()
            h.viewModel.plazaState.value.composer.visible shouldBe true
            h.viewModel.plazaState.value.composer.topic shouldBe CampusTopic.LOST_AND_FOUND
            h.viewModel.plazaState.value.composer.content shouldContain "索尼"

            h.viewModel.onPublishPost()

            // Post prepended to Plaza
            h.viewModel.plazaState.value.composer.visible shouldBe false
            h.viewModel.plazaState.value.posts.size shouldBe initialPostCount + 1
            h.viewModel.plazaState.value.posts.first().content shouldContain "小猫贴纸"

            // Deterministic offline signal matcher inserted SIGNAL_DISCOVERY pointing to p-seed-101
            val discoveryReminder = h.viewModel.remindersState.value.reminders.firstOrNull {
                it.kind == ReminderKind.SIGNAL_DISCOVERY
            }.shouldNotBeNull()
            discoveryReminder.read shouldBe false
            discoveryReminder.target shouldBe ReminderTarget.PostDetail("p-seed-101")

            // Navigate to REMINDERS tab, then click the reminder to trigger Navigation 3 deep-link
            h.viewModel.onSelectTopTab(Deg26TopTab.REMINDERS)
            h.viewModel.currentTab.value shouldBe Deg26TopTab.REMINDERS

            h.viewModel.onOpenReminder(discoveryReminder)

            h.viewModel.currentTab.value shouldBe Deg26TopTab.PLAZA
            h.viewModel.navBackStack.current shouldBe Deg26NavRoute.PostDetail("p-seed-101")
            h.viewModel.plazaState.value.activeDetailPost?.id shouldBe "p-seed-101"
            h.viewModel.remindersState.value.reminders.first { it.id == discoveryReminder.id }.read shouldBe true
        }
    }

    @Test
    fun composerDraftLifecyclePersistsResumesAndDeletesInSqlite() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            h.viewModel.onOpenComposer()
            h.viewModel.onComposerTopicChange(CampusTopic.HELP)
            h.viewModel.onComposerContentChange("求借一把内六角扳手装人体工学椅，有偿请喝瑞幸！")
            h.viewModel.onCloseComposer(saveAsDraft = true)

            h.viewModel.plazaState.value.composer.visible shouldBe false
            val savedDraft = h.viewModel.profileState.value.drafts.firstOrNull {
                it.content.contains("内六角扳手")
            }.shouldNotBeNull()
            savedDraft.topic shouldBe CampusTopic.HELP
            h.sqlite.listDrafts().any { it.draftId == savedDraft.draftId } shouldBe true

            // Switch to ME tab and resume draft -> brings user to PLAZA with open populated composer
            h.viewModel.onSelectTopTab(Deg26TopTab.ME)
            h.viewModel.onResumeDraft(savedDraft)
            h.viewModel.currentTab.value shouldBe Deg26TopTab.PLAZA
            h.viewModel.plazaState.value.composer.visible shouldBe true
            h.viewModel.plazaState.value.composer.topic shouldBe CampusTopic.HELP
            h.viewModel.plazaState.value.composer.content shouldContain "内六角扳手"

            h.viewModel.onCloseComposer(saveAsDraft = false)
            h.viewModel.onDeleteDraft(savedDraft.draftId)
            h.viewModel.profileState.value.drafts.any { it.draftId == savedDraft.draftId } shouldBe false
            h.sqlite.listDrafts().any { it.draftId == savedDraft.draftId } shouldBe false
        }
    }

    @Test
    fun contactSellerOnUsedItemPostNavigatesToDirectSellerConversation() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val usedPost = h.viewModel.plazaState.value.posts.first { it.id == "p-seed-102" }
            usedPost.topic shouldBe CampusTopic.USED_ITEM

            h.viewModel.onContactSeller(usedPost)

            h.viewModel.currentTab.value shouldBe Deg26TopTab.MESSAGES
            val activeConvId = h.viewModel.messagesState.value.activeConversationId.shouldNotBeNull()
            h.viewModel.navBackStack.current shouldBe Deg26NavRoute.ChatThread(activeConvId)
            val activeConv = h.viewModel.messagesState.value.conversations.first { it.id == activeConvId }
            activeConv.kind shouldBe ConversationKind.DIRECT
            activeConv.peerUserId shouldBe "u-seller-408"
        }
    }

    @Test
    fun consentFirstDirectMessageRequestsSupportAcceptAndDecline() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val initialRequests = h.viewModel.messagesState.value.incomingRequests
            initialRequests.size shouldBe 2

            // Accept first request -> moves into active direct conversation with greeting message
            h.viewModel.onAcceptMessageRequest("req-seed-1")
            h.viewModel.messagesState.value.incomingRequests.map { it.id }.shouldContainExactly("req-seed-2")
            val openedConvId = h.viewModel.messagesState.value.activeConversationId.shouldNotBeNull()
            h.viewModel.messagesState.value.activeMessages.any { it.content.contains("165 打包") } shouldBe true
            h.viewModel.messagesState.value.conversations.any { it.id == openedConvId } shouldBe true

            // Decline second request -> removes cleanly
            h.viewModel.onDeclineMessageRequest("req-seed-2")
            h.viewModel.messagesState.value.incomingRequests shouldBe emptyList()
        }
    }

    @Test
    fun chatTextAndVoiceMessagesClearUnreadAndPersistWithClientMessageId() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            val unreadBefore = h.viewModel.messagesState.value.conversations
                .first { it.id == "conv-seed-badminton" }
                .unreadCount
            unreadBefore shouldBe 2

            h.viewModel.onOpenConversation("conv-seed-badminton")
            h.viewModel.messagesState.value.conversations
                .first { it.id == "conv-seed-badminton" }
                .unreadCount shouldBe 0

            val initialMsgCount = h.viewModel.messagesState.value.activeMessages.size

            // Send text message
            h.viewModel.onChatInputChange("今晚 19:30 我准时到体育馆 3 号场！")
            h.viewModel.onSendChatText()

            h.viewModel.messagesState.value.messageInput shouldBe ""
            h.viewModel.messagesState.value.activeMessages.size shouldBe initialMsgCount + 1
            val textMsg = h.viewModel.messagesState.value.activeMessages.last()
            textMsg.clientMessageId.shouldNotBeBlank()
            textMsg.content shouldBe "今晚 19:30 我准时到体育馆 3 号场！"

            // Record & send voice message via two-tap toggle
            h.viewModel.onToggleVoiceRecord()
            h.viewModel.messagesState.value.isRecordingVoice shouldBe true
            h.viewModel.onToggleVoiceRecord()
            h.viewModel.messagesState.value.isRecordingVoice shouldBe false

            h.viewModel.messagesState.value.activeMessages.size shouldBe initialMsgCount + 2
            val voiceMsg = h.viewModel.messagesState.value.activeMessages.last()
            voiceMsg.media.size shouldBe 1
            val audioDescriptor = voiceMsg.media.first()
            audioDescriptor.kind shouldBe MediaKind.AUDIO
            audioDescriptor.durationMillis shouldBe 3_000L

            // Audio playback state toggle
            h.viewModel.onTogglePlayAudio(audioDescriptor.objectKey)
            h.viewModel.messagesState.value.playingAudioKey shouldBe audioDescriptor.objectKey
            h.viewModel.onTogglePlayAudio(audioDescriptor.objectKey)
            h.viewModel.messagesState.value.playingAudioKey.shouldBeNull()
        }
    }

    @Test
    fun createInterestGroupEnforces20MemberCapAndOpensGroupThread() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            h.viewModel.onToggleCreateGroupSheet(true)
            h.viewModel.messagesState.value.createGroupSheetOpen shouldBe true
            h.viewModel.onNewGroupNameChange("2026秋招408刷题小群")
            h.viewModel.onCreateGroup()

            h.viewModel.messagesState.value.createGroupSheetOpen shouldBe false
            val newGroupId = h.viewModel.messagesState.value.activeConversationId.shouldNotBeNull()
            val createdGroup = h.viewModel.messagesState.value.conversations.first { it.id == newGroupId }
            createdGroup.kind shouldBe ConversationKind.GROUP
            createdGroup.title shouldBe "2026秋招408刷题小群"
            createdGroup.maxMembers shouldBe 20
            createdGroup.memberCount shouldBe 1

            // Hard 20-member cap check on repository
            val session = h.authSessionOrFail()
            val tooManyPeers = (1..20).map { "u-extra-$it" }
            shouldThrow<IllegalArgumentException> {
                h.repository.createGroup(
                    session = session,
                    profile = h.viewModel.profileState.value.profile,
                    name = "超限大群",
                    initialMemberIds = tooManyPeers,
                )
            }
        }
    }

    @Test
    fun appearanceSettingsPersistInSqliteAcrossViewModelInstances() = runTest {
        val sharedSqlite = KnotLocalSqlite(":memory:")
        val sharedVault = InMemoryClientSessionVault()
        try {
            val h1 = createHarness(sqlite = sharedSqlite, vault = sharedVault)
            h1.viewModel.onChangeSeed(KnotColorSeed.SAGE)
            h1.viewModel.appearance.value.seed shouldBe KnotColorSeed.SAGE
            h1.viewModel.onChangeSeed(KnotColorSeed.MONOCHROME)
            h1.viewModel.onToggleDarkMode(true)
            h1.viewModel.onToggleDynamicColor(false)

            h1.viewModel.appearance.value.seed shouldBe KnotColorSeed.MONOCHROME
            h1.viewModel.appearance.value.darkMode shouldBe true
            h1.viewModel.appearance.value.dynamicColor shouldBe false

            // Recreate ViewModel over the same SQLite database to verify persistence
            val h2 = createHarness(sqlite = sharedSqlite, vault = sharedVault)
            h2.viewModel.appearance.value.seed shouldBe KnotColorSeed.MONOCHROME
            h2.viewModel.appearance.value.darkMode shouldBe true
            h2.viewModel.appearance.value.dynamicColor shouldBe false
        } finally {
            sharedSqlite.close()
        }
    }

    @Test
    fun defaultAnonymousPreferencePropagatesToNewlyPublishedPosts() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            h.viewModel.profileState.value.profile.anonymousByDefault shouldBe false
            h.viewModel.onToggleDefaultAnonymous(true)
            h.viewModel.profileState.value.profile.anonymousByDefault shouldBe true

            h.viewModel.onOpenComposer()
            h.viewModel.plazaState.value.composer.anonymous shouldBe true
            h.viewModel.onComposerTopicChange(CampusTopic.RANT)
            h.viewModel.onComposerContentChange("深夜松江四期北门的烤冷面真是期末续命神器！")
            h.viewModel.onPublishPost()

            val latest = h.viewModel.plazaState.value.posts.first()
            latest.anonymous shouldBe true
            latest.authorAlias shouldBe "松江匿名同学"
        }
    }

    @Test
    fun profileEditingAndBlockUnblockAuthorFilteringWorkEndToEnd() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)

            h.viewModel.onStartEditProfile()
            h.viewModel.onEditNicknameChange("松江追风少年")
            h.viewModel.onEditInterestsChange("KMP, 羽毛球 摄影")
            h.viewModel.onSaveProfile()

            h.viewModel.profileState.value.editingProfile shouldBe false
            h.viewModel.profileState.value.profile.nickname shouldBe "松江追风少年"
            h.viewModel.profileState.value.profile.interests.shouldContainExactly("KMP", "羽毛球", "摄影")

            // Block author u-compiler -> hides p-seed-101 from Plaza
            h.viewModel.onBlockAuthor("u-compiler")
            h.viewModel.plazaState.value.posts.any { it.id == "p-seed-101" } shouldBe false
            h.viewModel.profileState.value.blockedUserIds shouldContain "u-compiler"

            // Unblock u-compiler -> restores p-seed-101
            h.viewModel.onUnblockUser("u-compiler")
            h.viewModel.plazaState.value.posts.any { it.id == "p-seed-101" } shouldBe true
            h.viewModel.profileState.value.blockedUserIds shouldNotContain "u-compiler"
        }
    }

    @Test
    fun signOutClearsSessionVaultAndResetsActiveUiStates() = runTest {
        createHarness().use { h ->
            h.viewModel.onSignInBuiltIn(Deg26BuiltInAccounts.PRIMARY.presetId)
            h.vault.load().shouldNotBeNull()

            h.viewModel.onSelectTopTab(Deg26TopTab.MESSAGES)
            h.viewModel.onOpenConversation("conv-seed-badminton")
            h.viewModel.messagesState.value.activeConversationId shouldBe "conv-seed-badminton"

            h.viewModel.onSignOut()

            h.vault.load().shouldBeNull()
            h.viewModel.authState.value.session.shouldBeNull()
            h.viewModel.currentTab.value shouldBe Deg26TopTab.PLAZA
            h.viewModel.messagesState.value.activeConversationId.shouldBeNull()
            h.viewModel.plazaState.value.posts shouldBe emptyList()
        }
    }

    private fun TestHarness.authSessionOrFail() =
        viewModel.authState.value.session.shouldNotBeNull()
}
