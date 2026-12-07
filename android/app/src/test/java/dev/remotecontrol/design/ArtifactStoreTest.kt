package dev.remotecontrol.design

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.ArtifactInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ArtifactStoreTest {
    private val store = ArtifactStore(Files.createTempDirectory("art").toFile())
    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(), Base64.NO_WRAP)

    @Test fun projectsListsEveryProjectWithSavedDesigns() {
        store.save("/p/a", ArtifactInfo("x", updatedAt = "2026-12-01"), 1, mapOf("index.html" to b64("<p>a</p>")))
        store.save("/p/b", ArtifactInfo("y", updatedAt = "2026-12-02"), 1, mapOf("index.html" to b64("<p>b</p>")))
        store.save("/p/b", ArtifactInfo("z", updatedAt = "2026-12-03"), 1, mapOf("index.html" to b64("<p>c</p>")))
        assertEquals(setOf("/p/a", "/p/b"), store.projects().toSet())
        assertEquals(2, store.projects().size)
    }

    @Test fun cdnOnlyCopyNeedsRefetchUntilTailwindIsBundled() {
        val info = ArtifactInfo("x")
        store.save("/p", info, 1, mapOf("index.html" to b64("<script src=\"https://cdn.tailwindcss.com\"></script>")))
        assertTrue(store.needsRefetch("/p", "x", 1))
        store.save("/p", info, 1, mapOf("index.html" to b64("<script src=\"_rc/tailwind.js\"></script>"), "_rc/tailwind.js" to b64("/*tw*/")))
        assertFalse(store.needsRefetch("/p", "x", 1))
    }

    @Test fun plainCssDesignNeverNeedsRefetch() {
        store.save("/p", ArtifactInfo("x"), 1, mapOf("index.html" to b64("<style>p{}</style>")))
        assertFalse(store.needsRefetch("/p", "x", 1))
        assertFalse(store.needsRefetch("/p", "missing", 1))
    }

    @Test fun mentioningTheCdnInTextIsNotATailwindDesign() {
        store.save("/p", ArtifactInfo("x"), 1, mapOf("index.html" to b64("<!-- built without cdn.tailwindcss.com --><p>plain</p>")))
        assertFalse(store.needsRefetch("/p", "x", 1))
    }

    @Test fun aRefetchIsTriedOncePerRun() {
        store.save("/p", ArtifactInfo("x"), 1, mapOf("index.html" to b64("<script src='https://cdn.tailwindcss.com'></script>")))
        assertTrue(store.claimRefetch("/p", "x", 1))
        assertFalse(store.claimRefetch("/p", "x", 1))
    }
}
