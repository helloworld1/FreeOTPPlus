package org.fedorahosted.freeotp.data.util

import com.google.common.truth.Truth.assertThat
import org.fedorahosted.freeotp.data.OtpTokenFactory
import org.fedorahosted.freeotp.data.OtpTokenType
import org.junit.Assert.assertThrows
import org.junit.Test

class TokenCodeUtilTest {

    private val tokenCodeUtil = TokenCodeUtil()

    @Test
    fun generateCurrentTotpCode_producesSinglePeriodMatchingCurrentCodeAndProgress() {
        val totp = OtpTokenFactory.create(
            type = OtpTokenType.TOTP,
            issuer = "Example",
            label = "user@example.com",
            secret = "JBSWY3DPEHPK3PXP",
            digits = 6,
            period = 30,
        )

        val single = tokenCodeUtil.generateCurrentTotpCode(totp)
        val paired = tokenCodeUtil.generateTokenCode(totp)

        assertThat(single.isPersistent).isFalse()
        assertThat(single.currentCode).matches("""^\d{6}$""")
        assertThat(single.currentCode).isEqualTo(paired.currentCode)
        // Single-period TOTP aligns outer ring progress with inner period progress
        assertThat(single.totalProgress).isWithin(5).of(single.currentProgress)
        assertThat(single.currentProgress).isIn(0..1000)
    }

    @Test
    fun generateTokenCode_persistentHotpNeverExpiresAndReportsFullProgressWithoutOverflow() {
        val hotp = OtpTokenFactory.create(
            type = OtpTokenType.HOTP,
            issuer = "Example",
            label = "hotp@example.com",
            secret = "JBSWY3DPEHPK3PXP",
            digits = 6,
            initialCounter = 7L,
        )

        val transientCode = tokenCodeUtil.generateTokenCode(hotp, persistentHotp = false)
        val persistentCode = tokenCodeUtil.generateTokenCode(hotp, persistentHotp = true)

        assertThat(transientCode.isPersistent).isFalse()
        assertThat(persistentCode.isPersistent).isTrue()
        assertThat(persistentCode.currentCode).isEqualTo(transientCode.currentCode)
        assertThat(persistentCode.currentCode).matches("""^\d{6}$""")
        assertThat(persistentCode.currentProgress).isEqualTo(1000)
        assertThat(persistentCode.totalProgress).isEqualTo(1000)
    }

    @Test
    fun generateCurrentTotpCode_rejectsHotpTokens() {
        val hotp = OtpTokenFactory.create(
            type = OtpTokenType.HOTP,
            issuer = "Example",
            label = "hotp@example.com",
            secret = "JBSWY3DPEHPK3PXP",
        )

        assertThrows(IllegalArgumentException::class.java) {
            tokenCodeUtil.generateCurrentTotpCode(hotp)
        }
    }
}
