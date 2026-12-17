package com.shadiao.manager

import com.shadiao.manager.browser.UriPathResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UriPathResolverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun matchesCustomFileProviderSuffixWithSpacesAndChinese() {
        val sdRoot = tmp.newFolder("sdcard")
        val targetDir = File(sdRoot, "Download/Quark/测试 文件夹").apply { mkdirs() }
        val targetFile = File(targetDir, "我的 安装包 (1).apk").apply { writeText("apk") }

        val resolved = UriPathResolver.matchRelativePathUnderRoot(
            "/custom_provider_alias/Download/Quark/测试 文件夹/我的 安装包 (1).apk",
            sdRoot
        )
        assertNotNull(resolved)
        assertEquals(targetFile.absolutePath, resolved!!.absolutePath)
    }

    @Test
    fun searchesNestedWeChatAndDownloadSubdirsByNameAndSize() {
        val sdRoot = tmp.newFolder("sdcard2")
        val mmDir = File(sdRoot, "Android/data/com.tencent.mm/MicroMsg/Download").apply { mkdirs() }
        val target = File(mmDir, "document_v2.pdf").apply { writeText("123456789") }

        val found = UriPathResolver.searchCommonDirsForFile(sdRoot, "document_v2.pdf", 9L)
        assertNotNull(found)
        assertEquals(target.absolutePath, found!!.absolutePath)
    }

    @Test
    fun rejectsWrongSizeWhenSearchingCommonDirs() {
        val sdRoot = tmp.newFolder("sdcard3")
        val dlDir = File(sdRoot, "Download").apply { mkdirs() }
        File(dlDir, "same_name.zip").writeText("short")

        val found = UriPathResolver.searchCommonDirsForFile(sdRoot, "same_name.zip", 99999L)
        assertNull(found)
    }

    @Test
    fun locatesRealUserHtmlFileInPopulatedDownloadFolder() {
        val sdRoot = tmp.newFolder("sdcard_icbm")
        val dlDir = File(sdRoot, "Download").apply { mkdirs() }
        for (i in 1..25) {
            File(dlDir, "AAA_file_%02d.txt".format(i)).writeText("dummy $i")
        }
        val target = File(dlDir, "ICBM 洲际导弹全弹道打击模拟.html").apply {
            writeText("<html><body>ICBM 3D</body></html>")
        }

        val resolved = UriPathResolver.matchRelativePathUnderRoot(
            "/storage/emulated/0/Download/ICBM 洲际导弹全弹道打击模拟.html",
            sdRoot
        )
        assertNotNull(resolved)
        assertEquals(target.absolutePath, resolved!!.absolutePath)

        val listing = com.shadiao.manager.browser.DualPaneFsManager().listLocalDirectory(
            dir = dlDir,
            showHidden = false,
            sortBy = com.shadiao.manager.settings.SortBy.NAME,
            ascending = true
        )
        val idx = listing.items.indexOfFirst { !it.isParentLink && it.path == target.absolutePath }
        org.junit.Assert.assertTrue("Expected target file below top screen (idx=$idx)", idx >= 20)
    }
}
