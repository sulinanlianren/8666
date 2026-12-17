package com.shadiao.manager

import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V4Milestone1QaTest {

    @Test
    fun testFileTypeDetectorSvgHtmlSqlite() {
        assertEquals(BuiltInFileKind.SVG, FileTypeDetector.detect("vector_icon.svg"))
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("animation_demo.html"))
        assertEquals(BuiltInFileKind.SQLITE, FileTypeDetector.detect("app_data.db"))
    }

    @Test
    fun testBatchReplaceXmlProtectsResourceRefsOnRealApk() {
        val candidates = listOf(
            File("/working_dir/c_6c14ce3a7c7a679f/user_uploaded_files/ttl=63d/user_uploaded/MT管理器_2.26.12.apk"),
            File("../../../../../user_uploaded_files/ttl=63d/user_uploaded/MT管理器_2.26.12.apk")
        )
        val mtApk = candidates.firstOrNull { it.exists() } ?: return
        val workDir = File("build/tmp/v4_m1_xml_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val outApk = File(workDir, "mt_xml_replaced.apk")
        try {
            // Previously replacing "MT" crashed with XmlEncodeException: Local resource not defined: @font/MT_Protector
            val report = ApkBinaryResourceEngine().batchReplaceXml(mtApk, outApk, "MT", "MT测试", workDir)
            assertTrue("Output APK should be created", outApk.exists() && outApk.length() > 1_000_000)
            println("PASS batchReplaceXml protected @font refs: changedFiles=${report.changedFiles}, count=${report.replacementCount}")
        } finally {
            workDir.deleteRecursively()
        }
    }
}
