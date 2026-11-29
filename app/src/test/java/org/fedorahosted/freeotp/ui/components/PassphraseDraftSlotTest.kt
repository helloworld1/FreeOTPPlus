package org.fedorahosted.freeotp.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PassphraseDraftSlotTest {

    @Test
    fun updateCopyAndScrubZeroesInternalCharBuffers() {
        val slot = PassphraseDraftSlot()
        assertThat(slot.isEmpty()).isTrue()
        assertThat(slot.copyChars()).isEmpty()

        val firstSource = charArrayOf('s', 'e', 'c', 'r', 'e', 't')
        slot.updateFrom(firstSource)
        slot.isPasswordVisible = true
        // Mutating caller's array must not mutate stored draft
        firstSource.fill('x')

        val firstCopy = slot.copyChars()
        assertThat(firstCopy).isEqualTo(charArrayOf('s', 'e', 'c', 'r', 'e', 't'))
        assertThat(slot.isPasswordVisible).isTrue()

        // Mutating returned copy must not mutate stored draft
        firstCopy.fill('z')
        assertThat(slot.copyChars()).isEqualTo(charArrayOf('s', 'e', 'c', 'r', 'e', 't'))

        // Updating overwrites old internal buffer via Reflection check and stores new value
        val internalField = PassphraseDraftSlot::class.java.getDeclaredField("chars").apply {
            isAccessible = true
        }
        val oldInternalRef = internalField.get(slot) as CharArray

        slot.updateFrom(charArrayOf('n', 'e', 'w'))
        assertThat(oldInternalRef.all { it == '\u0000' }).isTrue()
        assertThat(slot.copyChars()).isEqualTo(charArrayOf('n', 'e', 'w'))

        val secondInternalRef = internalField.get(slot) as CharArray
        slot.scrub()
        assertThat(secondInternalRef.all { it == '\u0000' }).isTrue()
        assertThat(slot.isEmpty()).isTrue()
        assertThat(slot.copyChars()).isEmpty()
        assertThat(slot.isPasswordVisible).isFalse()
    }
}
