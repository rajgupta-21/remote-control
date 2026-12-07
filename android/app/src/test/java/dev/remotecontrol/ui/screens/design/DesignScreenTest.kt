package dev.remotecontrol.ui.screens.design

import android.util.Base64
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.design.ArtifactStore
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.ArtifactInfo
import dev.remotecontrol.model.Conn
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class DesignScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun offlineShowsDesignsFromEveryProjectSavedOnThePhone() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ArtifactStore(ctx).save("/home/me/shop", ArtifactInfo("login-1", title = "Login page", ready = listOf(1)), 1,
            mapOf("index.html" to Base64.encodeToString("<p>hi</p>".toByteArray(), Base64.NO_WRAP)))
        rule.smallPhone {
            DesignScreen(AppState(conn = Conn.Unreachable(0, asleepLikely = true)), lastProject = "/home/me/blog", onNavigate = {}, onOpenSession = {})
        }
        rule.onNodeWithText("shop").performClick()
        rule.onNodeWithText("Login page").assertIsDisplayed()
    }

    @Test fun newDesignDefaultsToDesktop() {
        var device: String? = null
        rule.smallPhone {
            NewDesignSheet(AppState(conn = Conn.Online(10)), onDismiss = {}) { _, _, _, d, _, _ -> device = d }
        }
        rule.onNode(hasSetTextAction()).performTextInput("A pricing page")
        rule.onNodeWithText("Design it").performClick()
        assertEquals("desktop", device)
    }
}
