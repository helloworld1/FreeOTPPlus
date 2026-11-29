package org.fedorahosted.freeotp.uitest

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import androidx.test.rule.GrantPermissionRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.AuthMode
import org.fedorahosted.freeotp.ui.MainActivity
import org.fedorahosted.freeotp.ui.MainViewModel
import org.fedorahosted.freeotp.ui.components.UiTestTags
import org.fedorahosted.freeotp.ui.tokenlist.TokenCardConfig
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitStoredTokens
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTagDisplayed
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTextDisplayed
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTokenCardCount
import org.fedorahosted.freeotp.util.AppSessionManager
import org.fedorahosted.freeotp.util.AuthenticationUtil
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4ClassRunner::class)
class ConfigurationChangeTest {

    private val composeRule = createEmptyComposeRule()

    @get:Rule
    val ruleChain: RuleChain = RuleChain
        .outerRule(GrantPermissionRule.grant(Manifest.permission.CAMERA))
        .around(composeRule)

    private val context: Context
        get() = getInstrumentation().targetContext

    private fun string(resId: Int): String = context.getString(resId)

    @Before
    fun setUp() {
        AuthenticationUtil.hasScreenLockOverride = false
        AuthenticationUtil.hasStrongBiometricOverride = false
        AuthenticationUtil.authCallbackOverride = null
        AuthenticationUtil.appLaunchAuthCallbackOverride = null
        AuthenticationUtil.biometricCryptoCallbackOverride = null
        TokenCardConfig.hotpCooldownMsOverride = null
        resetAppState()
    }

    @After
    fun tearDown() {
        AuthenticationUtil.hasScreenLockOverride = null
        AuthenticationUtil.hasStrongBiometricOverride = null
        AuthenticationUtil.authCallbackOverride = null
        AuthenticationUtil.appLaunchAuthCallbackOverride = null
        AuthenticationUtil.biometricCryptoCallbackOverride = null
        TokenCardConfig.hotpCooldownMsOverride = null
        resetAppState()
    }

