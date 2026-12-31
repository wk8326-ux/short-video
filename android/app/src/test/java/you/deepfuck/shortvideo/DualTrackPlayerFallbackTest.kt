package you.deepfuck.shortvideo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import you.deepfuck.shortvideo.data.V1MediaRoute

class DualTrackPlayerFallbackTest {
    private fun route(
        id: String,
        circuit: String = "CLOSED",
        latency: Int = 50,
    ) = V1MediaRoute(
        routeId = id,
        sourceId = id.substringBefore(":"),
        provider = "tvbox",
        name = id,
        shortName = id,
        protocol = "TVBox",
        quality = "1080P",
        latencyMs = latency,
        circuit = circuit,
        health = if (circuit == "OPEN") "error" else "good",
        isDefault = false,
        episodes = emptyList(),
    )

    @Test
    fun preferredAndFallbackRoutesSkipOpenCircuitsAndTriedRoutes() {
        val routes = listOf(
            route("r1", circuit = "OPEN"),
            route("r2", circuit = "CLOSED"),
            route("r3", circuit = "CLOSED"),
        )

        assertEquals("r2", resolvePreferredRouteId(routes, savedRouteId = "r1"))
        assertEquals("r2", resolvePreferredRouteId(routes, savedRouteId = null))

        val nextAfterR2 = chooseNextFallbackRoute(routes, attemptedRouteIds = setOf("r2"))
        assertEquals("r3", nextAfterR2?.routeId)

        val fallbackToOpenOnlyIfAllHealthyExhausted = chooseNextFallbackRoute(routes, attemptedRouteIds = setOf("r2", "r3"))
        assertEquals("r1", fallbackToOpenOnlyIfAllHealthyExhausted?.routeId)

        assertNull(chooseNextFallbackRoute(routes, attemptedRouteIds = setOf("r1", "r2", "r3")))
    }

    @Test
    fun playbackSnapshotGuardRejectsStaleVideoEvents() {
        val mediaKeyA = buildPlaybackMediaKey(itemId = "video-a", routeId = "src1:line1", episode = 1)
        val mediaKeyB = buildPlaybackMediaKey(itemId = "video-b", routeId = "src1:line1", episode = 1)
        assertNotEquals(mediaKeyA, mediaKeyB)
        assertTrue(mediaKeyA > 0L && mediaKeyB > 0L)

        // Video B is still resolving playInfo (expectedMediaKey == null): ignore stale snapshot/error from video A
        assertFalse(shouldConsumePlaybackSnapshot(playerOpen = true, expectedMediaKey = null, snapshotMediaId = mediaKeyA))

        // Video B is active: accept B, ignore stale A
        assertTrue(shouldConsumePlaybackSnapshot(playerOpen = true, expectedMediaKey = mediaKeyB, snapshotMediaId = mediaKeyB))
        assertFalse(shouldConsumePlaybackSnapshot(playerOpen = true, expectedMediaKey = mediaKeyB, snapshotMediaId = mediaKeyA))

        // Player closed: ignore everything
        assertFalse(shouldConsumePlaybackSnapshot(playerOpen = false, expectedMediaKey = mediaKeyB, snapshotMediaId = mediaKeyB))
    }

    @Test
    fun playbackSessionGuardBlocksLateCallbacksAfterSwitchingVideos() {
        // Active session for video A
        assertTrue(
            isPlaybackSessionValid(
                expectedToken = 1L,
                currentToken = 1L,
                playerOpen = true,
                expectedItemId = "video-a",
                currentItemId = "video-a",
            ),
        )

        // User closed A and opened B (token incremented)
        assertFalse(
            isPlaybackSessionValid(
                expectedToken = 1L,
                currentToken = 2L,
                playerOpen = true,
                expectedItemId = "video-a",
                currentItemId = "video-b",
            ),
        )

        // Even if token somehow matched, switching detail to video B must reject video A's late callback
        assertFalse(
            isPlaybackSessionValid(
                expectedToken = 1L,
                currentToken = 1L,
                playerOpen = true,
                expectedItemId = "video-a",
                currentItemId = "video-b",
            ),
        )

        // Player closed must reject late callback
        assertFalse(
            isPlaybackSessionValid(
                expectedToken = 1L,
                currentToken = 1L,
                playerOpen = false,
                expectedItemId = "video-a",
                currentItemId = "video-a",
            ),
        )
    }
}
