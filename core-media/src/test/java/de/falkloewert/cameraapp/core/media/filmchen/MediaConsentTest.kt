package de.falkloewert.cameraapp.core.media.filmchen

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaConsentTest {

    @Test
    fun canAskFollowsWhetherAnActivityCollectsPendingRequests() = runBlocking {
        assertFalse(MediaConsent.canAsk())

        val collector = launch(start = CoroutineStart.UNDISPATCHED) { MediaConsent.pending.collect {} }
        assertTrue(MediaConsent.canAsk())

        collector.cancelAndJoin()
        assertFalse(MediaConsent.canAsk())
    }
}
