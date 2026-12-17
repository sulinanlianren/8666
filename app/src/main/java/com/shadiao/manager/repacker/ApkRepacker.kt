package com.shadiao.manager.repacker

import android.content.Context
import brut.androlib.Config
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

data class RepackResult(
    val outputApk: File,
    val verifiedSchemes: List<String>,
    val note: String
)

class ApkRepacker {

    private val zipAligner = ApkZipAligner()

    fun verifyEnginesLoaded(): String {
        val smaliOpts = SmaliOptions()
        val apktoolCfg = Config()
        val signerBuilderClass = ApkSigner.Builder::class.java.simpleName
        return "smali(api=${smaliOpts.apiLevel}) + apktool(jobs=${apktoolCfg.jobs}) + apksig($signerBuilderClass)"
    }

    /**
     * Compiles a single edited Smali class and patches only that class inside the target DEX file.
     * Avoids full DEX disassembly/reassembly so large 100MB+ APKs do not OOM.
     */
    fun recompileSingleSmaliClass(
        apkFile: File,
        dexEntryName: String,
        classDescriptor: String,
        editedSmaliText: String,
        workDir: File
    ): File {
        val origDex = DexFileFactory.loadDexEntry(
            apkFile,
            dexEntryName,
            true,
            Opcodes.getDefault()
        ).dexFile

        workDir.mkdirs()
        val smaliFile = File(workDir, "patch_${System.currentTimeMillis()}.smali")
        val patchDexFile = File(workDir, "patch_${System.currentTimeMillis()}.dex")
        val mergedDexFile = File(workDir, "merged_${System.currentTimeMillis()}.dex")

        try {
            smaliFile.writeText(editedSmaliText, Charsets.UTF_8)

            val smaliOpts = SmaliOptions().apply {
                apiLevel = origDex.opcodes.api
                outputDexFile = patchDexFile.absolutePath
            }
            val assembled = try {
                Smali.assemble(smaliOpts, smaliFile.absolutePath)
            } catch (e: Exception) {
                throw IllegalArgumentException(
                    "Smali 语法错误，编译失败：${e.cause?.message ?: e.message}",
                    e
                )
            }
            if (!assembled || !patchDexFile.exists()) {
                throw IllegalArgumentException("Smali 编译失败，请检查语法是否正确")
            }

            val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
            val newClassDef = patchDex.classes.firstOrNull { it.type == classDescriptor }
                ?: patchDex.classes.firstOrNull()
                ?: throw IllegalStateException("编译后的 DEX 中未包含类定义")

            val dexPool = DexPool(origDex.opcodes)
            var replaced = false
            for (cls in origDex.classes) {
                if (cls.type == classDescriptor) {
                    dexPool.internClass(newClassDef)
                    replaced = true
                } else {
                    dexPool.internClass(cls)
                }
            }
            if (!replaced) {
                dexPool.internClass(newClassDef)
            }
            dexPool.writeTo(FileDataStore(mergedDexFile))
            return mergedDexFile
        } finally {
            smaliFile.delete()
            patchDexFile.delete()
        }
    }

    /**
     * Repacks APK with replaced entries (e.g. patched DEX or resources), 4-byte aligns,
     * signs with v1+v2+v3 schemes, and verifies the resulting APK signature.
     */
    fun repackAndSign(
        sourceApk: File,
        outputApk: File,
        replacements: Map<String, File>,
        keystoreStream: InputStream,
        keystorePass: String = "shadiao123",
        keyAlias: String = "shadiao",
        keyPass: String = "shadiao123",
        removedEntries: Set<String> = emptySet(),
        v1Enabled: Boolean = true,
        v2Enabled: Boolean = true,
        v3Enabled: Boolean = true
    ): RepackResult {
        outputApk.parentFile?.mkdirs()
        val alignedApk = File(outputApk.parentFile, "${outputApk.name}.aligned.tmp")
        val tempSignedApk = File(outputApk.parentFile, "${outputApk.name}.signed.tmp")

        try {
            zipAligner.repackAndAlign(sourceApk, alignedApk, replacements, removedEntries)

            val ks = KeyStore.getInstance("PKCS12")
            keystoreStream.use { ks.load(it, keystorePass.toCharArray()) }

            val privateKey = ks.getKey(keyAlias, keyPass.toCharArray()) as PrivateKey
            val certs = ks.getCertificateChain(keyAlias)
                .map { it as X509Certificate }

            val signerConfig = ApkSigner.SignerConfig.Builder(
                keyAlias,
                privateKey,
                certs
            ).build()

            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(alignedApk)
                .setOutputApk(tempSignedApk)
                .setV1SigningEnabled(v1Enabled)
                .setV2SigningEnabled(v2Enabled)
                .setV3SigningEnabled(v3Enabled)
                .build()
                .sign()

            val verifyResult = ApkVerifier.Builder(tempSignedApk).build().verify()
            if (!verifyResult.isVerified) {
                val err = verifyResult.errors.joinToString("; ") { it.toString() }
                throw IllegalStateException("重打包后签名校验失败: $err")
            }

            if (outputApk.exists()) outputApk.delete()
            if (!tempSignedApk.renameTo(outputApk)) {
                tempSignedApk.copyTo(outputApk, overwrite = true)
                tempSignedApk.delete()
            }

            val schemes = buildList {
                if (verifyResult.isVerifiedUsingV1Scheme) add("v1")
                if (verifyResult.isVerifiedUsingV2Scheme) add("v2")
                if (verifyResult.isVerifiedUsingV3Scheme) add("v3")
            }

            return RepackResult(
                outputApk = outputApk,
                verifiedSchemes = schemes,
                note = "重打包已使用新签名，与原版不同；若原应用校验签名可能会闪退"
            )
        } finally {
            alignedApk.delete()
            tempSignedApk.delete()
        }
    }

    fun openBundledKeystore(context: Context): InputStream {
        return context.assets.open("shadiao_repack.p12")
    }
}
