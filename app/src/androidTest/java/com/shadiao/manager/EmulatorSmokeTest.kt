package com.shadiao.manager

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.settings.AboutActivity
import com.shadiao.manager.settings.CreditsActivity
import com.shadiao.manager.settings.SettingsActivity
import com.shadiao.manager.settings.UserGuideActivity
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class EmulatorSmokeTest {

    @Test
    fun launchMainAndCoreScreensWithoutCrash() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sampleFile = File(ctx.filesDir, "smoke_sample.txt").apply {
            writeText("hello_shadiao\nline_2\n")
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(UserGuideActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(AboutActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(CreditsActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(InstalledAppsActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(RecycleBinActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        val sampleFileB = File(ctx.filesDir, "smoke_sample_b.txt").apply {
            writeText("hello_shadiao_b\nline_2_changed\n")
        }
        ActivityScenario.launch<CompareActivity>(
            Intent(ctx, CompareActivity::class.java)
                .putExtra(CompareActivity.EXTRA_MODE, "text")
                .putExtra(CompareActivity.EXTRA_FILE_A, sampleFile.absolutePath)
                .putExtra(CompareActivity.EXTRA_FILE_B, sampleFileB.absolutePath)
        ).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch<CodeEditorActivity>(
            Intent(ctx, CodeEditorActivity::class.java).putExtra(CodeEditorActivity.EXTRA_TITLE, "smoke_sample.txt").putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, sampleFile.absolutePath).putExtra(CodeEditorActivity.EXTRA_CONTENT, sampleFile.readText())
        ).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch<HexEditorActivity>(
            Intent(ctx, HexEditorActivity::class.java).putExtra(HexEditorActivity.EXTRA_FILE_PATH, sampleFile.absolutePath)
        ).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch<TerminalActivity>(
            Intent(ctx, TerminalActivity::class.java).putExtra(TerminalActivity.EXTRA_INITIAL_DIR, ctx.filesDir.absolutePath)
        ).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }

        ActivityScenario.launch(ScriptRunnerActivity::class.java).use { scenario ->
            scenario.onActivity { act -> assertNotNull(act) }
        }
    }

    @Test
    fun shareIntentLocatesAndScrollsToTargetFile() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val testDir = File(ctx.filesDir, "locate_test_dir").apply {
            deleteRecursively()
            mkdirs()
        }
        for (i in 1..30) {
            File(testDir, "00_dummy_%02d.txt".format(i)).writeText("dummy $i")
        }
        val targetFile = File(testDir, "ICBM 洲际导弹全弹道打击模拟.html").apply {
            writeText("<html><body>ICBM</body></html>")
        }

        val shareIntent = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/html"
            putExtra(Intent.EXTRA_STREAM, android.net.Uri.fromFile(targetFile))
        }

        ActivityScenario.launch<MainActivity>(shareIntent).use { scenario ->
            Thread.sleep(1000)
            scenario.onActivity { act ->
                val leftLvField = MainActivity::class.java.getDeclaredField("leftListView").apply { isAccessible = true }
                val leftAdapterField = MainActivity::class.java.getDeclaredField("leftAdapter").apply { isAccessible = true }
                val lv = leftLvField.get(act) as androidx.recyclerview.widget.RecyclerView
                val adapter = leftAdapterField.get(act) as com.shadiao.manager.browser.PaneAdapter

                org.junit.Assert.assertEquals(targetFile.absolutePath, adapter.highlightedPath)
                val firstVisible = (lv.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)
                    ?.findFirstVisibleItemPosition() ?: 0
                org.junit.Assert.assertTrue(
                    "RecyclerView should scroll down to located item, firstVisiblePosition=$firstVisible",
                    firstVisible > 0
                )
            }
        }
    }
}
