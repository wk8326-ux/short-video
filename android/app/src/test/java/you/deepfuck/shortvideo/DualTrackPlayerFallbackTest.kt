package you.deepfuck.shortvideo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
