package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MediaConsentTest {

    @Test
    fun canAskFollowsWhetherAnActivityCollectsPendingRequests() = runTest {
        assertFalse(MediaConsent.canAsk())

        val collector = launch { MediaConsent.pending.collect {} }
        runCurrent()
        assertTrue(MediaConsent.canAsk())

        collector.cancel()
        runCurrent()
        assertFalse(MediaConsent.canAsk())
    }
}
