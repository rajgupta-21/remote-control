package dev.remotecontrol.diff

import dev.remotecontrol.model.DLine
import dev.remotecontrol.model.LineType
import dev.remotecontrol.model.Tok
import dev.remotecontrol.model.TokKind
import org.junit.Assert.assertEquals
import org.junit.Test

class HighlightTest {
    @Test fun keywordNumberCommentRangesForTs() {
        val t = tokens("const x = 10 // hi", "ts")
        assertEquals(listOf(Tok(TokKind.Keyword, 0, 5), Tok(TokKind.Number, 10, 12), Tok(TokKind.Comment, 13, 18)), t)
    }

    @Test fun stringsAndPythonComments() {
        val t = tokens("def f(): return 'a' # c", "py")
        assertEquals(listOf(Tok(TokKind.Keyword, 0, 3), Tok(TokKind.Keyword, 9, 15), Tok(TokKind.Str, 16, 19), Tok(TokKind.Comment, 20, 23)), t)
    }

    @Test fun unknownExtensionIsPlain() {
        assertEquals(emptyList<Tok>(), tokens("const x = 1", "xyz"))
    }

    @Test fun functionsAndTypesAreRecognised() {
        val toks = tokens("export function calcTotal(items: CartItem[]) {", "ts")
        val line = "export function calcTotal(items: CartItem[]) {"
        val byText = toks.associate { line.substring(it.start, it.end) to it.kind }
        org.junit.Assert.assertEquals(dev.remotecontrol.model.TokKind.Function, byText["calcTotal"])
        org.junit.Assert.assertEquals(dev.remotecontrol.model.TokKind.Type, byText["CartItem"])
        org.junit.Assert.assertEquals(dev.remotecontrol.model.TokKind.Keyword, byText["function"])
    }
}
