package org.fedorahosted.freeotp.uitest

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.rules.activityScenarioRule
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import androidx.test.rule.GrantPermissionRule
import com.google.common.truth.Truth.assertThat
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.fedorahosted.freeotp.R
import org.fedorahosted.freeotp.data.AuthMode
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.fedorahosted.freeotp.ui.MainActivity
import org.fedorahosted.freeotp.ui.MainViewModel
import org.fedorahosted.freeotp.ui.components.UiTestTags
import org.fedorahosted.freeotp.ui.navigation.FreeOtpDestination
import org.fedorahosted.freeotp.ui.scan.ScanTokenConfig
import org.fedorahosted.freeotp.ui.tokenlist.TokenCardConfig
import org.fedorahosted.freeotp.uitest.TestWaitUtil.assertCardAtPositionHasText
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitNodeDisplayed
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTagDisplayed
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTextDisplayed
import org.fedorahosted.freeotp.uitest.TestWaitUtil.awaitTokenCardCount
import org.fedorahosted.freeotp.uitest.TestWaitUtil.clickCardAtPosition
import org.fedorahosted.freeotp.uitest.TestWaitUtil.openAddTokenFromFab
import org.fedorahosted.freeotp.uitest.TestWaitUtil.openOverflowMenu
import org.fedorahosted.freeotp.util.AuthenticationUtil
import org.fedorahosted.freeotp.util.COPY_TO_CLIPBOARD_KEY
import org.fedorahosted.freeotp.util.COPY_TO_CLIPBOARD_MODE_KEY
import org.fedorahosted.freeotp.util.ClipboardUtil
import org.fedorahosted.freeotp.util.CopyToClipboardMode
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4ClassRunner::class)
class MainActivityTest {
    private val composeRule = createEmptyComposeRule()
    private val activityRule = activityScenarioRule<MainActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain
        .outerRule(GrantPermissionRule.grant(Manifest.permission.CAMERA))
        .around(composeRule)
        .around(activityRule)

    @Before
    fun setUp() {
        AuthenticationUtil.hasScreenLockOverride = null
        AuthenticationUtil.appLaunchAuthCallbackOverride = null
        TokenCardConfig.hotpCooldownMsOverride = null
        ScanTokenConfig.simulatedQrTextForTest = null
        activityRule.scenario.onActivity { activity ->
            activity.pickQrImageLauncherOverride = null
            runBlocking {
                activity.otpTokenDatabase.otpTokenDao().deleteAll()
            }
            activity.settings.selectedCategory = null
            activity.settings.authMode = AuthMode.NONE
            activity.settings.copyToClipboardMode = CopyToClipboardMode.ON_REVEAL
            activity.appSessionManager.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
        }
    }

    private fun string(resId: Int): String =
        getInstrumentation().targetContext.getString(resId)

