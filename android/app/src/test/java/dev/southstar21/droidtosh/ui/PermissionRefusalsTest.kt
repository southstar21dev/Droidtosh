package dev.southstar21.droidtosh.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PermissionRefusalsTest {
    private val refusals = PermissionRefusals(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun settingsOpenOnlyOnceNoPromptIsShown() {
        assertFalse("first refusal", refusals.blocked("p", rationale = true))
        assertFalse("second refusal, prompt was on screen", refusals.blocked("p", rationale = false))
        assertTrue("no prompt any more", refusals.blocked("p", rationale = false))
    }

    @Test
    fun aDismissedPromptIsNotARefusal() {
        assertFalse(refusals.blocked("p", rationale = false))
        assertFalse(refusals.blocked("p", rationale = false))
    }
}