    private fun resetAppState() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.appSessionManager.timeoutDelayMs = AppSessionManager.DEFAULT_TIMEOUT_DELAY_MS
                activity.appSessionManager.elapsedRealtimeProvider = { android.os.SystemClock.elapsedRealtime() }
                activity.tokenCryptoManager.kdfIterationsOverride = 1_500
                runBlocking(Dispatchers.IO) {
                    if (activity.settings.authMode == AuthMode.TOKEN_ENCRYPTED && activity.tokenCryptoManager.isUnlocked()) {
                        runCatching { activity.tokenCryptoManager.disableTokenEncryption(AuthMode.NONE) }
                    }
                    activity.otpTokenDatabase.clearAllTables()
                }
                activity.settings.sharedPreferences.edit().clear().commit()
                activity.settings.refreshFlows()
                activity.appSessionManager.lockSession()
            }
        }
    }

    @Test
    fun testShareQrAndDeleteTokenDialogsSurviveRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var tokenId = 0L
            scenario.onActivity { activity ->
                tokenId = runBlocking(Dispatchers.IO) {
                    activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_TOTP_TOKEN_2)
                }
            }

            composeRule.awaitTokenCardCount(1)
            scenario.onActivity { activity ->
                activity.openShareQrDialog(tokenId)
            }
            composeRule.awaitTagDisplayed(UiTestTags.SHARE_QR_IMAGE)

            // Recreate Activity (simulating screen rotation) -> Share QR dialog remains visible
            scenario.recreate()
            composeRule.awaitTagDisplayed(UiTestTags.SHARE_QR_IMAGE)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            // Open Delete dialog -> recreate -> still visible and confirm deletes the token
            scenario.onActivity { activity ->
                activity.openDeleteTokenDialog(tokenId)
            }
            composeRule.awaitTagDisplayed(UiTestTags.DELETE_CONFIRM_BUTTON)

            scenario.recreate()
            composeRule.awaitTagDisplayed(UiTestTags.DELETE_CONFIRM_BUTTON)
            composeRule.onNodeWithTag(UiTestTags.DELETE_CONFIRM_BUTTON).performClick()

            awaitStoredTokens(scenario, expectedCount = 0)
            composeRule.awaitTokenCardCount(0)
        }
    }

    @Test
    fun testScannedQrAndLockedDeepLinkSurviveRecreationWithoutLeakingSecretToSavedState() {
        val scannedUri = Uri.parse("otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub")
        val lockedDeepLinkSecret = "MFRGGZDFMZTWQ2LKNNWG23Q"
        val lockedDeepLinkUri = Uri.parse(
            "otpauth://totp/GitLab:bob@example.com?secret=$lockedDeepLinkSecret&issuer=GitLab"
        )

        // Part 1: Unlocked QR scan confirmation survives Activity recreation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.onQrCodeScanned(scannedUri)
            }
            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_ISSUER)
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_ISSUER).assertTextEquals("GitHub")

            scenario.recreate()
            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_ISSUER)
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_ISSUER).assertTextEquals("GitHub")
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            val tokens = awaitStoredTokens(scenario, expectedCount = 1)
            assertThat(tokens.single().issuer).isEqualTo("GitHub")

            // Enable TOKEN_ENCRYPTED mode and lock session for Part 2
            scenario.onActivity { activity ->
                activity.tokenCryptoManager.kdfIterationsOverride = 1_500
                runBlocking {
                    val setup = activity.tokenCryptoManager.deriveSetupMaterial("vaultKey99".toCharArray())
                    activity.tokenCryptoManager.enableTokenEncryption(setup, null)
                    setup.clear()
                }
                activity.appSessionManager.lockSession()
            }
        }

        // Part 2: Deep link received while locked is NOT written to onSaveInstanceState Bundle,
        // scrubs Activity.intent, preserves half-typed unlock key across rotation, and opens Add dialog after unlock
        val deepLinkIntent = Intent(Intent.ACTION_VIEW, lockedDeepLinkUri).apply {
            setClass(context, MainActivity::class.java)
        }
        ActivityScenario.launch<MainActivity>(deepLinkIntent).use { scenario ->
            composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_INPUT)

            scenario.onActivity { activity ->
                activity.tokenCryptoManager.kdfIterationsOverride = 1_500
                assertThat(
                    MainActivity::class.java.declaredMethods.none { it.name == "onSaveInstanceState" }
                ).isTrue()
                assertThat(activity.viewModel.peekPendingDeepLinkUri()).isEqualTo(lockedDeepLinkUri)
            }

            // Type passphrase before rotation, rotate, and unlock without re-typing!
            composeRule.onNodeWithTag(UiTestTags.SECURE_KEY_INPUT).performTextReplacement("vaultKey99")
            scenario.recreate()
            scenario.onActivity { recreated ->
                recreated.tokenCryptoManager.kdfIterationsOverride = 1_500
            }

            composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_INPUT)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_ISSUER)
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_ISSUER).assertTextEquals("GitLab")
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            val tokens = awaitStoredTokens(scenario, expectedCount = 2)
            assertThat(tokens.map { it.issuer }).containsExactly("GitLab", "GitHub").inOrder()

            // Also verify full Activity onSaveInstanceState Bundle never serializes any secret or otpauth URI
            scenario.onActivity { activity ->
                activity.viewModel.stagePendingDeepLinkUri(lockedDeepLinkUri)
                val outState = Bundle()
                activity.saveInstanceStateForTest(outState)
                assertThat(outState.toString()).doesNotContain(lockedDeepLinkSecret)
                assertThat(outState.toString()).doesNotContain("otpauth")
                activity.viewModel.stagePendingDeepLinkUri(null)
            }
        }
    }

    @Test
    fun testBackupImportDialogModeAndTypedPasswordSurviveRecreation() {
        val backupFile = File(context.cacheDir, "config_change_encrypted_backup.json")
        backupFile.delete()

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.tokenCryptoManager.kdfIterationsOverride = 1_500
                    runBlocking(Dispatchers.IO) {
                        activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_TOTP_TOKEN_2)
                        val setup = activity.tokenCryptoManager.deriveSetupMaterial("backupPass42".toCharArray())
                        try {
                            activity.importFromUtil.exportJsonFile(
                                uri = backupFile.toUri(),
                                encrypt = true,
                                backupSetupMaterial = setup,
                            )
                        } finally {
                            setup.clear()
                        }
                        activity.otpTokenDatabase.clearAllTables()
                        activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_HOTP_TOKEN_1)
                    }
                }

                composeRule.awaitTokenCardCount(1)
                scenario.onActivity { activity ->
                    activity.onDocumentPicked(MainActivity.DocumentAction.IMPORT_JSON, backupFile.toUri())
                }

                composeRule.awaitTagDisplayed(UiTestTags.IMPORT_MODE_REPLACE_ALL_RADIO)
                composeRule.onNodeWithTag(UiTestTags.IMPORT_MODE_REPLACE_ALL_RADIO).performClick()
                composeRule.onNodeWithTag(UiTestTags.SECURE_KEY_INPUT).performTextReplacement("backupPass42")

                // Rotate Activity -> selected REPLACE_ALL mode and typed password both survive!
                scenario.recreate()

                composeRule.awaitTagDisplayed(UiTestTags.IMPORT_MODE_REPLACE_ALL_RADIO)
                composeRule.onNodeWithTag(UiTestTags.IMPORT_MODE_REPLACE_ALL_RADIO).assertIsSelected()
                composeRule.awaitTagDisplayed(UiTestTags.REPLACE_WARNING_TEXT)
                composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

                val restored = awaitStoredTokens(scenario, expectedCount = 1)
                assertThat(restored.single().label).isEqualTo(TestData.OTP_TOTP_TOKEN_2.label)
                composeRule.awaitTextDisplayed(string(R.string.import_succeeded_text))
            }
        } finally {
            backupFile.delete()
        }
    }

    @Test
    fun testSetExportEncryptionKeySurvivesRecreationAndCancelDeletesEmptyTargetFile() {
        val targetFile = File(context.cacheDir, "orphan_zero_byte_export.json")
        targetFile.writeBytes(ByteArray(0))
        assertThat(targetFile.exists()).isTrue()
        assertThat(targetFile.length()).isEqualTo(0L)

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    runBlocking(Dispatchers.IO) {
                        activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_TOTP_TOKEN_2)
                    }
                    activity.viewModel.pendingExportEncrypted = true
                    activity.onDocumentPicked(MainActivity.DocumentAction.EXPORT_JSON, targetFile.toUri())
                }

                composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_INPUT)
                composeRule.onNodeWithTag(UiTestTags.SECURE_KEY_INPUT).performTextReplacement("123")
                composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()
                composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_ERROR)

                // Recreate Activity -> dialog and validation error survive; target file still exists while open
                scenario.recreate()
                composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_ERROR)
                assertThat(targetFile.exists()).isTrue()

                // Dismissing/cancelling deletes the empty 0-byte placeholder file
                composeRule.onNodeWithTag(UiTestTags.DIALOG_NEGATIVE_BUTTON).performClick()
                composeRule.waitUntil(5_000L) {
                    !targetFile.exists()
                }
                assertThat(targetFile.exists()).isFalse()
            }
        } finally {
            targetFile.delete()
        }
    }

    @Test
    fun testEditRevealedSecretAndExpiredHotpCooldownSurviveRecreation() {
        TokenCardConfig.hotpCooldownMsOverride = 200L

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var hotpId = 0L
            scenario.onActivity { activity ->
                hotpId = runBlocking(Dispatchers.IO) {
                    activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_HOTP_TOKEN_1)
                }
            }

            composeRule.awaitTokenCardCount(1)
            val cardTag = UiTestTags.tokenCardTag(hotpId)
            val counterContainerTag = UiTestTags.tokenCounterContainerTag(hotpId)

            // Tap HOTP card -> # Counter enters 200ms cooldown; wait for cooldown to finish, then recreate
            composeRule.onNodeWithTag(cardTag).performClick()
            composeRule.waitUntil(3_000L) {
                runCatching {
                    composeRule.onNodeWithTag(counterContainerTag).assertIsEnabled()
                    true
                }.getOrDefault(false)
            }

            // Recreating after cooldown elapsed must NOT re-disable # Counter into a fresh cooldown,
            // while tapping the already-revealed card body copies without incrementing the counter.
            scenario.recreate()
            composeRule.awaitTagDisplayed(cardTag)
            val afterRotateCounterBeforeClick = runBlocking {
                var current = 0L
                scenario.onActivity { act ->
                    current = runBlocking { act.otpTokenDatabase.otpTokenDao().get(hotpId).first()!!.counter }
                }
                current
            }
            composeRule.onNodeWithTag(cardTag).performClick()
            composeRule.waitForIdle()
            val counterAfterRevealedCardTap = runBlocking {
                var current = 0L
                scenario.onActivity { act ->
                    current = runBlocking { act.otpTokenDatabase.otpTokenDao().get(hotpId).first()!!.counter }
                }
                current
            }
            assertThat(counterAfterRevealedCardTap).isEqualTo(afterRotateCounterBeforeClick)

            composeRule.onNodeWithTag(counterContainerTag).assertIsEnabled().performClick()
            composeRule.waitUntil(3_000L) {
                var next = 0L
                scenario.onActivity { act ->
                    next = runBlocking { act.otpTokenDatabase.otpTokenDao().get(hotpId).first()!!.counter }
                }
                next == afterRotateCounterBeforeClick + 1L
            }

            // Navigate to EditTokenScreen, edit HOTP counter draft + reveal secret, recreate -> both survive without secret Bundle leak
            scenario.onActivity { activity ->
                activity.navigateToEditToken(hotpId)
            }
            composeRule.awaitTagDisplayed(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
            composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
                .performScrollTo()
                .performTextReplacement("42")
            composeRule.awaitTagDisplayed(UiTestTags.DETAIL_SECRET)
            composeRule.onNodeWithTag(UiTestTags.DETAIL_SECRET)
                .performScrollTo()
                .performClick()
            composeRule.onNodeWithTag(UiTestTags.DETAIL_SECRET)
                .assertTextEquals(TestData.OTP_HOTP_TOKEN_1.secret)

            scenario.recreate()
            composeRule.awaitTagDisplayed(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
            composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
                .performScrollTo()
                .assertTextEquals("42")
            composeRule.awaitTagDisplayed(UiTestTags.DETAIL_SECRET)
            composeRule.onNodeWithTag(UiTestTags.DETAIL_SECRET)
                .performScrollTo()
                .assertTextEquals(TestData.OTP_HOTP_TOKEN_1.secret)

            scenario.onActivity { activity ->
                val outState = Bundle()
                activity.saveInstanceStateForTest(outState)
                assertThat(outState.toString()).doesNotContain(TestData.OTP_HOTP_TOKEN_1.secret)
            }
        }
    }

    @Test
    fun testPendingDocumentResultQueuedWhileLockedSurvivesRecreationAndRunsAfterUnlock() {
        val importFile = File(context.cacheDir, "pending_doc_after_rotate.json")
        importFile.delete()

        try {
            var fakeNow = 10_000L
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var initialActivity: MainActivity
                scenario.onActivity { activity ->
                    initialActivity = activity
                    activity.appSessionManager.elapsedRealtimeProvider = { fakeNow }
                    activity.tokenCryptoManager.kdfIterationsOverride = 1_500
                    runBlocking(Dispatchers.IO) {
                        activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_TOTP_TOKEN_2)
                        activity.importFromUtil.exportJsonFile(importFile.toUri(), encrypt = false)
                        activity.otpTokenDatabase.clearAllTables()
                    }
                    runBlocking {
                        val setup = activity.tokenCryptoManager.deriveSetupMaterial("unlockDoc1".toCharArray())
                        activity.tokenCryptoManager.enableTokenEncryption(setup, null)
                        setup.clear()
                    }
                    activity.appSessionManager.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
                }

                // Simulate long SAF picker session causing timeout
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                fakeNow = 200_000L
                getInstrumentation().runOnMainSync {
                    initialActivity.onDocumentPicked(MainActivity.DocumentAction.IMPORT_JSON, importFile.toUri())
                }
                assertThat(initialActivity.tokenCryptoManager.isUnlocked()).isFalse()

                // Resume onto unlock dialog, rotate screen while locked, then unlock -> BackupImportDialog opens!
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_INPUT)
                scenario.recreate()
                scenario.onActivity { recreated ->
                    recreated.tokenCryptoManager.kdfIterationsOverride = 1_500
                }

                composeRule.awaitTagDisplayed(UiTestTags.SECURE_KEY_INPUT)
                composeRule.onNodeWithTag(UiTestTags.SECURE_KEY_INPUT).performTextReplacement("unlockDoc1")
                composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

                // Queued IMPORT_JSON document result survived rotation and opens BackupImportDialog!
                composeRule.awaitTagDisplayed(UiTestTags.IMPORT_MODE_APPEND_RADIO)
                composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

                val imported = awaitStoredTokens(scenario, expectedCount = 1)
                assertThat(imported.single().label).isEqualTo(TestData.OTP_TOTP_TOKEN_2.label)
            }
        } finally {
            importFile.delete()
        }
    }

    private fun MainActivity.saveInstanceStateForTest(outState: Bundle) {
        getInstrumentation().callActivityOnSaveInstanceState(this, outState)
    }
}
