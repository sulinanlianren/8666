package com.shadiao.manager.repacker

import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.reandroid.apk.ApkModule
import com.shadiao.manager.decompiler.DecompilerEngine
import java.io.File

/**
 * Injects a self-contained `ContentProvider` (`com.shadiao.injected.ShadiaoFileProvider`)
 * into the target APK's DEX and registers it in `AndroidManifest.xml` via ARSCLib XML round-trip.
 */
class ApkFileProviderInjector(
    private val decompiler: DecompilerEngine = DecompilerEngine(),
    private val binaryEngine: ApkBinaryResourceEngine = ApkBinaryResourceEngine()
) {

    data class InjectionResult(
        val unsignedApk: File,
        val authority: String,
        val providerClass: String,
        val targetDex: String
    )

    fun inject(
        sourceApk: File,
        unsignedOutputApk: File,
        customAuthority: String? = null,
        workDir: File
    ): InjectionResult {
        require(sourceApk.isFile) { "APK 文件不存在" }
        workDir.mkdirs()

        val module = ApkModule.loadApkFile(sourceApk)
        val pkgName = try {
            module.getAndroidManifest()?.getPackageName()?.takeIf { it.isNotBlank() }
                ?: error("无法读取目标 APK 包名")
        } finally {
            module.close()
        }

        val authority = customAuthority?.trim()?.takeIf { it.isNotEmpty() }
            ?: "$pkgName.shadiao.fileprovider"
        val providerClass = "com.shadiao.injected.ShadiaoFileProvider"
        val providerDescriptor = "Lcom/shadiao/injected/ShadiaoFileProvider;"

        // 1. Decode workspace to edit AndroidManifest.xml cleanly
        val workspace = File(workDir, "fp_workspace")
        binaryEngine.exportTranslationWorkspace(sourceApk, workspace)
        val manifestFile = File(workspace, "AndroidManifest.xml")
        require(manifestFile.isFile) { "解码工作区中缺少 AndroidManifest.xml" }

        val manifestText = manifestFile.readText(Charsets.UTF_8)
        require(!manifestText.contains("android:authorities=\"$authority\"")) {
            "AndroidManifest.xml 中已存在相同的 authority：$authority"
        }
        require(!manifestText.contains("android:name=\"$providerClass\"")) {
            "AndroidManifest.xml 中已注入过 $providerClass"
        }

        val providerTag = """        <provider android:name="$providerClass" android:authorities="$authority" android:exported="false" android:grantUriPermissions="true" />"""
        val closeIdx = manifestText.lastIndexOf("</application>")
        require(closeIdx >= 0) { "AndroidManifest.xml 中未找到 </application> 节点" }

        val updatedManifest = manifestText.substring(0, closeIdx) +
            providerTag + "\n    " +
            manifestText.substring(closeIdx)
        manifestFile.writeText(updatedManifest, Charsets.UTF_8)

        val manifestUpdatedApk = File(workDir, "fp_manifest.apk")
        binaryEngine.rebuildTranslationWorkspace(workspace, manifestUpdatedApk)

        // 2. Compile self-contained ContentProvider Smali and merge into DEX
        val dexFiles = decompiler.listDexFiles(manifestUpdatedApk)
        require(dexFiles.isNotEmpty()) { "APK 中未找到 DEX 文件" }

        val smaliFile = File(workDir, "ShadiaoFileProvider.smali")
        val patchDexFile = File(workDir, "fp_patch.dex")
        val mergedDexFile = File(workDir, "fp_merged.dex")

        try {
            smaliFile.writeText(PROVIDER_SMALI, Charsets.UTF_8)
            val targetDex = dexFiles.last()
            val origDex = DexFileFactory.loadDexEntry(manifestUpdatedApk, targetDex, true, Opcodes.getDefault()).dexFile

            val smaliOpts = SmaliOptions().apply {
                apiLevel = origDex.opcodes.api
                outputDexFile = patchDexFile.absolutePath
            }
            val ok = Smali.assemble(smaliOpts, smaliFile.absolutePath)
            if (!ok || !patchDexFile.exists()) {
                throw IllegalStateException("FileProvider Smali 编译失败")
            }

            val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
            val providerDef = patchDex.classes.firstOrNull { it.type == providerDescriptor }
                ?: throw IllegalStateException("编译后的 DEX 缺少 ShadiaoFileProvider")

            var finalDexEntry = targetDex
            try {
                val dexPool = DexPool(origDex.opcodes)
                for (cls in origDex.classes) {
                    if (cls.type != providerDescriptor) dexPool.internClass(cls)
                }
                dexPool.internClass(providerDef)
                dexPool.writeTo(FileDataStore(mergedDexFile))
            } catch (_: Exception) {
                // If last DEX is near 64K limit, emit a new contiguous classesN.dex
                finalDexEntry = "classes${dexFiles.size + 1}.dex"
                val dexPool = DexPool(origDex.opcodes)
                dexPool.internClass(providerDef)
                dexPool.writeTo(FileDataStore(mergedDexFile))
            }

            ApkZipAligner().repackAndAlign(
                sourceApk = manifestUpdatedApk,
                alignedOutApk = unsignedOutputApk,
                replacements = mapOf(finalDexEntry to mergedDexFile)
            )

            return InjectionResult(
                unsignedApk = unsignedOutputApk,
                authority = authority,
                providerClass = providerClass,
                targetDex = finalDexEntry
            )
        } finally {
            smaliFile.delete()
            patchDexFile.delete()
            mergedDexFile.delete()
            manifestUpdatedApk.delete()
        }
    }

    companion object {
        private val PROVIDER_SMALI = """
            .class public Lcom/shadiao/injected/ShadiaoFileProvider;
            .super Landroid/content/ContentProvider;

            .method public constructor <init>()V
                .locals 0
                invoke-direct {p0}, Landroid/content/ContentProvider;-><init>()V
                return-void
            .end method

            .method public onCreate()Z
                .locals 1
                const/4 v0, 0x1
                return v0
            .end method

            .method public getType(Landroid/net/Uri;)Ljava/lang/String;
                .locals 1
                const-string v0, "application/octet-stream"
                return-object v0
            .end method

            .method public query(Landroid/net/Uri;[Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Ljava/lang/String;)Landroid/database/Cursor;
                .locals 1
                const/4 v0, 0x0
                return-object v0
            .end method

            .method public insert(Landroid/net/Uri;Landroid/content/ContentValues;)Landroid/net/Uri;
                .locals 1
                const/4 v0, 0x0
                return-object v0
            .end method

            .method public delete(Landroid/net/Uri;Ljava/lang/String;[Ljava/lang/String;)I
                .locals 1
                const/4 v0, 0x0
                return v0
            .end method

            .method public update(Landroid/net/Uri;Landroid/content/ContentValues;Ljava/lang/String;[Ljava/lang/String;)I
                .locals 1
                const/4 v0, 0x0
                return v0
            .end method

            .method public openFile(Landroid/net/Uri;Ljava/lang/String;)Landroid/os/ParcelFileDescriptor;
                .locals 4
                invoke-virtual {p0}, Landroid/content/ContentProvider;->getContext()Landroid/content/Context;
                move-result-object v0
                if-eqz v0, :cond_null
                invoke-virtual {v0}, Landroid/content/Context;->getFilesDir()Ljava/io/File;
                move-result-object v1
                invoke-virtual {p1}, Landroid/net/Uri;->getPath()Ljava/lang/String;
                move-result-object v2
                if-nez v2, :cond_path
                const-string v2, ""
                :cond_path
                new-instance v3, Ljava/io/File;
                invoke-direct {v3, v1, v2}, Ljava/io/File;-><init>(Ljava/io/File;Ljava/lang/String;)V
                invoke-static {p2}, Landroid/os/ParcelFileDescriptor;->parseMode(Ljava/lang/String;)I
                move-result v0
                invoke-static {v3, v0}, Landroid/os/ParcelFileDescriptor;->open(Ljava/io/File;I)Landroid/os/ParcelFileDescriptor;
                move-result-object v0
                return-object v0
                :cond_null
                new-instance v0, Ljava/io/FileNotFoundException;
                const-string v1, "Context unavailable"
                invoke-direct {v0, v1}, Ljava/io/FileNotFoundException;-><init>(Ljava/lang/String;)V
                throw v0
            .end method
        """.trimIndent()
    }
}
