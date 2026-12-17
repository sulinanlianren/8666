package com.shadiao.manager.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ApkParserTest {

    @Test
    fun sha256HexFormatsCorrectly() {
        val parser = ApkParser()
        val hex = parser.sha256Hex(byteArrayOf(0x01, 0x02, 0x03))
        assertEquals(32 * 3 - 1, hex.length)
        assertTrue(hex.contains(":"))
    }

    @Test
    fun verifySignatureHandlesMissingFileGracefully() {
        val parser = ApkParser()
        val (sha, schemes) = parser.verifySignature(File("non_existent_test.apk"))
        assertTrue(sha.startsWith("校验异常"))
        assertTrue(schemes.isEmpty())
    }
}
