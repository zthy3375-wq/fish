package org.handancampus.app.life

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuyiChallengeDeviceTest {
    @Test fun retrievesAnActualChallengeWithoutSendingSms() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveRuyi") == "true")
        val challenge = RuyiParcels(InstrumentationRegistry.getInstrumentation().targetContext).challenge()
        assertTrue(challenge.ticket.isNotBlank())
        assertTrue(challenge.bitmap.width > 0 && challenge.bitmap.height > 0)
    }
}
