package dev.remotecontrol.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a person reads when something fails: never the raw error, never nothing. */
class ErrorTextTest {
    private fun rc(code: String, message: String) = RcException(code, message)

    @Test fun namesWhatFailedAndThenWhy() {
        assertEquals("Couldn't start Docker. Your computer didn't answer in time. Try again.", errorText("Couldn't start Docker", rc("timeout", "x")))
    }

    @Test fun anErrorWithoutTextStillSaysSomething() {
        assertEquals("Couldn't save it. $SOMETHING_WRONG", errorText("Couldn't save it", RuntimeException()))
        assertEquals(SOMETHING_WRONG, reasonOf(rc("internal", "")))
    }

    @Test fun connectionProblemsSayWhatToCheck() {
        assertEquals("The app isn't connected to your computer. Check that the computer is on and online.", reasonOf(rc("offline", "Not connected to your computer")))
        assertEquals("The connection was interrupted. Try again.", reasonOf(java.io.IOException("unexpected end of stream on com.android.okhttp.Address@3f")))
    }

    @Test fun aRefusalThePersonCanFixKeepsItsPlainWords() {
        assertEquals("Port 8080 is in use on your computer — pick another.", reasonOf(rc("conflict", "port 8080 is in use on this computer — pick another")))
        assertEquals("Write a commit message first.", reasonOf(rc("bad_request", "write a commit message first")))
        assertEquals("A note called \"myNote\" already exists.", reasonOf(rc("bad_request", "A note called \"myNote\" already exists")))
        assertEquals("Docker isn't running on your computer — start it first.", reasonOf(rc("unsupported", "Docker isn't running on this computer — start it first")))
    }

    @Test fun knownCausesAreTranslated() {
        val cases = mapOf(
            "spawn docker ENOENT" to "A program this needs isn't installed on your computer.",
            "ENOENT: no such file or directory, open '/home/u/p/a.ts'" to "The file or folder is no longer on your computer.",
            "ENOSPC: no space left on device, write" to "Your computer's disk is full. Free some space, then try again.",
            "EACCES: permission denied, open '/etc/x'" to "Your computer doesn't allow access to this file or folder.",
            "git@github.com: Permission denied (publickey)." to "Your computer isn't signed in to the Git server. Sign in there, then try again.",
            "fatal: Authentication failed for 'https://github.com/o/r.git/'" to "Your computer isn't signed in to the Git server. Sign in there, then try again.",
            "Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?" to "Docker isn't running on your computer. Start it, then try again.",
            "connect ETIMEDOUT 10.1.2.3:9440" to "Your computer couldn't reach the internet, or the service it needs. Check its connection.",
            "error: Your local changes to the following files would be overwritten by checkout:" to "You have changes that aren't committed. Commit or stash them first.",
            "! [rejected] main -> main (non-fast-forward)" to "The remote branch has newer commits. Pull them first.",
            "nothing to commit" to "There are no changes to commit.",
            "Bind for 0.0.0.0:80 failed: port is already allocated" to "Another program on your computer already uses this port. Pick another.",
            "the agent took too long to answer" to "It took too long. Try again.",
        )
        cases.forEach { (raw, plain) -> assertEquals(raw, plain, reasonOf(rc("internal", raw))) }
    }

    @Test fun anUnknownInternalErrorIsNeverShown() {
        listOf(
            "attr[0].includes is not a function", "Request failed with status code 500", "{\"error\":{\"type\":\"x\"}}", "Unexpected token < in JSON at position 0",
            "docker returned an odd container id", "agent exited with code 137", "java.lang.IllegalStateException: foo",
            "src/x.ts(4,2)", "bad.ts",
        ).forEach { assertEquals(it, SOMETHING_WRONG, reasonOf(rc("internal", it))) }
    }

    @Test fun technicalWordsAreHiddenEvenInARefusal() {
        listOf("give containerId or project", "ops must be a list", "bad artifact id", "vault.enabled must be true or false", "see https://api.example.com/v1/x", "line one\n    at Foo.bar(Foo.ts:3)")
            .forEach { assertEquals(it, SOMETHING_WRONG, reasonOf(rc("bad_request", it))) }
    }

    @Test fun aComputerThatIsTooOldSaysSo() {
        assertEquals("rc on your computer is too old for this. Update it from the Computer tab.", reasonOf(rc("bad_request", "unknown request listFoo")))
    }

    @Test fun anErrorInsideTheAppIsNeverShownRaw() {
        assertEquals(SOMETHING_WRONG, reasonOf(NullPointerException("Attempt to invoke virtual method 'int java.lang.String.length()'")))
        assertEquals("Your computer sent something this app can't read. Update the app and rc.", reasonOf(kotlinx.serialization.SerializationException("Field 'id' is required")))
    }

    // ---- text that arrives as text: agent errors, jobs, runs, updates ----

    @Test fun plainTextFromTheComputerIsKept() {
        assertEquals("Stopped: reached the 30-minute limit.", plainText("Stopped: reached the 30-minute limit."))
        assertEquals("The coding agent stopped unexpectedly.", plainText("The coding agent stopped unexpectedly."))
    }

    @Test fun rawTextFromTheComputerIsTranslated() {
        assertEquals("Couldn't send your message. The connection to the AI service failed. Try again in a moment.",
            plainText("Couldn't send your message: API Error: 529 {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\"}}"))
        assertEquals("Couldn't send your message. $SOMETHING_WRONG", plainText("Couldn't send your message: Internal error: -32603"))
        assertEquals(SOMETHING_WRONG, plainText("TypeError: Cannot read properties of undefined (reading 'x')"))
        assertEquals(SOMETHING_WRONG, plainText(null))
        assertEquals(SOMETHING_WRONG, plainText("src/x.ts(4,2) has a problem"))
        assertEquals(SOMETHING_WRONG, plainText("x"))
    }

    @Test fun usageLimitsAreNamed() {
        assertEquals("The AI tool's usage limit is reached. Try again later, or use another tool.", plainText("API Error: 429 rate_limit_error"))
    }

    @Test fun leavingAPageIsNotAFailure() {
        assertTrue(isCancelled(kotlinx.coroutines.CancellationException("The coroutine scope left the composition")))
        assertFalse(isCancelled(RuntimeException("x")))
    }
}
