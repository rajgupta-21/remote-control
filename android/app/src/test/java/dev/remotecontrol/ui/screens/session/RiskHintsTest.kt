package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.model.PermissionRequest
import org.junit.Assert.assertEquals
import org.junit.Test

class RiskHintsTest {
    private fun req(kind: String, detail: String) = PermissionRequest("r", "t", detail, kind, detail)
    private fun texts(kind: String, detail: String) = riskHints(req(kind, detail), "storefront").map { it.text }

    @Test fun projectIsAlwaysNamed() = assertEquals("storefront", texts("execute", "ls")[0])
    @Test fun installsUseTheNetwork() = assertEquals(listOf("storefront", "uses the network"), texts("execute", "npm install left-pad"))
    @Test fun destructiveCommandsAreFlagged() = assertEquals(listOf("storefront", "destructive"), texts("execute", "rm -rf build"))
    @Test fun editsSayWhatTheyWrite() = assertEquals(listOf("storefront", "writes src/lib/cart.ts"), texts("edit", "src/lib/cart.ts"))
    @Test fun fetchUsesTheNetwork() = assertEquals(listOf("storefront", "uses the network"), texts("fetch", "https://example.com"))
}