    @Test
    fun testListing() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)
        composeRule.assertCardAtPositionHasText(0, "github.com")
        composeRule.assertCardAtPositionHasText(0, "github account 1")
        composeRule.assertCardAtPositionHasText(1, "microsoft.com")
        composeRule.assertCardAtPositionHasText(1, "microsoft account 1")
    }

    @Test
    fun testInsertToken() {
        composeRule.openAddTokenFromFab()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("issuer1")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("account1")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT).performTextReplacement("abcd5432")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "issuer1")
        composeRule.assertCardAtPositionHasText(0, "account1")
    }

    @Test
    fun testInsertTokenWithoutIssuer() {
        composeRule.openAddTokenFromFab()

        composeRule.awaitTagDisplayed(UiTestTags.LABEL_INPUT)
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("account_no_issuer")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT).performTextReplacement("abcd5432")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "account_no_issuer")
    }

    @Test
    fun testEditTokenRemoveIssuer() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.edit)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.awaitTokenCardCount(2)
        composeRule.assertCardAtPositionHasText(0, "github account 1")

        // Reopen Edit screen and verify Save/Restore start disabled for null issuer
        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.edit)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun testEditToken() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.edit)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("new issuer")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("new account")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).performClick()

        composeRule.awaitTokenCardCount(2)
        composeRule.assertCardAtPositionHasText(0, "new issuer")
        composeRule.assertCardAtPositionHasText(0, "new account")
    }

    @Test
    fun testDeleteToken() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.delete)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.DELETE_CONFIRM_BUTTON)
        composeRule.onNodeWithTag(UiTestTags.DELETE_CONFIRM_BUTTON).performClick()

        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "microsoft.com")
        composeRule.assertCardAtPositionHasText(0, "microsoft account 1")
    }

    @Test
    fun testDeleteTokenWithoutIssuer() {
        activityRule.scenario.onActivity { activity ->
            runBlocking {
                activity.otpTokenDatabase.otpTokenDao().insert(
                    TestData.OTP_TOTP_TOKEN_2.copy(id = 1, ordinal = 1, issuer = null)
                )
            }
        }

        composeRule.awaitTokenCardCount(1)
        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.delete)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.DELETE_ISSUER)
        composeRule.onNodeWithTag(UiTestTags.DELETE_ISSUER).assertTextEquals("microsoft account 1")
        composeRule.onNodeWithTag(UiTestTags.DELETE_CONFIRM_BUTTON).performClick()

        composeRule.awaitTokenCardCount(0)
    }

    @Test
    fun testTokenClickRevealHotp() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        // HOTP token (id=1) shows counter "0"; TOTP token (id=2) omits counter badge
        composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
            .assertTextEquals("0")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(2L), useUnmergedTree = true)
            .assertDoesNotExist()

        // Tap HOTP token -> reveals RFC 4226 counter=0 code ("047 701") AND increments counter badge live to "1"
        composeRule.clickCardAtPosition(0)
        composeRule.assertCardAtPositionHasText(0, "047 701")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
            .assertTextEquals("1")

        // Open Edit screen and verify Counter matches "1"
        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
        composeRule.onNodeWithText(string(R.string.edit)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
            .performScrollTo()
            .assertTextEquals("1")
    }

    @Test
    fun testAddHotpTokenWithCustomCounterAndIncrementOnUse() {
        composeRule.openAddTokenFromFab()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("RFC4226")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("alice@example.com")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT)
            .performTextReplacement("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        composeRule.onNodeWithTag(UiTestTags.TYPE_HOTP_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.awaitTagDisplayed(UiTestTags.COUNTER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.COUNTER_INPUT)
            .performScrollTo()
            .performTextReplacement("5")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON)
            .assertIsEnabled()
            .performClick()

        composeRule.awaitTokenCardCount(1)
        val insertedId = runBlocking {
            var id = 1L
            activityRule.scenario.onActivity { activity ->
                id = runBlocking { activity.otpTokenDatabase.otpTokenDao().getAll().first().single().id }
            }
            id
        }
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(insertedId), useUnmergedTree = true)
            .assertTextEquals("5")

        composeRule.clickCardAtPosition(0)

        // RFC 4226 Appendix D Count=5 code is "254 676", and counter advances to "6"
        composeRule.assertCardAtPositionHasText(0, "254 676")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(insertedId), useUnmergedTree = true)
            .assertTextEquals("6")
    }

    @Test
    fun testSearchToken() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        composeRule.onNodeWithTag(UiTestTags.SEARCH_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.SEARCH_FIELD)
        composeRule.onNodeWithTag(UiTestTags.SEARCH_FIELD).performTextReplacement("Microsoft")
        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "microsoft.com")
        composeRule.assertCardAtPositionHasText(0, "microsoft account 1")
        composeRule.clickCardAtPosition(0)

        // Collapsing search clears query and restores full list
        composeRule.onNodeWithTag(UiTestTags.SEARCH_COLLAPSE_BUTTON).performClick()
        composeRule.awaitTokenCardCount(2)
    }

    @Test
    fun testExternalTokenLinkConfirmationAccept() {
        activityRule.scenario.close()
        val context = getInstrumentation().targetContext
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("otpauth://totp/GitHub:alice@example.com?secret=JBSWY3DPEHPK3PXP")
        ).setClass(context, MainActivity::class.java)

        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                runBlocking {
                    assertThat(activity.otpTokenDatabase.otpTokenDao().getAll().first()).isEmpty()
                }
            }

            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("GitHub", substring = true)
            composeRule.awaitTextDisplayed("alice@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_ISSUER).assertIsDisplayed()
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_LABEL).assertIsDisplayed()

            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            composeRule.awaitTokenCardCount(1)
            composeRule.assertCardAtPositionHasText(0, "GitHub")
            composeRule.assertCardAtPositionHasText(0, "alice@example.com")
        }
    }

    @Test
    fun testExternalTokenLinkConfirmationCancel() {
        activityRule.scenario.close()
        val context = getInstrumentation().targetContext
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("otpauth://totp/bob@example.com?secret=JBSWY3DPEHPK3PXP")
        ).setClass(context, MainActivity::class.java)

        ActivityScenario.launch<MainActivity>(intent).use {
            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("bob@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_ISSUER).assertIsDisplayed()
            composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_LABEL).assertDoesNotExist()
            composeRule.onNodeWithTag(UiTestTags.DIALOG_NEGATIVE_BUTTON).performClick()
            composeRule.awaitTokenCardCount(0)
        }
    }

    @Test
    fun testBuiltInIconPickerInAddTokenSelectsIconAndSaves() {
        composeRule.openAddTokenFromFab()

        composeRule.awaitTagDisplayed(UiTestTags.TOKEN_AVATAR_BUTTON)
        composeRule.onNodeWithTag(UiTestTags.TOKEN_AVATAR_BUTTON).performClick()
        composeRule.awaitTextDisplayed(string(R.string.choose_builtin_icon))
        composeRule.onNodeWithText(string(R.string.choose_builtin_icon)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ICON_SEARCH_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ICON_SEARCH_INPUT).performTextReplacement("GitHub")
        composeRule.awaitTagDisplayed(UiTestTags.builtInIconItemTag("GitHub"))
        composeRule.onNodeWithTag(UiTestTags.builtInIconItemTag("GitHub")).performClick()

        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("CustomGitService")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("dev@custom.example")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT).performTextReplacement("JBSWY3DPEHPK3PXP")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).performClick()

        val saved = TestWaitUtil.awaitStoredTokens(activityRule.scenario, 1).single()
        assertThat(saved.imagePath).isEqualTo("builtin:GitHub")
    }

    @Test
    fun testAppTitleStaysSingleLineOnNarrowScreenWithAllToolbarActions() {
        AuthenticationUtil.hasScreenLockOverride = true
        try {
            for (widthDp in listOf(320, 280)) {
                activityRule.scenario.onActivity { activity ->
                    // Show all 4 TopAppBar action buttons (Search, Filter, Quit & Lock, Overflow)
                    activity.appSessionManager.prepareAuthenticatedSession()
                    activity.settings.authMode = AuthMode.APP_LAUNCH
                    activity.appSessionManager.setAuthState(MainViewModel.AuthState.AUTHENTICATED)

                    val content = activity.findViewById<View>(android.R.id.content)
                    val params = content.layoutParams
                    params.width = (widthDp * activity.resources.displayMetrics.density).toInt()
                    content.layoutParams = params
                }
                composeRule.waitForIdle()
                composeRule.awaitTagDisplayed(UiTestTags.APP_TITLE)
                composeRule.onNodeWithTag(UiTestTags.QUIT_AND_LOCK_BUTTON).assertIsDisplayed()

                val results = mutableListOf<TextLayoutResult>()
                composeRule.onNodeWithTag(UiTestTags.APP_TITLE)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                        action(results)
                    }
                assertThat(results).isNotEmpty()
                assertThat(results.single().lineCount).isEqualTo(1)
            }
        } finally {
            AuthenticationUtil.hasScreenLockOverride = null
            activityRule.scenario.onActivity { activity ->
                activity.settings.authMode = AuthMode.NONE
                activity.appSessionManager.setAuthState(MainViewModel.AuthState.AUTHENTICATED)
                val content = activity.findViewById<View>(android.R.id.content)
                val params = content.layoutParams
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                content.layoutParams = params
            }
        }
    }

    @Test
    fun testOverflowMenuLeadingIconsAndCopyToClipboardModesForTotpAndHotp() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        // 1. Verify Scan QR Code & Add Token & Theme are absent from root overflow menu, and verify leading-icon alignment
        composeRule.openOverflowMenu()
        composeRule.awaitTextDisplayed(string(R.string.visual))
        composeRule.onNodeWithText(string(R.string.scan_qr_code)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.add_token)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.theme)).assertDoesNotExist()

        val referenceLeftPx = composeRule
            .onNodeWithText(string(R.string.import_text), useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        val menuLeftPx = composeRule
            .onNodeWithTag(UiTestTags.OVERFLOW_MENU)
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        val density = getInstrumentation().targetContext.resources.displayMetrics.density
        assertThat(referenceLeftPx - menuLeftPx).isAtLeast(40f * density)

        for (labelRes in listOf(
            R.string.export_text,
            R.string.sort,
            R.string.visual,
            R.string.authentication_mode,
            R.string.copy_to_clipboard,
            R.string.about_freeotp,
        )) {
            val itemTextLeftPx = composeRule
                .onNodeWithText(string(labelRes), useUnmergedTree = true)
                .fetchSemanticsNode()
                .boundsInRoot
                .left
            assertThat(itemTextLeftPx).isWithin(2f).of(referenceLeftPx)
        }

        // 2. Verify legacy boolean false -> Off radio selected in submenu
        activityRule.scenario.onActivity { activity ->
            activity.settings.sharedPreferences.edit()
                .remove(COPY_TO_CLIPBOARD_MODE_KEY)
                .putBoolean(COPY_TO_CLIPBOARD_KEY, false)
                .commit()
            activity.settings.refreshFlows()
        }
        composeRule.onNodeWithText(string(R.string.copy_to_clipboard)).performClick()
        composeRule.awaitNodeDisplayed(copyRadioMatcher(R.string.copy_to_clipboard_off))
        composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_off)).assertIsSelected()
        composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_on_reveal)).assertIsNotSelected()
        composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_tap_revealed)).assertIsNotSelected()

        // 3. Select "Off": revealing or re-tapping TOTP never copies to clipboard
        setClipboardSentinel("SENTINEL_OFF")
        composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_off)).performClick()
        composeRule.clickCardAtPosition(1)
        composeRule.waitForIdle()
        assertThat(readClipboardText()).isEqualTo("SENTINEL_OFF")
        composeRule.clickCardAtPosition(1)
        composeRule.waitForIdle()
        assertThat(readClipboardText()).isEqualTo("SENTINEL_OFF")

        // Reset revealed codes before testing "On reveal"
        activityRule.scenario.onActivity { activity ->
            activity.clearActiveTokenCodes()
        }
        composeRule.assertCardAtPositionHasText(1, "--- ---")

        // 4. Select "On reveal": first tap on hidden HOTP (id=1, counter=0 -> "047 701") reveals AND copies immediately
        setClipboardSentinel("SENTINEL_ON_REVEAL")
        composeRule.openOverflowMenu()
        composeRule.onNodeWithText(string(R.string.copy_to_clipboard)).performClick()
        composeRule.awaitNodeDisplayed(copyRadioMatcher(R.string.copy_to_clipboard_on_reveal))
        composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_on_reveal)).performClick()

        composeRule.clickCardAtPosition(0)
        composeRule.assertCardAtPositionHasText(0, "047 701")
        composeRule.waitUntil(5_000L) { readClipboardText() == "047701" }
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
            .assertTextEquals("1")

        // Hide active codes before testing "Tap revealed code"
        activityRule.scenario.onActivity { activity ->
            activity.clearActiveTokenCodes()
        }
        composeRule.assertCardAtPositionHasText(0, "--- ---")
        composeRule.assertCardAtPositionHasText(1, "--- ---")

        // 5. Select "Tap revealed code":
        //    - First tap on HOTP (counter=1 -> 2) reveals code & advances counter to "2", WITHOUT copying
        //    - Counter badge is disabled during HOTP cooldown, while immediate second tap on card body copies without advancing
        //    - After cooldown elapses, tapping the "# Counter" badge advances HOTP to counter "3" and reveals next code,
        //      and tapping the card body copies that newly advanced HOTP code
        TokenCardConfig.hotpCooldownMsOverride = 600L
        try {
            setClipboardSentinel("SENTINEL_TAP_REVEALED")
            composeRule.openOverflowMenu()
            composeRule.onNodeWithText(string(R.string.copy_to_clipboard)).performClick()
            composeRule.awaitNodeDisplayed(copyRadioMatcher(R.string.copy_to_clipboard_tap_revealed))
            composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_tap_revealed)).performClick()

            composeRule.clickCardAtPosition(0)
            val formattedSixDigitRegex = Regex("\\b(\\d{3}) (\\d{3})\\b")
            var revealedHotpRaw = ""
            composeRule.waitUntil(5_000L) {
                val texts = composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST)
                    .onChildren()[0]
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.joinToString(" ") { it.text }
                    .orEmpty()
                val match = formattedSixDigitRegex.find(texts)
                if (match != null) {
                    revealedHotpRaw = match.groupValues[1] + match.groupValues[2]
                    true
                } else {
                    false
                }
            }
            assertThat(revealedHotpRaw).isNotEqualTo("047701")
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("2")
            composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L))
                .assertIsNotEnabled()
            assertThat(readClipboardText()).isEqualTo("SENTINEL_TAP_REVEALED")

            // Immediate second tap (while counter badge is still in cooldown) copies without incrementing counter
            composeRule.clickCardAtPosition(0)
            composeRule.waitUntil(5_000L) { readClipboardText() == revealedHotpRaw }
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("2")

            // Wait for HOTP cooldown to finish, then tap the "# Counter" badge to advance to counter "3"
            composeRule.waitUntil(5_000L) {
                runCatching {
                    composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L)).assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L)).performClick()

            var advancedHotpRaw = ""
            composeRule.waitUntil(5_000L) {
                val texts = composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST)
                    .onChildren()[0]
                    .fetchSemanticsNode()
                    .config
                    .getOrNull(SemanticsProperties.Text)
                    ?.joinToString(" ") { it.text }
                    .orEmpty()
                val match = formattedSixDigitRegex.find(texts)
                val candidate = match?.let { it.groupValues[1] + it.groupValues[2] }.orEmpty()
                if (candidate.isNotEmpty() && candidate != revealedHotpRaw) {
                    advancedHotpRaw = candidate
                    true
                } else {
                    false
                }
            }
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("3")
            // Advancing via "# Counter" in Tap revealed mode does not overwrite clipboard until card is tapped
            assertThat(readClipboardText()).isEqualTo(revealedHotpRaw)

            // Tapping the revealed card body now copies the newly advanced HOTP code without incrementing past "3"
            composeRule.clickCardAtPosition(0)
            composeRule.waitUntil(5_000L) { readClipboardText() == advancedHotpRaw }
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("3")
        } finally {
            TokenCardConfig.hotpCooldownMsOverride = null
        }

        // Also verify TOTP in "Tap revealed code" mode: first tap reveals without copying, second tap copies
        setClipboardSentinel("SENTINEL_TOTP")
        composeRule.clickCardAtPosition(1)
        composeRule.waitForIdle()
        assertThat(readClipboardText()).isEqualTo("SENTINEL_TOTP")

        composeRule.clickCardAtPosition(1)
        composeRule.waitUntil(5_000L) {
            val clip = readClipboardText()
            clip != null && clip != "SENTINEL_TOTP" && clip.length == 6 && clip.all { it.isDigit() }
        }
    }

    @Test
    fun testMultiFunctionFabMenuAddTokenScanQrAndDismiss() {
        populateTestData()
        composeRule.awaitTokenCardCount(2)

        // 1. Collapsed initial state
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsNotSelected()
            .assertContentDescriptionEquals(string(R.string.add))
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_SCRIM).assertDoesNotExist()

        // 2. Tap FAB to expand Material 3 FAB menu; verify vertical stacking & trailing alignment
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_ADD_TOKEN_ITEM)
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)

        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON)
            .assertIsSelected()
            .assertContentDescriptionEquals(string(R.string.cancel_text))
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM)
            .assertTextEquals(string(R.string.add_token))
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM)
            .assertTextEquals(string(R.string.paste_key_uri))
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM)
            .assertTextEquals(string(R.string.scan_qr_code))

        val fabBounds = composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).fetchSemanticsNode().boundsInRoot
        val scanItemBounds = composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).fetchSemanticsNode().boundsInRoot
        val pasteItemBounds = composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).fetchSemanticsNode().boundsInRoot
        val addItemBounds = composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).fetchSemanticsNode().boundsInRoot

        assertThat(addItemBounds.bottom).isLessThan(pasteItemBounds.top)
        assertThat(pasteItemBounds.bottom).isLessThan(scanItemBounds.top)
        assertThat(scanItemBounds.bottom).isLessThan(fabBounds.top)
        assertThat(scanItemBounds.right).isWithin(2f).of(fabBounds.right)
        assertThat(pasteItemBounds.right).isWithin(2f).of(fabBounds.right)
        assertThat(addItemBounds.right).isWithin(2f).of(fabBounds.right)

        // 3. Tapping outside on scrim (directly over card 0) dismisses menu WITHOUT revealing card 0
        val card0Center = composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST)
            .onChildren()[0]
            .fetchSemanticsNode()
            .boundsInRoot
            .center
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_SCRIM)
            .performTouchInput { click(Offset(card0Center.x, card0Center.y)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).assertIsNotSelected()
        composeRule.assertCardAtPositionHasText(0, "--- ---")

        // 4. Pressing system Back collapses the expanded FAB menu without leaving TokenListScreen
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_ADD_TOKEN_ITEM)
        activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).assertIsNotSelected()
        activityRule.scenario.onActivity { activity ->
            assertThat(activity.currentRoute()).isEqualTo(FreeOtpDestination.TOKEN_LIST)
        }

        // 5. Tapping the expanded toggle (close) button collapses the FAB menu
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).assertIsNotSelected()

        // 6. Selecting "Add Token" from FAB menu navigates to AddTokenScreen and returns collapsed
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_ADD_TOKEN_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("FabIssuer")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("FabAccount")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT).performTextReplacement("JBSWY3DPEHPK3PXP")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).performClick()

        composeRule.awaitTokenCardCount(3)
        composeRule.assertCardAtPositionHasText(0, "FabIssuer")
        composeRule.onNodeWithTag(UiTestTags.FAB_ADD_TOKEN_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).assertIsNotSelected()

        // 7. Selecting "Scan QR Code" from FAB menu navigates to ScanTokenScreen and returns collapsed
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.SCAN_BACK_BUTTON)
        activityRule.scenario.onActivity { activity ->
            assertThat(activity.currentRoute()).isEqualTo(FreeOtpDestination.SCAN_TOKEN)
        }
        composeRule.onNodeWithTag(UiTestTags.SCAN_BACK_BUTTON).performClick()

        composeRule.awaitTokenCardCount(3)
        composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).assertIsNotSelected()
    }

    @Test
    fun testPasteKeyUriFromFabValidatesClipboardAndConfirmsAdd() {
        // 1. Empty / whitespace clipboard shows invalid key URI snackbar without opening confirmation dialog
        setClipboardSentinel("   ")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()

        composeRule.awaitTextDisplayed(string(R.string.invalid_clipboard_key_uri))
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).assertDoesNotExist()
        composeRule.awaitTokenCardCount(0)

        activityRule.scenario.onActivity { it.dismissSnackbar() }
        composeRule.waitForIdle()

        // 2. Non-otpauth text in clipboard shows invalid key URI snackbar
        setClipboardSentinel("https://example.com/not-otpauth")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()

        composeRule.awaitTextDisplayed(string(R.string.invalid_clipboard_key_uri))
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).assertDoesNotExist()
        composeRule.awaitTokenCardCount(0)

        activityRule.scenario.onActivity { it.dismissSnackbar() }
        composeRule.waitForIdle()

        // 3. Malformed otpauth URI (invalid Base32 secret) shows invalid key URI snackbar
        setClipboardSentinel("otpauth://totp/GitHub:alice?secret=!!!")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()

        composeRule.awaitTextDisplayed(string(R.string.invalid_clipboard_key_uri))
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).assertDoesNotExist()
        composeRule.awaitTokenCardCount(0)

        activityRule.scenario.onActivity { it.dismissSnackbar() }
        composeRule.waitForIdle()

        // 4. Valid TOTP key URI (with surrounding whitespace and category) opens confirmation dialog with icon; Cancel skips insert
        setClipboardSentinel("  otpauth://totp/GitLab:carol@gitlab.com?secret=JBSWY3DPEHPK3PXP&category=DevOps\n")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
        composeRule.awaitTextDisplayed("GitLab", substring = true)
        composeRule.awaitTextDisplayed("carol@gitlab.com", substring = true)
        composeRule.onNodeWithTag(UiTestTags.ADD_TOKEN_DIALOG_CATEGORY).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.DIALOG_NEGATIVE_BUTTON).performClick()
        composeRule.awaitTokenCardCount(0)

        // 5. Valid HOTP key URI opens confirmation dialog with icon; Add inserts token and generates RFC 4226 count=5 code
        setClipboardSentinel(
            "otpauth://hotp/Cloudflare:dave@cf.example?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&algorithm=SHA1&digits=6&counter=5"
        )
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
        composeRule.awaitTextDisplayed("Cloudflare", substring = true)
        composeRule.awaitTextDisplayed("dave@cf.example", substring = true)
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "Cloudflare")
        composeRule.assertCardAtPositionHasText(0, "dave@cf.example")
        composeRule.clickCardAtPosition(0)
        composeRule.assertCardAtPositionHasText(0, "254 676")
    }

    @Test
    fun testTokenListJumpsToLastAddedTokenAcrossAddPasteScanAndImport() {
        val seedCount = 20
        var firstSeededId = 0L
        var lastSeededId = 0L
        activityRule.scenario.onActivity { activity ->
            runBlocking {
                val seeded = (1..seedCount).map { idx ->
                    OtpTokenFactory.create(
                        type = OtpTokenType.TOTP,
                        issuer = "SeedIssuer$idx",
                        label = "seed$idx@example.com",
                        secret = "JBSWY3DPEHPK3PXP",
                    ).copy(id = 0L, ordinal = idx.toLong())
                }
                val ids = activity.otpTokenDatabase.otpTokenDao().insertAll(seeded)
                firstSeededId = ids.first()
                lastSeededId = ids.last()
            }
        }
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(firstSeededId))

        // 1. Scroll down to bottom (index 19) so top card is off-screen, then Add Token -> jumps to newly added card
        composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST).performScrollToIndex(seedCount - 1)
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(lastSeededId))
        composeRule.onNodeWithTag(UiTestTags.tokenCardTag(firstSeededId)).assertDoesNotExist()

        composeRule.openAddTokenFromFab()
        composeRule.awaitTagDisplayed(UiTestTags.ISSUER_INPUT)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("JumpAddedIssuer")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("added@example.com")
        composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT).performTextReplacement("JBSWY3DPEHPK3PXP")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).performClick()

        val addedId = TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 1)
            .first { it.issuer == "JumpAddedIssuer" }
            .id
        // Without calling performScrollToIndex, verify TokenListScreen jumped directly to addedId at the top
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(addedId))
        composeRule.onNodeWithTag(UiTestTags.tokenCardTag(lastSeededId)).assertDoesNotExist()

        // 2. Scroll down to bottom again, then Paste key URI -> jumps to pasted token
        composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST).performScrollToIndex(seedCount)
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(lastSeededId))
        composeRule.onNodeWithTag(UiTestTags.tokenCardTag(addedId)).assertDoesNotExist()

        setClipboardSentinel("otpauth://totp/JumpPasted1:paste1@example.com?secret=JBSWY3DPEHPK3PXP")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()
        composeRule.awaitTextDisplayed("JumpPasted1", substring = true)
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

        val pasted1Id = TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 2)
            .first { it.issuer == "JumpPasted1" }
            .id
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(pasted1Id))
        composeRule.onNodeWithTag(UiTestTags.tokenCardTag(lastSeededId)).assertDoesNotExist()

        // 3. While already at index 0, Paste a second key URI -> stays at new index 0 (above pasted1Id)
        setClipboardSentinel("otpauth://totp/JumpPasted2:paste2@example.com?secret=JBSWY3DPEHPK3PXP")
        composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
        composeRule.awaitTagDisplayed(UiTestTags.FAB_PASTE_URI_ITEM)
        composeRule.onNodeWithTag(UiTestTags.FAB_PASTE_URI_ITEM).performClick()
        composeRule.awaitTextDisplayed("JumpPasted2", substring = true)
        composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

        val pasted2Id = TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 3)
            .first { it.issuer == "JumpPasted2" }
            .id
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(pasted2Id))
        val pasted2Top = composeRule.onNodeWithTag(UiTestTags.tokenCardTag(pasted2Id)).fetchSemanticsNode().boundsInRoot.top
        val pasted1Top = composeRule.onNodeWithTag(UiTestTags.tokenCardTag(pasted1Id)).fetchSemanticsNode().boundsInRoot.top
        assertThat(pasted2Top).isLessThan(pasted1Top)

        // 4. Scroll down to bottom again, then Scan QR Code -> opens Add Token confirmation dialog
        composeRule.onNodeWithTag(UiTestTags.TOKEN_LIST).performScrollToIndex(seedCount + 2)
        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(lastSeededId))
        composeRule.onNodeWithTag(UiTestTags.tokenCardTag(pasted2Id)).assertDoesNotExist()

        try {
            // 4a. Cancel in Add Token confirmation dialog after scanning QR skips adding the token
            ScanTokenConfig.simulatedQrTextForTest =
                "otpauth://totp/ScanCancelIssuer:cancel@example.com?secret=JBSWY3DPEHPK3PXP"
            composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
            composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).performClick()

            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("ScanCancelIssuer", substring = true)
            composeRule.awaitTextDisplayed("cancel@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_NEGATIVE_BUTTON).performClick()
            composeRule.waitForIdle()
            TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 3)
            composeRule.onNodeWithTag(UiTestTags.tokenCardTag(lastSeededId)).assertIsDisplayed()

            // 4b. Confirm Add in confirmation dialog after scanning QR adds the token and jumps to it
            ScanTokenConfig.simulatedQrTextForTest =
                "otpauth://totp/JumpScanned:scan@example.com?secret=JBSWY3DPEHPK3PXP"
            composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
            composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).performClick()

            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("JumpScanned", substring = true)
            composeRule.awaitTextDisplayed("scan@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            val scannedId = TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 4)
                .first { it.issuer == "JumpScanned" }
                .id
            composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(scannedId))
            composeRule.onNodeWithTag(UiTestTags.tokenCardTag(lastSeededId)).assertDoesNotExist()

            // 5. While at top, import a Key URI file (which appends at the bottom) -> jumps down to last added token
            val keyUriFile = File(getInstrumentation().targetContext.cacheDir, "jump-key-uri-test.txt")
            try {
                keyUriFile.writeText("otpauth://totp/JumpKeyUriImport:bottom@example.com?secret=JBSWY3DPEHPK3PXP\n")
                activityRule.scenario.onActivity { activity ->
                    runBlocking {
                        activity.importFromUtil.importKeyUriFile(Uri.fromFile(keyUriFile))
                    }
                }
                val bottomImportedId = TestWaitUtil.awaitStoredTokens(activityRule.scenario, seedCount + 5)
                    .first { it.issuer == "JumpKeyUriImport" }
                    .id
                composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(bottomImportedId))
            } finally {
                keyUriFile.delete()
            }
        } finally {
            ScanTokenConfig.simulatedQrTextForTest = null
        }
    }

    @Test
    fun testGenerateRandomSecretInAddTokenCreatesWorkingToken() {
        composeRule.openAddTokenFromFab()

        composeRule.awaitTagDisplayed(UiTestTags.GENERATE_SECRET_BUTTON)
        composeRule.onNodeWithTag(UiTestTags.ISSUER_INPUT).performTextReplacement("RandomSecretIssuer")
        composeRule.onNodeWithTag(UiTestTags.LABEL_INPUT).performTextReplacement("random@example.com")
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).assertIsNotEnabled()

        // 1. Default SHA1 algorithm generates a 32-char (160-bit) Base32 secret and enables Add
        composeRule.onNodeWithTag(UiTestTags.GENERATE_SECRET_BUTTON).performClick()
        composeRule.waitForIdle()
        val firstSecret = composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertThat(firstSecret).hasLength(32)
        assertThat(firstSecret.matches(Regex("^[A-Z2-7]{32}$"))).isTrue()
        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).assertIsEnabled()

        // 2. Tapping again generates a fresh distinct secret
        composeRule.onNodeWithTag(UiTestTags.GENERATE_SECRET_BUTTON).performClick()
        composeRule.waitForIdle()
        val secondSecret = composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertThat(secondSecret).hasLength(32)
        assertThat(secondSecret.matches(Regex("^[A-Z2-7]{32}$"))).isTrue()
        assertThat(secondSecret).isNotEqualTo(firstSecret)

        // 3. Selecting SHA256 generates a 52-char (256-bit) Base32 secret and saves a working token
        composeRule.onNodeWithTag(UiTestTags.ALGORITHM_DROPDOWN).performScrollTo().performClick()
        composeRule.awaitTextDisplayed("SHA256")
        composeRule.onNodeWithText("SHA256").performClick()

        composeRule.onNodeWithTag(UiTestTags.GENERATE_SECRET_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        val sha256Secret = composeRule.onNodeWithTag(UiTestTags.SECRET_INPUT)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertThat(sha256Secret).hasLength(52)
        assertThat(sha256Secret.matches(Regex("^[A-Z2-7]{52}$"))).isTrue()

        composeRule.onNodeWithTag(UiTestTags.ADD_SUBMIT_BUTTON).performClick()

        val savedToken = TestWaitUtil.awaitStoredTokens(activityRule.scenario, 1).single()
        assertThat(savedToken.issuer).isEqualTo("RandomSecretIssuer")
        assertThat(savedToken.label).isEqualTo("random@example.com")
        assertThat(savedToken.algorithm).isEqualTo("SHA256")
        assertThat(savedToken.secret).isEqualTo(sha256Secret)

        composeRule.awaitTagDisplayed(UiTestTags.tokenCardTag(savedToken.id))
        composeRule.clickCardAtPosition(0)
        composeRule.waitForIdle()
        val displayedCode = composeRule.onNodeWithTag(UiTestTags.tokenCodeTag(savedToken.id), useUnmergedTree = true)
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
            ?.joinToString("") { it.text }
            .orEmpty()
        assertThat(displayedCode.matches(Regex("^\\d{3} \\d{3}$"))).isTrue()
    }

    @Test
    fun testEditHotpCounterStepperRestoreAndResyncCode() {
        var hotpId = 0L
        activityRule.scenario.onActivity { activity ->
            hotpId = runBlocking {
                activity.otpTokenDatabase.otpTokenDao().insert(
                    OtpTokenFactory.create(
                        type = OtpTokenType.HOTP,
                        issuer = "RFC4226",
                        label = "resync@example.com",
                        secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
                        algorithm = "SHA1",
                        digits = 6,
                        initialCounter = 1L,
                    )
                )
            }
        }

        composeRule.awaitTokenCardCount(1)
        // Reveal Count=1 ("287 082"), advancing stored counter to 2 while keeping "287 082" visible
        composeRule.clickCardAtPosition(0)
        composeRule.assertCardAtPositionHasText(0, "287 082")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(hotpId), useUnmergedTree = true)
            .assertTextEquals("2")

        // Open EditTokenScreen
        composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(hotpId)).performClick()
        composeRule.onNodeWithText(string(R.string.edit)).performClick()

        composeRule.awaitTagDisplayed(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
            .performScrollTo()
            .assertTextEquals("2")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).assertIsNotEnabled()

        // Step down to 0 -> decrement button disables at 0, Save & Restore Defaults enable
        composeRule.onNodeWithTag(UiTestTags.HOTP_COUNTER_DECREMENT_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).assertTextEquals("1")
        composeRule.onNodeWithTag(UiTestTags.HOTP_COUNTER_DECREMENT_BUTTON).performClick()
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).assertTextEquals("0")
        composeRule.onNodeWithTag(UiTestTags.HOTP_COUNTER_DECREMENT_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).assertIsEnabled()

        // Step up to 1, then Restore Defaults -> resets back to "2"
        composeRule.onNodeWithTag(UiTestTags.HOTP_COUNTER_INCREMENT_BUTTON).performClick()
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).assertTextEquals("1")
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).performClick()
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).assertTextEquals("2")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).assertIsNotEnabled()

        // Empty or overflow input disables Save while keeping Restore Defaults enabled
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).performTextReplacement("")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(UiTestTags.RESTORE_DEFAULTS_BUTTON).assertIsEnabled()

        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER)
            .performTextReplacement("99999999999999999999")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsNotEnabled()

        // Resync counter to 5 and Save
        composeRule.onNodeWithTag(UiTestTags.DETAIL_INTERVAL_OR_COUNTER).performTextReplacement("5")
        composeRule.onNodeWithTag(UiTestTags.SAVE_BUTTON).assertIsEnabled().performClick()

        // Stale revealed code ("287 082") is cleared, counter badge shows "5", and next tap reveals Count=5 ("254 676")
        composeRule.awaitTokenCardCount(1)
        composeRule.assertCardAtPositionHasText(0, "--- ---")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(hotpId), useUnmergedTree = true)
            .assertTextEquals("5")
        composeRule.clickCardAtPosition(0)
        composeRule.assertCardAtPositionHasText(0, "254 676")
        composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(hotpId), useUnmergedTree = true)
            .assertTextEquals("6")
    }

    @Test
    fun testHotpRapidDoubleTapAndRevealedCardTapNeverDoubleIncrement() {
        TokenCardConfig.hotpCooldownMsOverride = 300L
        try {
            populateTestData()
            composeRule.awaitTokenCardCount(2)

            // 1. Synchronous rapid multi-tap burst on unrevealed HOTP (card + card + # Counter in one UI frame)
            //    must increment counter strictly once (0 -> 1) and reveal "047 701".
            activityRule.scenario.onActivity { activity ->
                val hotpToken = runBlocking { activity.otpTokenDatabase.otpTokenDao().get(1L).first()!! }
                activity.handleTokenCardClick(hotpToken)
                activity.handleTokenCardClick(hotpToken)
                activity.handleAdvanceHotpCounter(hotpToken)
            }

            composeRule.assertCardAtPositionHasText(0, "047 701")
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("1")

            // 2. Wait for the 300ms "# Counter" cooldown to expire; tapping the revealed HOTP card body in
            //    default ON_REVEAL mode must copy "047701" WITHOUT burning another counter!
            composeRule.waitUntil(5_000L) {
                runCatching {
                    composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L)).assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            setClipboardSentinel("SENTINEL_AFTER_COOLDOWN")
            composeRule.clickCardAtPosition(0)
            composeRule.waitUntil(5_000L) { readClipboardText() == "047701" }
            composeRule.assertCardAtPositionHasText(0, "047 701")
            composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                .assertTextEquals("1")

            // 3. In "Off" clipboard mode, revealed HOTP card body is disabled while "# Counter" advances 1 -> 2
            composeRule.openOverflowMenu()
            composeRule.onNodeWithText(string(R.string.copy_to_clipboard)).performClick()
            composeRule.awaitNodeDisplayed(copyRadioMatcher(R.string.copy_to_clipboard_off))
            composeRule.onNode(copyRadioMatcher(R.string.copy_to_clipboard_off)).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(UiTestTags.tokenCardTag(1L)).assertIsNotEnabled()
            composeRule.onNodeWithTag(UiTestTags.tokenCounterContainerTag(1L))
                .assertIsEnabled()
                .performClick()
            composeRule.waitUntil(5_000L) {
                runCatching {
                    composeRule.onNodeWithTag(UiTestTags.tokenCounterValueTag(1L), useUnmergedTree = true)
                        .assertTextEquals("2")
                    true
                }.getOrDefault(false)
            }
        } finally {
            TokenCardConfig.hotpCooldownMsOverride = null
        }
    }

    @Test
    fun testAddAndEditScreenSnackbarsAndUnifiedSecretCopyFeedback() {
        try {
            // 1. AddTokenScreen mounts SnackbarHost so failure Snackbars display immediately (no stall)
            //    and dismiss cleanly when navigating back
            composeRule.openAddTokenFromFab()
            composeRule.awaitTagDisplayed(UiTestTags.LABEL_INPUT)
            activityRule.scenario.onActivity { activity ->
                activity.showSnackbar(R.string.fail_to_add_image)
            }

            composeRule.awaitTextDisplayed(string(R.string.fail_to_add_image))
            composeRule.onNodeWithTag(UiTestTags.NAV_BACK_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.FAB_MENU_BUTTON)
            composeRule.onNodeWithText(string(R.string.fail_to_add_image)).assertDoesNotExist()

            // 2. EditTokenScreen copies revealed secret using unified API <= 32 Snackbar vs API 33+ system feedback
            populateTestData()
            composeRule.awaitTokenCardCount(2)
            composeRule.onNodeWithTag(UiTestTags.tokenMenuButtonTag(1L)).performClick()
            composeRule.onNodeWithText(string(R.string.edit)).performClick()

            composeRule.awaitTagDisplayed(UiTestTags.DETAIL_SECRET)
            composeRule.onNodeWithTag(UiTestTags.DETAIL_SECRET)
                .performScrollTo()
                .performClick()
            composeRule.awaitTagDisplayed(UiTestTags.COPY_SECRET_BUTTON)

            // API <= 32: shows dedicated "Secret copied to clipboard." Snackbar immediately on EditTokenScreen
            ClipboardUtil.showAppCopyFeedbackOverride = true
            setClipboardSentinel("SENTINEL_SECRET_32")
            composeRule.onNodeWithTag(UiTestTags.COPY_SECRET_BUTTON).performClick()
            composeRule.waitUntil(5_000L) { readClipboardText() == TestData.OTP_HOTP_TOKEN_1.secret }
            composeRule.awaitTextDisplayed(string(R.string.secret_copied))

            // API 33+: relies on OS clipboard feedback (no in-app Snackbar)
            activityRule.scenario.onActivity { it.dismissSnackbar() }
            composeRule.waitForIdle()
            ClipboardUtil.showAppCopyFeedbackOverride = false
            setClipboardSentinel("SENTINEL_SECRET_33")
            composeRule.onNodeWithTag(UiTestTags.COPY_SECRET_BUTTON).performClick()
            composeRule.waitUntil(5_000L) { readClipboardText() == TestData.OTP_HOTP_TOKEN_1.secret }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(string(R.string.secret_copied)).assertDoesNotExist()
            composeRule.onNodeWithText(string(R.string.code_copied)).assertDoesNotExist()
        } finally {
            ClipboardUtil.showAppCopyFeedbackOverride = null
        }
    }

    @Test
    fun testPickQrImageFileFromScanScreenImportsQrAndScreenshotAndHandlesErrors() {
        val cacheDir = getInstrumentation().targetContext.cacheDir
        val nonQrFile = File(cacheDir, "pick-qr-blank-${System.nanoTime()}.png")
        val nonOtpQrFile = File(cacheDir, "pick-qr-url-${System.nanoTime()}.png")
        val transparentQrFile = File(cacheDir, "pick-qr-transparent-${System.nanoTime()}.png")
        val screenshotQrFile = File(cacheDir, "pick-qr-screenshot-${System.nanoTime()}.png")

        writeSolidPng(nonQrFile, width = 320, height = 320, argbColor = 0xFFFFFFFF.toInt())
        writeQrPng(
            file = nonOtpQrFile,
            contents = "https://example.com/welcome",
            size = 320,
            foreground = 0xFF000000.toInt(),
            background = 0xFFFFFFFF.toInt(),
        )
        writeQrPng(
            file = transparentQrFile,
            contents = "otpauth://totp/PickedPngIssuer:png@example.com?secret=JBSWY3DPEHPK3PXP&issuer=PickedPngIssuer",
            size = 360,
            foreground = 0xFF000000.toInt(),
            background = 0x00000000,
        )
        writeDarkModeScreenshotWithQrPng(
            file = screenshotQrFile,
            contents = "otpauth://totp/ScreenshotIssuer:shot@example.com?secret=GEZDGNBVGY3TQOJQ&issuer=ScreenshotIssuer",
        )

        var nextPickedUri: Uri? = null
        activityRule.scenario.onActivity { activity ->
            activity.pickQrImageLauncherOverride = {
                activity.onQrImagePicked(nextPickedUri)
            }
        }

        try {
            // Open "+" -> "Scan QR Code"
            composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
            composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.SCAN_PICK_IMAGE_BUTTON)

            // 1. Cancelling the picker keeps the user on ScanTokenScreen
            nextPickedUri = null
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).performClick()
            composeRule.waitForIdle()
            activityRule.scenario.onActivity { activity ->
                assertThat(activity.currentRoute()).isEqualTo(FreeOtpDestination.SCAN_TOKEN)
            }
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).assertIsDisplayed()

            // 2. Picking a non-QR image stays on ScanTokenScreen and shows "No QR code found in image"
            nextPickedUri = Uri.fromFile(nonQrFile)
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).performClick()
            composeRule.awaitTextDisplayed(string(R.string.no_qr_code_found))
            activityRule.scenario.onActivity { activity ->
                assertThat(activity.currentRoute()).isEqualTo(FreeOtpDestination.SCAN_TOKEN)
            }

            // 3. Picking a non-OTP QR image stays on ScanTokenScreen and shows invalid token URI feedback
            nextPickedUri = Uri.fromFile(nonOtpQrFile)
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).performClick()
            composeRule.awaitTextDisplayed(string(R.string.invalid_token_uri_received))
            activityRule.scenario.onActivity { activity ->
                assertThat(activity.currentRoute()).isEqualTo(FreeOtpDestination.SCAN_TOKEN)
            }

            // 4. Picking a transparent PNG with otpauth:// QR returns to list, opens confirmation dialog, and imports token
            nextPickedUri = Uri.fromFile(transparentQrFile)
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("PickedPngIssuer", substring = true)
            composeRule.awaitTextDisplayed("png@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            val afterFirst = TestWaitUtil.awaitStoredTokens(activityRule.scenario, 1)
            assertThat(afterFirst.map { it.issuer }).containsExactly("PickedPngIssuer")

            // 5. Repeating "+" -> "Scan QR Code" -> "Pick image file" with a full 1080x2200 dark-mode screenshot imports the second token
            composeRule.onNodeWithTag(UiTestTags.FAB_MENU_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.FAB_SCAN_QR_ITEM)
            composeRule.onNodeWithTag(UiTestTags.FAB_SCAN_QR_ITEM).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.SCAN_PICK_IMAGE_BUTTON)

            nextPickedUri = Uri.fromFile(screenshotQrFile)
            composeRule.onNodeWithTag(UiTestTags.SCAN_PICK_IMAGE_BUTTON).performClick()
            composeRule.awaitTagDisplayed(UiTestTags.ADD_TOKEN_DIALOG_AVATAR)
            composeRule.awaitTextDisplayed("ScreenshotIssuer", substring = true)
            composeRule.awaitTextDisplayed("shot@example.com", substring = true)
            composeRule.onNodeWithTag(UiTestTags.DIALOG_POSITIVE_BUTTON).performClick()

            val afterSecond = TestWaitUtil.awaitStoredTokens(activityRule.scenario, 2)
            assertThat(afterSecond.map { it.issuer }).containsExactly("PickedPngIssuer", "ScreenshotIssuer")
        } finally {
            activityRule.scenario.onActivity { activity ->
                activity.pickQrImageLauncherOverride = null
            }
            nonQrFile.delete()
            nonOtpQrFile.delete()
            transparentQrFile.delete()
            screenshotQrFile.delete()
        }
    }

    private fun writeSolidPng(file: File, width: Int, height: Int, argbColor: Int) {
        val pixels = IntArray(width * height) { argbColor }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeQrPng(
        file: File,
        contents: String,
        size: Int,
        foreground: Int,
        background: Int,
    ) {
        val matrix = QRCodeWriter().encode(contents, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size)
        for (row in 0 until size) {
            for (col in 0 until size) {
                pixels[row * size + col] = if (matrix.get(col, row)) foreground else background
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeDarkModeScreenshotWithQrPng(file: File, contents: String) {
        val width = 1080
        val height = 2200
        val pixels = IntArray(width * height) { 0xFF121212.toInt() }
        for (y in 0 until 240) {
            val stripe = if ((y / 12) % 2 == 0) 0xFFEAEAEA.toInt() else 0xFF282828.toInt()
            for (x in 0 until width) {
                pixels[y * width + x] = stripe
            }
        }
        for (y in 1980 until height) {
            val stripe = if ((y / 10) % 2 == 0) 0xFFD8D8D8.toInt() else 0xFF1F1F1F.toInt()
            for (x in 0 until width) {
                pixels[y * width + x] = stripe
            }
        }
        val qrSize = 260
        val matrix = QRCodeWriter().encode(contents, BarcodeFormat.QR_CODE, qrSize, qrSize)
        val offsetX = (width - qrSize) / 2
        val offsetY = 1450
        for (row in 0 until qrSize) {
            for (col in 0 until qrSize) {
                pixels[(offsetY + row) * width + offsetX + col] =
                    if (matrix.get(col, row)) 0xFFF2F2F2.toInt() else 0xFF1E1E1E.toInt()
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun copyRadioMatcher(titleRes: Int): SemanticsMatcher {
        return SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and
            hasText(string(titleRes))
    }

    private fun setClipboardSentinel(value: String) {
        activityRule.scenario.onActivity { activity ->
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", value))
        }
    }

    private fun readClipboardText(): String? {
        var text: String? = null
        activityRule.scenario.onActivity { activity ->
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            text = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        }
        return text
    }

    private fun populateTestData() {
        activityRule.scenario.onActivity { activity ->
            runBlocking {
                activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_HOTP_TOKEN_1)
                activity.otpTokenDatabase.otpTokenDao().insert(TestData.OTP_TOTP_TOKEN_2)
            }
        }
    }
}
