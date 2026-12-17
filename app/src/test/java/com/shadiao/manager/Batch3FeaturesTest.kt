package com.shadiao.manager

import com.shadiao.manager.tools.ActivityRecordParser
import com.shadiao.manager.tools.AnsiTerminalParser
import com.shadiao.manager.tools.ScriptRunnerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Batch3FeaturesTest {

    @Test
    fun testActivityRecordParserDumpsysFormats() {
        val out1 = """
            topResumedActivity=ActivityRecord{a1b2c3 u0 com.tencent.mm/.ui.LauncherUI t45}
        """.trimIndent()
        val info1 = ActivityRecordParser.parseTopActivity(out1, 1000L)
        assertNotNull(info1)
        assertEquals("com.tencent.mm", info1!!.packageName)
        assertEquals("com.tencent.mm.ui.LauncherUI", info1.activityName)

        val out2 = """
            mCurrentFocus=Window{987654 u0 com.shadiao.manager/com.shadiao.manager.MainActivity}
        """.trimIndent()
        val info2 = ActivityRecordParser.parseTopActivity(out2, 2000L)
        assertNotNull(info2)
        assertEquals("com.shadiao.manager", info2!!.packageName)
        assertEquals("com.shadiao.manager.MainActivity", info2.activityName)
    }

    @Test
    fun testAnsiTerminalParserColorsAndClear() {
        val raw = "\u001B[32mOK\u001B[0m normal \u001B[1;31mERR\u001B[0m"
        val res = AnsiTerminalParser.parse(raw)
        assertEquals("OK normal ERR", res.text)
        assertEquals(2, res.spans.size)
        assertEquals(0, res.spans[0].start)
        assertEquals(2, res.spans[0].end)
        assertTrue(res.spans[1].bold)

        val cleared = AnsiTerminalParser.parse("old\u001B[2Jnew")
        assertTrue(cleared.clearScreen)
        assertEquals("new", cleared.text)
    }

    @Test
    fun testScriptRunnerEngineMetaAndExecution() {
        val tmpDir = Files.createTempDirectory("batch3_script_test").toFile()
        try {
            val scriptsDir = File(tmpDir, "scripts")
            ScriptRunnerEngine.ensureDefaultScripts(scriptsDir)
            val list = ScriptRunnerEngine.listScripts(scriptsDir)
            assertTrue(list.size >= 4)
            assertTrue(list.any { it.name == "设备与系统信息" })

            // Execute a test script using /bin/sh on Linux VM (ScriptRunnerEngine uses /system/bin/sh on Android,
            // so here we also verify parseScriptMeta and ProcessBuilder behavior if /system/bin/sh exists, or test sh script)
            val custom = File(scriptsDir, "hello_test.sh")
            custom.writeText("#!/bin/sh\n# @name: 单元测试脚本\n# @desc: 验证参数\n# @arg: 输入参数\necho \"VAL=\$ARG1\"\n")
            val meta = ScriptRunnerEngine.parseScriptMeta(custom)
            assertEquals("单元测试脚本", meta.name)
            assertEquals("输入参数", meta.argHint)

            if (File("/system/bin/sh").exists()) {
                val exec = ScriptRunnerEngine.runScript(custom, tmpDir, arg1 = "ABC")
                assertEquals(0, exec.exitCode)
                assertTrue(exec.output.contains("VAL=ABC"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
