package com.shadiao.manager

import com.shadiao.manager.repacker.ApkSignatureBypassPatcher
import com.shadiao.manager.repacker.BatchPackageInstaller
import com.shadiao.manager.settings.FileProtectionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch4FeaturesTest {

    @Test
    fun `signature bypass identifies user signature check methods and ignores framework`() {
        assertTrue(
            ApkSignatureBypassPatcher.isSignatureCheckMethod(
                "Lcom/example/app/SecurityUtil;",
                "checkSignature",
                "Z"
            )
        )
        assertTrue(
            ApkSignatureBypassPatcher.isSignatureCheckMethod(
                "Lcom/example/app/SecurityUtil;",
                "verifySign",
                "Z"
            )
        )
        assertFalse(
            ApkSignatureBypassPatcher.isSignatureCheckMethod(
                "Landroid/content/pm/PackageManager;",
                "checkSignatures",
                "I"
            )
        )
        assertFalse(
            ApkSignatureBypassPatcher.isSignatureCheckMethod(
                "Lcom/example/app/SecurityUtil;",
                "checkSignature",
                "V"
            )
        )
    }

    @Test
    fun `patchBooleanMethodsToTrue rewrites matching smali method body`() {
        val smali = """
            .class public Lcom/example/Sec;
            .super Ljava/lang/Object;

            .method public static checkSignature(Landroid/content/Context;)Z
                .locals 1
                const/4 v0, 0x0
                return v0
            .end method

            .method public static otherMethod()V
                .locals 0
                return-void
            .end method
        """.trimIndent()

        val patched = ApkSignatureBypassPatcher.patchBooleanMethodsToTrue(
            smali,
            setOf("checkSignature" to "Z")
        )
        assertTrue(patched.contains("const/4 v0, 0x1"))
        assertFalse(patched.contains("const/4 v0, 0x0"))
        assertTrue(patched.contains("otherMethod()V"))
    }

    @Test
    fun `file protection guard blocks critical paths, exact matches, and ancestor folders`() {
        val protectedSet = setOf("/storage/emulated/0/Keys/release.jks")

        assertTrue(FileProtectionGuard.isProtected("/", protectedSet))
        assertTrue(FileProtectionGuard.isProtected("/storage/emulated/0/", protectedSet))
        assertTrue(FileProtectionGuard.isProtected("/storage/emulated/0/Keys/release.jks", protectedSet))
        assertTrue(FileProtectionGuard.isProtected("/storage/emulated/0/Keys", protectedSet))
        assertFalse(FileProtectionGuard.isProtected("/storage/emulated/0/Download/temp.apk", protectedSet))
        assertFalse(
            FileProtectionGuard.isProtected(
                "/storage/emulated/0/Keys/release.jks",
                protectedSet,
                protectionEnabled = false
            )
        )
    }

    @Test
    fun `pin validation accepts 4 to 8 digits only`() {
        assertTrue(FileProtectionGuard.isValidPin("1234"))
        assertTrue(FileProtectionGuard.isValidPin("12345678"))
        assertFalse(FileProtectionGuard.isValidPin("123"))
        assertFalse(FileProtectionGuard.isValidPin("123456789"))
        assertFalse(FileProtectionGuard.isValidPin("12a4"))
    }

    @Test
    fun `batch package installer builds safe shell commands and detects success`() {
        val installCmd = BatchPackageInstaller.buildSilentInstallCommand("/sdcard/My App's/test.apk")
        assertTrue(installCmd.startsWith("pm install -r -d "))
        assertTrue(installCmd.contains("test.apk"))

        val uninstallCmd = BatchPackageInstaller.buildSilentUninstallCommand("com.example.demo", keepData = true)
        assertEquals("pm uninstall -k 'com.example.demo' 2>&1", uninstallCmd)

        assertTrue(BatchPackageInstaller.isPmSuccess(listOf("Success")))
        assertFalse(BatchPackageInstaller.isPmSuccess(listOf("Failure [INSTALL_FAILED_ALREADY_EXISTS]")))
        assertFalse(BatchPackageInstaller.isPmSuccess(null))
    }
}
