package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.LineType
import dev.remotecontrol.model.Tok
import dev.remotecontrol.model.TokKind
import org.junit.Assert.assertEquals
import org.junit.Test

class DiffParserTest {
    private val two = """
diff --git a/a.ts b/a.ts
index 1..2 100644
--- a/a.ts
+++ b/a.ts
@@ -18,4 +18,5 @@ export function schedule
   const token = getToken();
-  const ms = token.expiresIn * 1000;
+  // already ms
+  const ms = token.expiresIn;
   setTimeout(refresh, ms);
@@ -40,2 +41,2 @@ async function refresh
-  old();
+  neu();
\ No newline at end of file
""".trimStart()

    @Test fun twoHunksWithLineNumbers() {
        val h = parseDiff(two)
        assertEquals(2, h.size)
        assertEquals("@@ -18,4 +18,5 @@ export function schedule", h[0].header)
        val l = h[0].lines
        assertEquals(DLine(LineType.Ctx, 18, 18, "  const token = getToken();"), l[0])
        assertEquals(DLine(LineType.Del, 19, null, "  const ms = token.expiresIn * 1000;"), l[1])
        assertEquals(DLine(LineType.Add, null, 19, "  // already ms"), l[2])
        assertEquals(DLine(LineType.Add, null, 20, "  const ms = token.expiresIn;"), l[3])
        assertEquals(DLine(LineType.Ctx, 20, 21, "  setTimeout(refresh, ms);"), l[4])
        assertEquals(2, h[1].lines.size)
    }

    @Test fun newFileIsAllAdds() {
        val h = parseDiff("--- /dev/null\n+++ b/n.txt\n@@ -0,0 +1,2 @@\n+l1\n+l2\n")
        assertEquals(listOf(LineType.Add, LineType.Add), h.single().lines.map { it.type })
        assertEquals(listOf(1, 2), h.single().lines.map { it.newNo })
    }
}
