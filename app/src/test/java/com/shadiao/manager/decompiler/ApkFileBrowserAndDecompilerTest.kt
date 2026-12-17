package com.shadiao.manager.decompiler

import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.browser.EntryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkFileBrowserAndDecompilerTest {

    @Test
    fun browserListsDirectoriesAndClassifiesEntries() {
        val tempZip = File.createTempFile("test_apk_", ".apk")
        tempZip.deleteOnExit()
        ZipOutputStream(tempZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("<manifest/>".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("res/layout/activity_main.xml"))
            zos.write("<LinearLayout/>".toByteArray())
            zos.closeEntry()
        }

        val browser = ApkFileBrowser()
        val rootEntries = browser.listDirectory(tempZip, "")
        assertEquals(3, rootEntries.size)
        assertTrue(rootEntries.any { it.isDirectory && it.name == "res" })
        assertTrue(rootEntries.any { it.name == "AndroidManifest.xml" && it.type == EntryType.XML })
        assertTrue(rootEntries.any { it.name == "classes.dex" && it.type == EntryType.DEX })

        val layoutEntries = browser.listDirectory(tempZip, "res/layout")
        assertEquals(1, layoutEntries.size)
        assertEquals("activity_main.xml", layoutEntries.first().name)
    }

    @Test
    fun descriptorToJavaNameConvertsCorrectly() {
        val engine = DecompilerEngine()
        assertEquals(
            "com.shadiao.manager.MainActivity",
            engine.descriptorToJavaName("Lcom/shadiao/manager/MainActivity;")
        )
    }
}
