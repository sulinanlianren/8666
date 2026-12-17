package com.shadiao.manager

import com.android.apksig.ApkVerifier
import com.reandroid.apk.ApkModule
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexRepartitioner
import com.shadiao.manager.decompiler.DexStringDecoder
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkDataReuseOptimizer
import com.shadiao.manager.repacker.ApkFileProviderInjector
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkSignatureBypassPatcher
import com.shadiao.manager.repacker.ApkZipAligner
import com.shadiao.manager.repacker.DexLogInjector
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class Real12321ApkAll15FunctionsTest {

    private lateinit var apkFile: File
    private lateinit var keystoreFile: File
    private lateinit var workRoot: File
    private val decompiler = DecompilerEngine()
    private val binEngine = ApkBinaryResourceEngine()
    private val repacker = ApkRepacker()

    @Before
    fun setup() {
        val candidates = listOf(
            File("/working_dir/c_6c14ce3a7c7a679f/user_uploaded_files/ttl=63d/user_uploaded/12321助手_3.3.0.apk"),
            File("../../../../../user_uploaded_files/ttl=63d/user_uploaded/12321助手_3.3.0.apk"),
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        )
        apkFile = candidates.firstOrNull { it.isFile }
            ?: error("找不到测试 APK（请先执行 assembleDebug）")
        val ksCandidates = listOf(
            File("src/main/assets/shadiao_repack.p12"),
            File("app/src/main/assets/shadiao_repack.p12")
        )
        keystoreFile = ksCandidates.firstOrNull { it.exists() } ?: error("shadiao_repack.p12 not found")
        workRoot = File("build/tmp/real_12321_test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun verifyApk(apk: File, label: String, requireSignature: Boolean = true): String {
        assertTrue("[$label] output missing: ${apk.absolutePath}", apk.exists() && apk.length() > 100_000)
        ZipFile(apk).use { z ->
            assertTrue("[$label] missing AndroidManifest.xml", z.getEntry("AndroidManifest.xml") != null)
            assertTrue("[$label] missing resources.arsc", z.getEntry("resources.arsc") != null)
            assertTrue("[$label] missing classes.dex", z.getEntry("classes.dex") != null)
        }
        val module = ApkModule.loadApkFile(apk)
        val pkg = module.getAndroidManifest()?.getPackageName().orEmpty()
        assertTrue("[$label] packageName blank", pkg.isNotBlank())
        if (requireSignature) {
            val res = ApkVerifier.Builder(apk).build().verify()
            assertTrue("[$label] apksig verify failed: ${res.errors}", res.isVerified)
        }
        println("PASS [$label]: size=${apk.length()}, pkg=$pkg")
        return pkg
    }

    @Test
    fun test01_ApkSign_V1V2V3() {
        val out = File(workRoot, "01_signed.apk")
        val signRes = keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(apkFile, out, emptyMap(), ks, v1Enabled = true, v2Enabled = true, v3Enabled = true)
        }
        assertTrue("Expected V1/V2/V3 schemes, got ${signRes.verifiedSchemes}", signRes.verifiedSchemes.isNotEmpty())
        verifyApk(out, "01_APK签名")
    }

    @Test
    fun test02_ApkOptimize() {
        val out = File(workRoot, "02_aligned.apk")
        ApkZipAligner().repackAndAlign(apkFile, out)
        val outSigned = File(workRoot, "02_aligned_signed.apk")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(out, outSigned, emptyMap(), ks)
        }
        verifyApk(outSigned, "02_APK优化")
    }

    @Test
    fun test03_ApkCoexist() {
        val unsigned = File(workRoot, "03_coexist_u.apk")
        val out = File(workRoot, "03_coexist.apk")
        val report = binEngine.makeCoexistenceVariant(apkFile, unsigned, "com.example.clone12321")
        println("Coexist report: $report")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(unsigned, out, emptyMap(), ks)
        }
        val pkg = verifyApk(out, "03_APK共存")
        assertTrue("Coexist package mismatch: $pkg", pkg == "com.example.clone12321")
    }

    @Test
    fun test04_ResPrune() {
        val unsigned = File(workRoot, "04_prune_u.apk")
        val out = File(workRoot, "04_prune.apk")
        val removed = binEngine.pruneUnusedResourceSpecs(apkFile, unsigned)
        println("ResPrune removed specs: $removed")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(unsigned, out, emptyMap(), ks)
        }
        verifyApk(out, "04_RES资源精简")
    }

    @Test
    fun test05_SignatureBypass() {
        val workDir = File(workRoot, "05_pms_work").apply { mkdirs() }
        val unsigned = File(workRoot, "05_pms_u.apk")
        val out = File(workRoot, "05_pms.apk")
        val patchRes = ApkSignatureBypassPatcher(decompiler).patch(apkFile, unsigned, workDir)
        println("SigBypass: mode=${patchRes.hookMode}, pkg=${patchRes.packageName}, sha1=${patchRes.certSha1Preview}")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(unsigned, out, emptyMap(), ks)
        }
        verifyApk(out, "05_去除签名校验")
    }

    @Test
    fun test06_DataReuseOptimize() {
        val out = File(workRoot, "06_reuse.apk")
        val report = keystoreFile.inputStream().use { ks ->
            ApkDataReuseOptimizer().optimize(apkFile, out, repacker, ks)
        }
        println("DataReuse: total=${report.totalEntries}, aligned=${report.storedAlignedEntries}, dupGroups=${report.duplicateGroups}")
        verifyApk(out, "06_数据复用优化")
    }

    @Test
    fun test07_LogInjection() {
        val dexFiles = decompiler.listDexFiles(apkFile)
        assertTrue("No dex files", dexFiles.isNotEmpty())
        val firstDex = dexFiles.first()
        val classes = decompiler.listDexClasses(apkFile, firstDex, "")
        assertTrue("No classes in $firstDex", classes.isNotEmpty())
        val target = classes.firstOrNull { it.descriptor.contains("AppContextImp") } ?: classes.firstOrNull { !it.descriptor.contains("$") && !it.descriptor.endsWith("BuildConfig;") } ?: classes.first()
        val workDir = File(workRoot, "07_log_work").apply { mkdirs() }
        val inj = DexLogInjector(decompiler).injectIntoClass(apkFile = apkFile, dexEntryName = firstDex, classDescriptor = target.descriptor, workDir = workDir)
        println("LogInject: class=${inj.targetClassName}, methods=${inj.injectedMethodCount}")
        val out = File(workRoot, "07_logged.apk")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(apkFile, out, inj.patchedDexFiles, ks)
        }
        verifyApk(out, "07_注入日志记录")
    }

    @Test
    fun test08_FileProviderInjection() {
        val workDir = File(workRoot, "08_fp_work").apply { mkdirs() }
        val unsigned = File(workRoot, "08_fp_u.apk")
        val out = File(workRoot, "08_fp.apk")
        val inj = ApkFileProviderInjector(decompiler).inject(sourceApk = apkFile, unsignedOutputApk = unsigned, customAuthority = null, workDir = workDir)
        println("FileProvider: class=${inj.providerClass}, auth=${inj.authority}, dex=${inj.targetDex}")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(unsigned, out, emptyMap(), ks)
        }
        verifyApk(out, "08_注入文件提供器")
    }

    @Test
    fun test09_XmlTranslationMode_DecodeManifestAndStrings() {
        val xmlDecoder = XmlResourceDecoder()
        val manifestXml = xmlDecoder.decodeXml(apkFile, "AndroidManifest.xml")
        assertTrue("Manifest decode empty", manifestXml.contains("<manifest") && manifestXml.contains("package="))
        val stringsXml = xmlDecoder.decodeStringsXml(apkFile)
        assertTrue("strings.xml decode empty", stringsXml.contains("<resources") && stringsXml.contains("<string"))
        val ws = File(workRoot, "09_trans_ws")
        binEngine.exportTranslationWorkspace(apkFile, ws)
        val rebuiltU = File(workRoot, "09_trans_u.apk")
        binEngine.rebuildTranslationWorkspace(ws, rebuiltU)
        val out = File(workRoot, "09_trans.apk")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(rebuiltU, out, emptyMap(), ks)
        }
        verifyApk(out, "09_XML翻译模式")
    }

    @Test
    fun test10_XmlBatchReplace() {
        val workDir = File(workRoot, "10_xml_work").apply { mkdirs() }
        val unsigned = File(workRoot, "10_xml_u.apk")
        val out = File(workRoot, "10_xml.apk")
        val targetStr = if (apkFile.name == "app-debug.apk") "android" else "12321"
        val report = binEngine.batchReplaceXml(apkFile, unsigned, targetStr, "${targetStr}Test", workDir)
        println("XmlBatchReplace: changedFiles=${report.changedFiles}, count=${report.replacementCount}")
        assertTrue("Expected at least 1 XML replacement", report.replacementCount > 0)
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(unsigned, out, emptyMap(), ks)
        }
        verifyApk(out, "10_XML批量替换")
    }

    @Test
    fun test11_12_ResObfuscateAndDeobfuscate() {
        val obfU = File(workRoot, "11_obf_u.apk")
        val obfOut = File(workRoot, "11_obf.apk")
        val changed = binEngine.changeResourceRoot(apkFile, obfU, "r/")
        println("ResObfuscate changed=$changed")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(obfU, obfOut, emptyMap(), ks)
        }
        verifyApk(obfOut, "11_RES资源混淆")

        val deobfU = File(workRoot, "12_deobf_u.apk")
        val deobfOut = File(workRoot, "12_deobf.apk")
        val restored = binEngine.restoreResourceNames(obfOut, deobfU)
        println("ResDeobfuscate restored=$restored")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(deobfU, deobfOut, emptyMap(), ks)
        }
        verifyApk(deobfOut, "12_RES反资源混淆")
    }

    @Test
    fun test13_DexStringDecoder() {
        val reportFile = File(workRoot, "13_dex_strings.txt")
        val count = DexStringDecoder(decompiler).writeReport(apkFile, reportFile)
        println("DexStringDecoder report count=$count, fileSize=${reportFile.length()}")
        assertTrue("Report file missing", reportFile.exists())
        val applyDir = File(workRoot, "13_apply").apply { mkdirs() }
        val applyRes = DexStringDecoder(decompiler).applyDecodedStrings(apkFile, applyDir)
        println("DexStringDecoder apply: classes=${applyRes.modifiedClasses}, replaced=${applyRes.replacedStrings}")
        if (applyRes.replacedStrings > 0) {
            val out = File(workRoot, "13_str_decrypted.apk")
            keystoreFile.inputStream().use { ks ->
                repacker.repackAndSign(apkFile, out, applyRes.patchedDexFiles, ks)
            }
            verifyApk(out, "13_DEX字符串解密")
        }
    }

    @Test
    fun test14_DexAntiObfuscation_StatsAndSearch() {
        val dexFiles = decompiler.listDexFiles(apkFile)
        assertTrue(dexFiles.isNotEmpty())
        val classes = decompiler.listDexClasses(apkFile, dexFiles.first(), "")
        val queryStr = if (apkFile.name == "app-debug.apk") "MainActivity" else "12321"
        val hits = DexGlobalSearcher(decompiler).searchAcrossDex(apkFile, queryStr, ignoreCase = true, maxResults = 20)
        println("PASS [14_DEX混淆对抗]: dexCount=${dexFiles.size}, classCount=${classes.size}, hits=${hits.size}")
        assertTrue("Expected classes > 0", classes.isNotEmpty())
    }

    @Test
    fun test15_DexRepartition() {
        val workDir = File(workRoot, "15_repart").apply { mkdirs() }
        val data = DexRepartitioner(decompiler).repartition(apkFile, workDir, 2500)
        println("DexRepartition: orig=${data.originalDexCount}, new=${data.outputDexCount}, classes=${data.classCount}")
        val out = File(workRoot, "15_repart.apk")
        keystoreFile.inputStream().use { ks ->
            repacker.repackAndSign(apkFile, out, data.replacements, ks, removedEntries = data.removedEntries)
        }
        verifyApk(out, "15_DEX重新划分")
    }
}
