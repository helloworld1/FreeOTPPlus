package org.fedorahosted.freeotp.ui.addedit

import com.google.common.truth.Truth.assertThat
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.junit.Test

class EditTokenUiStateCounterTest {

    private val hotpToken = OtpTokenFactory.create(
        type = OtpTokenType.HOTP,
        issuer = "GitHub",
        label = "octocat@github.com",
        secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
        algorithm = "SHA1",
        digits = 6,
        initialCounter = 5L,
    ).copy(id = 10L)

    private val totpToken = OtpTokenFactory.create(
        type = OtpTokenType.TOTP,
        issuer = "GitHub",
        label = "octocat@github.com",
        secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
        algorithm = "SHA1",
        digits = 6,
        period = 30,
    ).copy(id = 11L)

    private fun baseHotpState(counter: String = "5", initialCounter: String = "5"): EditTokenUiState {
        val stored = hotpToken.copy(counter = initialCounter.toLong())
        return EditTokenUiState(
            loadedTokenId = stored.id,
            storedToken = stored,
            initialIssuer = stored.issuer.orEmpty(),
            initialLabel = stored.label,
            initialCounter = initialCounter,
            issuer = stored.issuer.orEmpty(),
            label = stored.label,
            counter = counter,
        )
    }

    @Test
    fun unchangedHotpStateDisablesSaveAndRestoreAndEnablesBothSteppers() {
        val state = baseHotpState(counter = "5", initialCounter = "5")

        assertThat(state.isHotp).isTrue()
        assertThat(state.parsedCounter).isEqualTo(5L)
        assertThat(state.isCounterError).isFalse()
        assertThat(state.canDecrementCounter).isTrue()
        assertThat(state.canIncrementCounter).isTrue()
        assertThat(state.hasChanges).isFalse()
        assertThat(state.canSave).isFalse()
        assertThat(state.canRestore).isFalse()
    }

    @Test
    fun editedValidHotpCounterEnablesSaveAndRestoreAndRespectsZeroAndMaxBounds() {
        val zeroState = baseHotpState(counter = "0", initialCounter = "5")
        assertThat(zeroState.parsedCounter).isEqualTo(0L)
        assertThat(zeroState.isCounterError).isFalse()
        assertThat(zeroState.canDecrementCounter).isFalse()
        assertThat(zeroState.canIncrementCounter).isTrue()
        assertThat(zeroState.hasChanges).isTrue()
        assertThat(zeroState.canSave).isTrue()
        assertThat(zeroState.canRestore).isTrue()

        val maxState = baseHotpState(counter = Long.MAX_VALUE.toString(), initialCounter = "5")
        assertThat(maxState.parsedCounter).isEqualTo(Long.MAX_VALUE)
        assertThat(maxState.isCounterError).isFalse()
        assertThat(maxState.canDecrementCounter).isTrue()
        assertThat(maxState.canIncrementCounter).isFalse()
        assertThat(maxState.canSave).isTrue()
    }

    @Test
    fun emptyOrOverflowHotpCounterMarksErrorBlocksSaveAndAllowsRestore() {
        for (invalid in listOf("", "9223372036854775808", "99999999999999999999")) {
            val state = baseHotpState(counter = invalid, initialCounter = "5")
            assertThat(state.parsedCounter).isNull()
            assertThat(state.isCounterError).isTrue()
            assertThat(state.canDecrementCounter).isFalse()
            assertThat(state.canIncrementCounter).isFalse()
            assertThat(state.hasChanges).isTrue()
            assertThat(state.canSave).isFalse()
            assertThat(state.canRestore).isTrue()
        }
    }

    @Test
    fun totpStateIgnoresCounterField() {
        val state = EditTokenUiState(
            loadedTokenId = totpToken.id,
            storedToken = totpToken,
            initialIssuer = totpToken.issuer.orEmpty(),
            initialLabel = totpToken.label,
            initialCounter = "0",
            issuer = totpToken.issuer.orEmpty(),
            label = totpToken.label,
            counter = "",
        )

        assertThat(state.isHotp).isFalse()
        assertThat(state.isCounterError).isFalse()
        assertThat(state.canDecrementCounter).isFalse()
        assertThat(state.canIncrementCounter).isFalse()
        assertThat(state.hasChanges).isFalse()
        assertThat(state.canSave).isFalse()
    }
}
