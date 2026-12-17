package com.shadiao.manager.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorQaTest {

    @Test
    fun syntaxHighlighterDetectsAndTokenizesLanguages() {
        assertEquals(SyntaxLanguage.SMALI, SyntaxHighlighter.detectLanguage("MainActivity.smali"))
        assertEquals(SyntaxLanguage.JAVA, SyntaxHighlighter.detectLanguage("MainActivity.java"))
        assertEquals(SyntaxLanguage.XML, SyntaxHighlighter.detectLanguage("AndroidManifest.xml"))
        assertEquals(SyntaxLanguage.PLAIN, SyntaxHighlighter.detectLanguage("notes.txt"))

        val smali = """
            .class public Lcom/shadiao/Main;
            .method public onCreate()V
                const-string v0, "hello"
                return-void
            .end method
        """.trimIndent()
        val smaliSpans = SyntaxHighlighter.tokenize(smali, SyntaxLanguage.SMALI)
        assertTrue("Expected Smali spans, got empty", smaliSpans.isNotEmpty())

        val xml = """<manifest package="com.shadiao.manager"><!-- comment --></manifest>"""
        val xmlSpans = SyntaxHighlighter.tokenize(xml, SyntaxLanguage.XML)
        assertTrue("Expected XML spans, got empty", xmlSpans.isNotEmpty())

        val java = """public class Main { String s = "hi"; // c }"""
        val javaSpans = SyntaxHighlighter.tokenize(java, SyntaxLanguage.JAVA)
        assertTrue("Expected Java spans, got empty", javaSpans.isNotEmpty())
    }

    @Test
    fun syntaxHighlighterGuardsOversizedText() {
        val huge = "a".repeat(250_000)
        val spans = SyntaxHighlighter.tokenize(huge, SyntaxLanguage.JAVA)
        assertTrue("Oversized text should skip highlighting to prevent UI lag", spans.isEmpty())
    }

    @Test
    fun searchAndReplaceHandlesNormalAndEdgeCases() {
        val replacer = TextSearchReplacer()
        val src = "const-string v0, \"Foo\"\nconst-string v1, \"foo\""

        val matches = replacer.findAll(src, "foo", ignoreCase = true).getOrThrow()
        assertEquals(2, matches.size)

        val exactMatches = replacer.findAll(src, "foo", ignoreCase = false).getOrThrow()
        assertEquals(1, exactMatches.size)

        val singleReplaced = replacer.replaceOne(src, matches[0], "bar")
        assertTrue(singleReplaced.contains("\"bar\""))
        assertTrue(singleReplaced.contains("\"foo\""))

        val allReplaced = replacer.replaceAll(src, "foo", "baz", ignoreCase = true).getOrThrow()
        assertEquals(2, allReplaced.replacedCount)
        assertFalse(allReplaced.updatedText.lowercase().contains("foo"))

        val badRegex = replacer.findAll(src, "[unclosed", useRegex = true)
        assertTrue("Invalid regex should return failure instead of throwing", badRegex.isFailure)
    }

    @Test
    fun undoStackIsBoundedAndOrdered() {
        val stack = TextUndoStack(maxEntries = 3)
        stack.push("v1")
        stack.push("v1") // duplicate ignored
        stack.push("v2")
        stack.push("v3")
        stack.push("v4") // evicts v1

        assertTrue(stack.canUndo())
        assertEquals("v4", stack.pop())
        assertEquals("v3", stack.pop())
        assertEquals("v2", stack.pop())
        assertFalse(stack.canUndo())
        assertNull(stack.pop())
    }

    @Test
    fun undoRedoManagerSupportsUndoRedoAndClearsRedoOnEdit() {
        val mgr = TextUndoRedoManager(maxEntries = 10)
        assertFalse(mgr.canUndo())
        assertFalse(mgr.canRedo())

        mgr.recordBeforeChange("v1")
        mgr.recordBeforeChange("v2")
        assertTrue(mgr.canUndo())
        assertFalse(mgr.canRedo())

        val u1 = mgr.undo("v3")
        assertEquals("v2", u1)
        assertTrue(mgr.canUndo())
        assertTrue(mgr.canRedo())

        val r1 = mgr.redo("v2")
        assertEquals("v3", r1)
        assertFalse(mgr.canRedo())

        val u2 = mgr.undo("v3")
        assertEquals("v2", u2)
        assertTrue(mgr.canRedo())

        // A new edit after undo must clear the redo stack
        mgr.recordBeforeChange("v2")
        assertFalse(mgr.canRedo())
    }
}
