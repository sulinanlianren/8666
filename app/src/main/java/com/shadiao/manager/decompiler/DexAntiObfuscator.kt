package com.shadiao.manager.decompiler

import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.FieldReferenceRewriter
import com.android.tools.smali.dexlib2.rewriter.MethodReferenceRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import com.android.tools.smali.dexlib2.rewriter.TypeRewriter
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x
import java.io.File

/**
 * DEX 混淆对抗引擎：识别单字母、Oo0/Il1 视觉混淆、非 ASCII 乱码类名/方法名/字段名，
 * 批量重命名为可读符号（DeobfC0001 / deobfM0001 / deobfF0001），输出 mapping 对照表与重编 DEX。
 */
class DexAntiObfuscator(private val decompiler: DecompilerEngine = DecompilerEngine()) {

    data class DeobfResult(
        val patchedDexFiles: Map<String, File>,
        val renamedClasses: Int,
        val renamedMethods: Int,
        val renamedFields: Int,
        val mappingFile: File?
    )

    private val protectedPrefixes = listOf(
        "Landroid/", "Landroidx/", "Ljava/", "Ljavax/", "Lkotlin/", "Lkotlinx/",
        "Ldalvik/", "Lcom/google/", "Lorg/apache/", "Lorg/json/", "Lorg/xml/", "Lorg/w3c/"
    )

    private val componentSuperclasses = setOf(
        "Landroid/app/Application;",
        "Landroid/app/Activity;",
        "Landroidx/appcompat/app/AppCompatActivity;",
        "Landroidx/fragment/app/FragmentActivity;",
        "Landroid/app/Service;",
        "Landroid/content/BroadcastReceiver;",
        "Landroid/content/ContentProvider;"
    )

    private fun isObfuscatedName(name: String): Boolean {
        if (name.isBlank() || name == "<init>" || name == "<clinit>") return false
        if (name.any { it.code > 127 }) return true
        val core = name.substringAfterLast('$')
        if (core.isEmpty()) return false
        if (core.length <= 2) return true
        // 视觉混淆字符集：仅由 O/o/0 或 I/l/1 组成且长度 >= 3
        if (core.all { it in "Oo0" } || core.all { it in "Il1" }) return true
        return false
    }

    private fun isProtectedDescriptor(desc: String): Boolean {
        return protectedPrefixes.any { desc.startsWith(it) }
    }

