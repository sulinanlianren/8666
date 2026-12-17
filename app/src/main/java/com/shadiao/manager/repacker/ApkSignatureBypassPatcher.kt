package com.shadiao.manager.repacker

import com.android.apksig.ApkVerifier
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.reandroid.apk.ApkModule
import com.shadiao.manager.decompiler.DecompilerEngine
import java.io.File
import java.io.StringWriter
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.ZipFile

/**
 * Extracts the original APK signing certificate and injects a lightweight
 * `IPackageManager` proxy (`com.shadiao.pms.PmsHook`) so `PackageManager.getPackageInfo`
 * returns the original signature after re-signing.
 */
class ApkSignatureBypassPatcher(
    private val decompiler: DecompilerEngine = DecompilerEngine(),
    private val binaryEngine: ApkBinaryResourceEngine = ApkBinaryResourceEngine()
) {

    data class BypassOptions(
        val useOrigApk: Boolean = true,
        val origApkAssetPath: String = "assets/origin0.apk",
        val killCheckMethods: Boolean = true
    )

    data class PatchResult(
        val unsignedApk: File,
        val packageName: String,
        val hookMode: String,
        val certSha1Preview: String,
        val origApkEmbedded: Boolean = false,
        val killedCheckMethodsCount: Int = 0
    )

    fun patch(
        sourceApk: File,
        unsignedOutputApk: File,
        workDir: File,
        options: BypassOptions = BypassOptions()
    ): PatchResult {
        require(sourceApk.isFile) { "APK 文件不存在" }
        workDir.mkdirs()

        val origCertBytes = extractOriginalCertificateBytes(sourceApk)
            ?: throw IllegalStateException("未能从原 APK 中提取签名证书，无法生成签名伪装补丁")
        val certB64 = Base64.getEncoder().encodeToString(origCertBytes)
        val certPreview = origCertBytes.take(8).joinToString("") { "%02X".format(it) }

        val module = ApkModule.loadApkFile(sourceApk)
        val pkgName: String
        val existingAppName: String?
        try {
            val manifest = module.getAndroidManifest() ?: error("APK 缺少 AndroidManifest.xml")
            pkgName = manifest.getPackageName()?.takeIf { it.isNotBlank() } ?: error("无法读取包名")
            manifest.ensureFullClassNames()
            existingAppName = manifest.applicationElement
                ?.searchAttributeByName("name")
                ?.valueAsString
                ?.takeIf { it.isNotBlank() }
        } finally {
            module.close()
        }

        val workspace = File(workDir, "pms_workspace")
        binaryEngine.exportTranslationWorkspace(sourceApk, workspace)
        val manifestFile = File(workspace, "AndroidManifest.xml")
        require(manifestFile.isFile) { "解码工作区缺少 AndroidManifest.xml" }

        var apkForDex = sourceApk
        val hookMode: String
        val patchedAppDexEntry: Pair<String, File>?

        if (existingAppName == null) {
            // Add android:name="com.shadiao.pms.PmsHookApp" to <application>
            val manifestText = manifestFile.readText(Charsets.UTF_8)
            val appTagRegex = Regex("""<application\b""")
            require(appTagRegex.containsMatchIn(manifestText)) { "Manifest 中未找到 <application> 标签" }
            val updatedManifest = appTagRegex.replaceFirst(
                manifestText,
                "<application android:name=\"com.shadiao.pms.PmsHookApp\""
            )
            manifestFile.writeText(updatedManifest, Charsets.UTF_8)
            val manifestApk = File(workDir, "pms_manifest.apk")
            binaryEngine.rebuildTranslationWorkspace(workspace, manifestApk)
            apkForDex = manifestApk
            hookMode = "新建 PmsHookApp 入口"
            patchedAppDexEntry = null
        } else {
            val fullAppName = if (existingAppName.startsWith(".")) pkgName + existingAppName else existingAppName
            val appDescriptor = "L${fullAppName.replace('.', '/')};"
            val (foundDex, patchedAppFile) = injectHookIntoExistingApp(apkForDex, appDescriptor, workDir)
            if (foundDex != null && patchedAppFile != null) {
                hookMode = "注入现有 Application ($fullAppName)"
                patchedAppDexEntry = foundDex to patchedAppFile
            } else {
                // Fallback: wrap via PmsHookApp if Application class is in a protected/missing DEX
                val manifestText = manifestFile.readText(Charsets.UTF_8)
                val updatedManifest = manifestText.replace(
                    Regex("android:name=\"[^\"]*\""),
                    "android:name=\"com.shadiao.pms.PmsHookApp\""
                )
                manifestFile.writeText(updatedManifest, Charsets.UTF_8)
                val manifestApk = File(workDir, "pms_manifest.apk")
                binaryEngine.rebuildTranslationWorkspace(workspace, manifestApk)
                apkForDex = manifestApk
                hookMode = "替换入口为 PmsHookApp"
                patchedAppDexEntry = null
            }
        }

        // Compile PmsHook (+ PmsHookApp) and merge into DEX
        val dexFiles = decompiler.listDexFiles(apkForDex)
        require(dexFiles.isNotEmpty()) { "APK 中未找到 DEX 文件" }

        val targetDexName = patchedAppDexEntry?.first ?: dexFiles.last()
        val sourceDexApk = patchedAppDexEntry?.second
        val baseDex = if (sourceDexApk != null) {
            DexFileFactory.loadDexFile(sourceDexApk, Opcodes.getDefault())
        } else {
            DexFileFactory.loadDexEntry(apkForDex, targetDexName, true, Opcodes.getDefault()).dexFile
        }

        val hookSmaliFile = File(workDir, "PmsHook.smali")
        val appSmaliFile = File(workDir, "PmsHookApp.smali")
        val patchDexFile = File(workDir, "pms_patch.dex")
        val mergedDexFile = File(workDir, "pms_merged.dex")

        try {
            hookSmaliFile.writeText(buildPmsHookSmali(certB64), Charsets.UTF_8)
            val smaliInputs = mutableListOf(hookSmaliFile.absolutePath)
            if (patchedAppDexEntry == null) {
                appSmaliFile.writeText(PMS_HOOK_APP_SMALI, Charsets.UTF_8)
                smaliInputs.add(appSmaliFile.absolutePath)
            }

            val smaliOpts = SmaliOptions().apply {
                apiLevel = baseDex.opcodes.api
                outputDexFile = patchDexFile.absolutePath
            }
            val ok = Smali.assemble(smaliOpts, smaliInputs)
            if (!ok || !patchDexFile.exists()) {
                throw IllegalStateException("PmsHook Smali 编译失败")
            }

            val patchDex = DexFileFactory.loadDexFile(patchDexFile, baseDex.opcodes)
            val patchTypes = patchDex.classes.map { it.type }.toSet()

            var killedMethodsCount = 0
            val killedClassMap = linkedMapOf<String, com.android.tools.smali.dexlib2.iface.ClassDef>()
            if (options.killCheckMethods) {
                val (patchedMap, count) = buildKilledCheckClasses(baseDex, workDir)
                killedClassMap.putAll(patchedMap)
                killedMethodsCount = count
            }

            var finalDexEntry = targetDexName
            try {
                val dexPool = DexPool(baseDex.opcodes)
                for (cls in baseDex.classes) {
                    if (cls.type !in patchTypes) {
                        dexPool.internClass(killedClassMap[cls.type] ?: cls)
                    }
                }
                for (cls in patchDex.classes) {
                    dexPool.internClass(cls)
                }
                dexPool.writeTo(FileDataStore(mergedDexFile))
            } catch (_: Exception) {
                // Overflow fallback: place PmsHook in a new contiguous classesN.dex
                finalDexEntry = "classes${dexFiles.size + 1}.dex"
                val dexPool = DexPool(baseDex.opcodes)
                for (cls in patchDex.classes) {
                    dexPool.internClass(cls)
                }
                dexPool.writeTo(FileDataStore(mergedDexFile))
            }

            val replacements = linkedMapOf<String, File>()
            if (patchedAppDexEntry != null && finalDexEntry != patchedAppDexEntry.first) {
                replacements[patchedAppDexEntry.first] = patchedAppDexEntry.second
            }
            replacements[finalDexEntry] = mergedDexFile

            var origCopyFile: File? = null
            var origEmbedded = false
            val assetEntry = options.origApkAssetPath.trim().trimStart('/')
            if (options.useOrigApk && assetEntry.isNotEmpty()) {
                origCopyFile = File(workDir, "origin_embed.apk")
                sourceApk.copyTo(origCopyFile, overwrite = true)
                replacements[assetEntry] = origCopyFile
                origEmbedded = true
            }

            ApkZipAligner().repackAndAlign(
                sourceApk = apkForDex,
                alignedOutApk = unsignedOutputApk,
                replacements = replacements
            )

            val modeSummary = buildString {
                append(hookMode)
                if (origEmbedded) append(" + 原包回填")
                if (killedMethodsCount > 0) append(" + 强力绕过 ${killedMethodsCount} 个校验方法")
            }

            return PatchResult(
                unsignedApk = unsignedOutputApk,
                packageName = pkgName,
                hookMode = modeSummary,
                certSha1Preview = certPreview,
                origApkEmbedded = origEmbedded,
                killedCheckMethodsCount = killedMethodsCount
            )
        } finally {
            File(workDir, "origin_embed.apk").delete()
            hookSmaliFile.delete()
            appSmaliFile.delete()
            patchDexFile.delete()
            mergedDexFile.delete()
            patchedAppDexEntry?.second?.delete()
            if (apkForDex != sourceApk) apkForDex.delete()
        }
    }

    private fun injectHookIntoExistingApp(
        apkFile: File,
        appDescriptor: String,
        workDir: File
    ): Pair<String?, File?> {
        val dexFiles = decompiler.listDexFiles(apkFile)
        for (dexName in dexFiles) {
            val origDex = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile
            val appClass = origDex.classes.firstOrNull { it.type == appDescriptor } ?: continue

            val sw = StringWriter()
            val writer = BaksmaliWriter(sw)
            ClassDefinition(BaksmaliOptions(), appClass).writeTo(writer)
            writer.flush()
            val origSmali = sw.toString()

            val updatedSmali = injectCallIntoApplicationSmali(origSmali) ?: return null to null
            val smaliFile = File(workDir, "app_hook_${System.currentTimeMillis()}.smali")
            val patchDexFile = File(workDir, "app_hook_${System.currentTimeMillis()}.dex")
            val mergedDexFile = File(workDir, "app_merged_${System.currentTimeMillis()}.dex")

            try {
                smaliFile.writeText(updatedSmali, Charsets.UTF_8)
                val opts = SmaliOptions().apply {
                    apiLevel = origDex.opcodes.api
                    outputDexFile = patchDexFile.absolutePath
                }
                if (!Smali.assemble(opts, smaliFile.absolutePath) || !patchDexFile.exists()) {
                    return null to null
                }
                val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
                val newClass = patchDex.classes.firstOrNull { it.type == appDescriptor } ?: return null to null
                val pool = DexPool(origDex.opcodes)
                for (cls in origDex.classes) {
                    pool.internClass(if (cls.type == appDescriptor) newClass else cls)
                }
                pool.writeTo(FileDataStore(mergedDexFile))
                return dexName to mergedDexFile
            } finally {
                smaliFile.delete()
                patchDexFile.delete()
            }
        }
        return null to null
    }

    private fun injectCallIntoApplicationSmali(smali: String): String? {
        if (smali.contains("Lcom/shadiao/pms/PmsHook;->hook")) return smali
        val lines = smali.lines().toMutableList()

        // Prefer injecting into attachBaseContext(Landroid/content/Context;)V
        val attachIdx = lines.indexOfFirst {
            val t = it.trim()
            t.startsWith(".method ") && t.contains(" attachBaseContext(Landroid/content/Context;)V")
        }
        if (attachIdx >= 0) {
            for (i in attachIdx + 1 until lines.size) {
                val t = lines[i].trim()
                if (t == ".end method") break
                if (t.startsWith("invoke-super ") && t.contains("attachBaseContext(Landroid/content/Context;)V")) {
                    lines.add(i + 1, "    invoke-static {p1}, Lcom/shadiao/pms/PmsHook;->hook(Landroid/content/Context;)V")
                    return lines.joinToString("\n")
                }
            }
        }

        // Fallback: inject into onCreate()V
        val onCreateIdx = lines.indexOfFirst {
            val t = it.trim()
            t.startsWith(".method ") && t.contains(" onCreate()V")
        }
        if (onCreateIdx >= 0) {
            for (i in onCreateIdx + 1 until lines.size) {
                val t = lines[i].trim()
                if (t == ".end method") break
                if (t.startsWith("invoke-super ") && t.contains("onCreate()V")) {
                    lines.add(i + 1, "    invoke-static {p0}, Lcom/shadiao/pms/PmsHook;->hook(Landroid/content/Context;)V")
                    return lines.joinToString("\n")
                }
            }
        }

        // Otherwise append attachBaseContext override
        lines.add("")
        lines.add(".method protected attachBaseContext(Landroid/content/Context;)V")
        lines.add("    .locals 0")
        lines.add("    invoke-super {p0, p1}, Landroid/app/Application;->attachBaseContext(Landroid/content/Context;)V")
        lines.add("    invoke-static {p1}, Lcom/shadiao/pms/PmsHook;->hook(Landroid/content/Context;)V")
        lines.add("    return-void")
        lines.add(".end method")
        return lines.joinToString("\n")
    }

    private fun extractOriginalCertificateBytes(apkFile: File): ByteArray? {
        runCatching {
            val result = ApkVerifier.Builder(apkFile).build().verify()
            val cert = result.v3SchemeSigners.firstOrNull()?.certificate
                ?: result.v2SchemeSigners.firstOrNull()?.certificate
                ?: result.v1SchemeSigners.firstOrNull()?.certificate
            if (cert != null) return cert.encoded
        }
        // Fallback: read raw X.509 certificate from META-INF/*.RSA|DSA|EC if verification failed
        runCatching {
            ZipFile(apkFile).use { zip ->
                val entry = zip.entries().asSequence().firstOrNull { e ->
                    !e.isDirectory && e.name.startsWith("META-INF/", true) &&
                        (e.name.endsWith(".RSA", true) || e.name.endsWith(".DSA", true) || e.name.endsWith(".EC", true))
                } ?: return@runCatching
                val cf = CertificateFactory.getInstance("X.509")
                zip.getInputStream(entry).use { input ->
                    val certs = cf.generateCertificates(input)
                    val first = certs.firstOrNull() as? X509Certificate
                    if (first != null) return first.encoded
                }
            }
        }
        return null
    }

    private fun buildPmsHookSmali(certBase64: String): String {
        val escaped = certBase64.replace("\\", "\\\\").replace("\"", "\\\"")
        return """
            .class public Lcom/shadiao/pms/PmsHook;
            .super Ljava/lang/Object;
            .implements Ljava/lang/reflect/InvocationHandler;

            .field private final mBase:Ljava/lang/Object;
            .field private final mPkgName:Ljava/lang/String;
            .field private final mCertB64:Ljava/lang/String;

            .method private constructor <init>(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V
                .locals 0
                invoke-direct {p0}, Ljava/lang/Object;-><init>()V
                iput-object p1, p0, Lcom/shadiao/pms/PmsHook;->mBase:Ljava/lang/Object;
                iput-object p2, p0, Lcom/shadiao/pms/PmsHook;->mPkgName:Ljava/lang/String;
                iput-object p3, p0, Lcom/shadiao/pms/PmsHook;->mCertB64:Ljava/lang/String;
                return-void
            .end method

            .method public static hook(Landroid/content/Context;)V
                .locals 8
                :try_start
                if-nez p0, :cond_ok
                return-void
                :cond_ok
                invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
                move-result-object v0
                const-string v1, "android.app.ActivityThread"
                invoke-static {v1}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;
                move-result-object v1
                const-string v2, "currentActivityThread"
                const/4 v3, 0x0
                new-array v4, v3, [Ljava/lang/Class;
                invoke-virtual {v1, v2, v4}, Ljava/lang/Class;->getDeclaredMethod(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;
                move-result-object v2
                const/4 v4, 0x1
                invoke-virtual {v2, v4}, Ljava/lang/reflect/Method;->setAccessible(Z)V
                const/4 v5, 0x0
                new-array v6, v3, [Ljava/lang/Object;
                invoke-virtual {v2, v5, v6}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v2

                const-string v5, "sPackageManager"
                invoke-virtual {v1, v5}, Ljava/lang/Class;->getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;
                move-result-object v5
                invoke-virtual {v5, v4}, Ljava/lang/reflect/Field;->setAccessible(Z)V
                invoke-virtual {v5, v2}, Ljava/lang/reflect/Field;->get(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v6
                if-nez v6, :cond_has_pm
                return-void
                :cond_has_pm

                const-string v1, "android.content.pm.IPackageManager"
                invoke-static {v1}, Ljava/lang/Class;->forName(Ljava/lang/String;)Ljava/lang/Class;
                move-result-object v1
                invoke-virtual {v1}, Ljava/lang/Class;->getClassLoader()Ljava/lang/ClassLoader;
                move-result-object v7
                new-array v4, v4, [Ljava/lang/Class;
                aput-object v1, v4, v3

                new-instance v3, Lcom/shadiao/pms/PmsHook;
                const-string v1, "$escaped"
                invoke-direct {v3, v6, v0, v1}, Lcom/shadiao/pms/PmsHook;-><init>(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V
                invoke-static {v7, v4, v3}, Ljava/lang/reflect/Proxy;->newProxyInstance(Ljava/lang/ClassLoader;[Ljava/lang/Class;Ljava/lang/reflect/InvocationHandler;)Ljava/lang/Object;
                move-result-object v0
                invoke-virtual {v5, v2, v0}, Ljava/lang/reflect/Field;->set(Ljava/lang/Object;Ljava/lang/Object;)V

                invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
                move-result-object v1
                invoke-virtual {v1}, Ljava/lang/Object;->getClass()Ljava/lang/Class;
                move-result-object v2
                const-string v3, "mPM"
                invoke-virtual {v2, v3}, Ljava/lang/Class;->getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;
                move-result-object v2
                const/4 v3, 0x1
                invoke-virtual {v2, v3}, Ljava/lang/reflect/Field;->setAccessible(Z)V
                invoke-virtual {v2, v1, v0}, Ljava/lang/reflect/Field;->set(Ljava/lang/Object;Ljava/lang/Object;)V
                :try_end
                .catch Ljava/lang/Throwable; {:try_start .. :try_end} :catch_all
                :catch_all
                return-void
            .end method

            .method public invoke(Ljava/lang/Object;Ljava/lang/reflect/Method;[Ljava/lang/Object;)Ljava/lang/Object;
                .locals 5
                iget-object v0, p0, Lcom/shadiao/pms/PmsHook;->mBase:Ljava/lang/Object;
                invoke-virtual {p2, v0, p3}, Ljava/lang/reflect/Method;->invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                :try_start
                if-eqz v0, :cond_ret
                invoke-virtual {p2}, Ljava/lang/reflect/Method;->getName()Ljava/lang/String;
                move-result-object v1
                const-string v2, "getPackageInfo"
                invoke-virtual {v1, v2}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z
                move-result v1
                if-eqz v1, :cond_ret
                if-eqz p3, :cond_ret
                array-length v1, p3
                if-lez v1, :cond_ret
                const/4 v1, 0x0
                aget-object v2, p3, v1
                iget-object v3, p0, Lcom/shadiao/pms/PmsHook;->mPkgName:Ljava/lang/String;
                invoke-virtual {v3, v2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
                move-result v2
                if-eqz v2, :cond_ret
                instance-of v2, v0, Landroid/content/pm/PackageInfo;
                if-eqz v2, :cond_ret
                move-object v2, v0
                check-cast v2, Landroid/content/pm/PackageInfo;
                iget-object v3, p0, Lcom/shadiao/pms/PmsHook;->mCertB64:Ljava/lang/String;
                invoke-static {v3, v1}, Landroid/util/Base64;->decode(Ljava/lang/String;I)[B
                move-result-object v1
                new-instance v3, Landroid/content/pm/Signature;
                invoke-direct {v3, v1}, Landroid/content/pm/Signature;-><init>([B)V
                const/4 v1, 0x1
                new-array v1, v1, [Landroid/content/pm/Signature;
                const/4 v4, 0x0
                aput-object v3, v1, v4
                iput-object v1, v2, Landroid/content/pm/PackageInfo;->signatures:[Landroid/content/pm/Signature;
                :try_end
                .catch Ljava/lang/Throwable; {:try_start .. :try_end} :catch_all
                :catch_all
                :cond_ret
                return-object v0
            .end method
        """.trimIndent()
    }

    private fun buildKilledCheckClasses(
        baseDex: com.android.tools.smali.dexlib2.iface.DexFile,
        workDir: File
    ): Pair<Map<String, com.android.tools.smali.dexlib2.iface.ClassDef>, Int> {
        val result = linkedMapOf<String, com.android.tools.smali.dexlib2.iface.ClassDef>()
        var totalPatched = 0
        for (cls in baseDex.classes) {
            if (result.size >= 20) break
            val targetMethods = cls.methods.filter { m ->
                m.implementation != null && isSignatureCheckMethod(cls.type, m.name, m.returnType)
            }
            if (targetMethods.isEmpty()) continue
            val sw = StringWriter()
            val writer = BaksmaliWriter(sw)
            ClassDefinition(BaksmaliOptions(), cls).writeTo(writer)
            writer.flush()
            val updatedSmali = patchBooleanMethodsToTrue(
                sw.toString(),
                targetMethods.map { it.name to it.returnType }.toSet()
            )
            val tmpSmali = File(workDir, "kill_${result.size}.smali")
            val tmpDex = File(workDir, "kill_${result.size}.dex")
            try {
                tmpSmali.writeText(updatedSmali, Charsets.UTF_8)
                val opts = SmaliOptions().apply {
                    apiLevel = baseDex.opcodes.api
                    outputDexFile = tmpDex.absolutePath
                }
                if (Smali.assemble(opts, tmpSmali.absolutePath) && tmpDex.exists()) {
                    val patchedDex = DexFileFactory.loadDexFile(tmpDex, baseDex.opcodes)
                    val patchedCls = patchedDex.classes.firstOrNull { it.type == cls.type }
                    if (patchedCls != null) {
                        result[cls.type] = patchedCls
                        totalPatched += targetMethods.size
                    }
                }
            } catch (_: Exception) {
            } finally {
                tmpSmali.delete()
                tmpDex.delete()
            }
        }
        return result to totalPatched
    }

    companion object {
        fun isSignatureCheckMethod(
            classDescriptor: String,
            methodName: String,
            returnType: String
        ): Boolean {
            if (returnType != "Z") return false
            val skipPrefixes = listOf(
                "Landroid/", "Landroidx/", "Lkotlin/", "Ljava/", "Ljavax/", "Lcom/google/", "Lcom/shadiao/"
            )
            if (skipPrefixes.any { classDescriptor.startsWith(it) }) return false
            val lower = methodName.lowercase()
            val patterns = listOf(
                "checksignature", "verifysignature", "issignaturevalid", "validsignature",
                "checksign", "verifysign", "isvalidsign", "verifyapk"
            )
            return patterns.any { lower.contains(it) }
        }

        fun patchBooleanMethodsToTrue(smali: String, methodNameAndRet: Set<Pair<String, String>>): String {
            val lines = smali.lines()
            val out = mutableListOf<String>()
            var skippingBody = false
            for (line in lines) {
                val trimmed = line.trim()
                if (!skippingBody) {
                    if (trimmed.startsWith(".method ")) {
                        val matched = methodNameAndRet.any { (name, ret) ->
                            trimmed.contains(" $name(") && trimmed.endsWith(")$ret")
                        }
                        if (matched) {
                            out.add(line)
                            out.add("    .locals 1")
                            out.add("    const/4 v0, 0x1")
                            out.add("    return v0")
                            skippingBody = true
                            continue
                        }
                    }
                    out.add(line)
                } else if (trimmed == ".end method") {
                    out.add(line)
                    skippingBody = false
                }
            }
            return out.joinToString("\n")
        }

        private val PMS_HOOK_APP_SMALI = """
            .class public Lcom/shadiao/pms/PmsHookApp;
            .super Landroid/app/Application;

            .method public constructor <init>()V
                .locals 0
                invoke-direct {p0}, Landroid/app/Application;-><init>()V
                return-void
            .end method

            .method protected attachBaseContext(Landroid/content/Context;)V
                .locals 0
                invoke-super {p0, p1}, Landroid/app/Application;->attachBaseContext(Landroid/content/Context;)V
                invoke-static {p1}, Lcom/shadiao/pms/PmsHook;->hook(Landroid/content/Context;)V
                return-void
            .end method
        """.trimIndent()
    }
}