    fun deobfuscate(
        apkFile: File,
        workDir: File,
        restoreMode: Boolean,
        mappingOutFile: File?,
        onProgress: ((done: Int, total: Int, currentName: String) -> Unit)? = null
    ): DeobfResult {
        workDir.mkdirs()
        val dexNames = decompiler.listDexFiles(apkFile)
        // 仅记录 DEX 名称，第二阶段逐个流式加载重写，避免多 DEX 同时驻留内存

        val classRenameMap = HashMap<String, String>()
        val methodRenameMap = HashMap<String, String>() // "definingType->name" -> newName
        val fieldRenameMap = HashMap<String, String>()  // "definingType->name" -> newName

        var classSeq = 1
        var methodSeq = 1
        var fieldSeq = 1

        val totalSteps = (dexNames.size * 2).coerceAtLeast(1)
        var step = 0

        for (dexName in dexNames) {
            step++
            onProgress?.invoke(step, totalSteps, "扫描 $dexName...")
            val dex = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile

            for (cls in dex.classes) {
                val desc = cls.type
                if (isProtectedDescriptor(desc)) continue
                if (cls.superclass in componentSuperclasses) continue

                val pkgPart = desc.substringBeforeLast('/', "")
                val rawSimple = desc.substringAfterLast('/').removeSuffix(";")
                if (restoreMode && isObfuscatedName(rawSimple)) {
                    val newSimple = "DeobfC%04d".format(classSeq++)
                    val newDesc = if (pkgPart.isEmpty()) "L$newSimple;" else "$pkgPart/$newSimple;"
                    classRenameMap.putIfAbsent(desc, newDesc)
                }

                for (m in cls.methods) {
                    if (restoreMode && isObfuscatedName(m.name)) {
                        val key = "$desc->${m.name}"
                        if (!methodRenameMap.containsKey(key)) {
                            methodRenameMap[key] = "deobfM%04d".format(methodSeq++)
                        }
                    }
                }
                for (f in cls.fields) {
                    if (restoreMode && isObfuscatedName(f.name)) {
                        val key = "$desc->${f.name}"
                        if (!fieldRenameMap.containsKey(key)) {
                            fieldRenameMap[key] = "deobfF%04d".format(fieldSeq++)
                        }
                    }
                }
            }
        }

        if (classRenameMap.isEmpty() && methodRenameMap.isEmpty() && fieldRenameMap.isEmpty()) {
            return DeobfResult(emptyMap(), 0, 0, 0, null)
        }

        fun mapTypeDescriptor(type: String): String {
            if (type.startsWith("[")) {
                val arrPrefix = type.takeWhile { it == '[' }
                val base = type.substring(arrPrefix.length)
                return arrPrefix + (classRenameMap[base] ?: base)
            }
            return classRenameMap[type] ?: type
        }

        val module = object : RewriterModule() {
            override fun getTypeRewriter(rewriters: Rewriters): Rewriter<String> {
                val base = super.getTypeRewriter(rewriters)
                return object : TypeRewriter() {
                    override fun rewrite(value: String): String {
                        val mapped = mapTypeDescriptor(value)
                        return base.rewrite(mapped)
                    }
                }
            }

            override fun getMethodReferenceRewriter(rewriters: Rewriters): Rewriter<MethodReference> {
                val base = super.getMethodReferenceRewriter(rewriters)
                return object : MethodReferenceRewriter(rewriters) {
                    override fun rewrite(value: MethodReference): MethodReference {
                        val key = "${value.definingClass}->${value.name}"
                        val newName = methodRenameMap[key]
                        val rewritten = base.rewrite(value)
                        if (newName == null) return rewritten
                        return ImmutableMethodReference(
                            rewritten.definingClass,
                            newName,
                            rewritten.parameterTypes,
                            rewritten.returnType
                        )
                    }
                }
            }

            override fun getFieldReferenceRewriter(rewriters: Rewriters): Rewriter<FieldReference> {
                val base = super.getFieldReferenceRewriter(rewriters)
                return object : FieldReferenceRewriter(rewriters) {
                    override fun rewrite(value: FieldReference): FieldReference {
                        val key = "${value.definingClass}->${value.name}"
                        val newName = fieldRenameMap[key]
                        val rewritten = base.rewrite(value)
                        if (newName == null) return rewritten
                        return ImmutableFieldReference(
                            rewritten.definingClass,
                            newName,
                            rewritten.type
                        )
                    }
                }
            }
        }

        val dexRewriter = DexRewriter(module)
        val patchedMap = linkedMapOf<String, File>()

        for (dexName in dexNames) {
            step++
            onProgress?.invoke(step, totalSteps, "重写 $dexName...")
            val dex = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile
            val rewrittenDex = dexRewriter.dexFileRewriter.rewrite(dex)
            workDir.mkdirs()
            val outDex = File(workDir, dexName.replace("/", "_"))
            outDex.parentFile?.mkdirs()
            DexPool.writeTo(FileDataStore(outDex), rewrittenDex)
            patchedMap[dexName] = outDex
        }

        var writtenMapping: File? = null
        if (mappingOutFile != null) {
            mappingOutFile.parentFile?.mkdirs()
            mappingOutFile.bufferedWriter(Charsets.UTF_8).use { w ->
                w.appendLine("# SD管理器 DEX 混淆对抗重命名对照表")
                w.appendLine("# 类重命名: ${classRenameMap.size} | 方法重命名: ${methodRenameMap.size} | 字段重命名: ${fieldRenameMap.size}")
                w.appendLine()
                classRenameMap.forEach { (oldD, newD) -> w.appendLine("CLASS $oldD -> $newD") }
                methodRenameMap.forEach { (k, newM) -> w.appendLine("METHOD $k -> $newM") }
                fieldRenameMap.forEach { (k, newF) -> w.appendLine("FIELD $k -> $newF") }
            }
            writtenMapping = mappingOutFile
        }

        return DeobfResult(
            patchedDexFiles = patchedMap,
            renamedClasses = classRenameMap.size,
            renamedMethods = methodRenameMap.size,
            renamedFields = fieldRenameMap.size,
            mappingFile = writtenMapping
        )
    }

    data class DeadCodeNopResult(
        val outDexFile: File,
        val nopReplacedCount: Int,
        val touchedMethods: Int
    )

    fun replaceDeadCodeWithNop(dexFile: File, outFile: File): DeadCodeNopResult {
        val dex = DexFileFactory.loadDexFile(dexFile, Opcodes.getDefault())
        var replacedTotal = 0
        var touchedMethods = 0
        val terminalOps = setOf(
            Opcode.RETURN_VOID, Opcode.RETURN, Opcode.RETURN_WIDE, Opcode.RETURN_OBJECT,
            Opcode.THROW, Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32
        )

        val newClasses = dex.classes.map { cls ->
            val newMethods = cls.methods.map { method ->
                val impl = method.implementation ?: return@map method
                val insns = impl.instructions.toList()
                if (insns.size < 2) return@map method
                var afterTerminal = false
                var methodChanged = false
                val updatedInsns = mutableListOf<Instruction>()
                for (insn in insns) {
                    if (afterTerminal && insn.opcode != Opcode.NOP && insn.codeUnits == 1) {
                        updatedInsns.add(ImmutableInstruction10x(Opcode.NOP))
                        replacedTotal++
                        methodChanged = true
                    } else {
                        updatedInsns.add(insn)
                        afterTerminal = insn.opcode in terminalOps
                    }
                }
                if (!methodChanged) {
                    method
                } else {
                    touchedMethods++
                    val newImpl = ImmutableMethodImplementation(
                        impl.registerCount, updatedInsns, impl.tryBlocks, impl.debugItems
                    )
                    ImmutableMethod(
                        method.definingClass, method.name, method.parameters,
                        method.returnType, method.accessFlags, method.annotations,
                        method.hiddenApiRestrictions, newImpl
                    )
                }
            }
            ImmutableClassDef(
                cls.type, cls.accessFlags, cls.superclass, cls.interfaces,
                cls.sourceFile, cls.annotations, cls.fields, newMethods
            )
        }
        val outDex = ImmutableDexFile(dex.opcodes, newClasses)
        outFile.parentFile?.mkdirs()
        DexPool.writeTo(FileDataStore(outFile), outDex)
        return DeadCodeNopResult(outFile, replacedTotal, touchedMethods)
    }
}
