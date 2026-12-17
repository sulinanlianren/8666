package com.shadiao.manager.decompiler

import com.android.tools.smali.baksmali.Baksmali
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.DexFile
import com.android.tools.smali.dexlib2.iface.Field
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.value.BooleanEncodedValue
import com.android.tools.smali.dexlib2.iface.value.ByteEncodedValue
import com.android.tools.smali.dexlib2.iface.value.CharEncodedValue
import com.android.tools.smali.dexlib2.iface.value.DoubleEncodedValue
import com.android.tools.smali.dexlib2.iface.value.EncodedValue
import com.android.tools.smali.dexlib2.iface.value.FloatEncodedValue
import com.android.tools.smali.dexlib2.iface.value.IntEncodedValue
import com.android.tools.smali.dexlib2.iface.value.LongEncodedValue
import com.android.tools.smali.dexlib2.iface.value.ShortEncodedValue
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableField
import com.android.tools.smali.dexlib2.immutable.value.ImmutableBooleanEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableByteEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableCharEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableDoubleEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableFloatEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableIntEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableLongEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableShortEncodedValue
import com.android.tools.smali.dexlib2.immutable.value.ImmutableStringEncodedValue
import com.android.tools.smali.dexlib2.rewriter.DexRewriter
import com.android.tools.smali.dexlib2.rewriter.Rewriter
import com.android.tools.smali.dexlib2.rewriter.RewriterModule
import com.android.tools.smali.dexlib2.rewriter.Rewriters
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.shadiao.manager.tools.SdNativeEngine
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * 增强 DEX 引擎：
 * - DEX 属性统计（版本、大小、字符串数、类数、类型数、字段数、原型数、方法数）
 * - DEX 转 Smali（真实 Baksmali 输出到目录）
 * - 字符常量池读取与写回
 * - 类信息 / 字段列表编辑与写回
 */
object DexAdvancedEngine {

    data class DexStats(
        val dexName: String,
        val version: String,
        val fileSizeBytes: Long,
        val classDefCount: Int,
        val stringCount: Int,
        val typeCount: Int,
        val fieldCount: Int,
        val protoCount: Int,
        val methodCount: Int
    ) {
        fun formatReport(): String {
            val sizeMb = String.format("%.2f MB", fileSizeBytes / (1024.0 * 1024.0))
            return buildString {
                appendLine("$version · $sizeMb ($fileSizeBytes B)")
                appendLine("$classDefCount 个类定义")
                appendLine("字符串数：$stringCount")
                appendLine("类数：$classDefCount")
                appendLine("类型数：$typeCount")
                appendLine("字段数：$fieldCount")
                appendLine("原型数：$protoCount")
                append("方法数：$methodCount")
            }
        }
    }

    data class SmaliExportResult(
        val outputDir: File,
        val classCount: Int,
        val fileCount: Int
    )

    data class ClassInfoModel(
        val descriptor: String,
        val accessFlags: Int,
        val accessText: String,
        val superclass: String,
        val interfaces: List<String>,
        val sourceFile: String
    )

    data class FieldModel(
        val name: String,
        val type: String,
        val accessFlags: Int,
        val accessText: String,
        val initialValueText: String
    )

    data class MethodModel(
        val name: String,
        val signature: String,
        val accessFlags: Int,
        val accessText: String
    )

    fun copyDexToFile(sourceFile: File, dexEntryName: String?, outFile: File) {
        outFile.parentFile?.mkdirs()
        if (dexEntryName.isNullOrBlank()) {
            sourceFile.inputStream().buffered(64 * 1024).use { inp ->
                outFile.outputStream().buffered(64 * 1024).use { out -> inp.copyTo(out) }
            }
        } else {
            ZipFile(sourceFile).use { zf ->
                val e = zf.getEntry(dexEntryName)
                    ?: throw IllegalArgumentException("找不到 DEX 条目：$dexEntryName")
                zf.getInputStream(e).buffered(64 * 1024).use { inp ->
                    outFile.outputStream().buffered(64 * 1024).use { out -> inp.copyTo(out) }
                }
            }
        }
    }

    fun loadDexBytes(sourceFile: File, dexEntryName: String?): ByteArray {
        return if (dexEntryName.isNullOrBlank()) {
            sourceFile.readBytes()
        } else {
            ZipFile(sourceFile).use { zf ->
                val e = zf.getEntry(dexEntryName)
                    ?: throw IllegalArgumentException("找不到 DEX 条目：$dexEntryName")
                zf.getInputStream(e).use { it.readBytes() }
            }
        }
    }

    fun loadDexFile(sourceFile: File, dexEntryName: String?): DexBackedDexFile {
        return if (dexEntryName.isNullOrBlank()) {
            DexFileFactory.loadDexFile(sourceFile, Opcodes.getDefault())
        } else {
            DexFileFactory.loadDexEntry(sourceFile, dexEntryName, true, Opcodes.getDefault()).dexFile
        }
    }

    fun readDexStats(sourceFile: File, dexEntryName: String? = null): DexStats {
        val bytes = loadDexBytes(sourceFile, dexEntryName)
        require(bytes.size >= 112) { "无效的 DEX 文件（长度不足 112 字节）" }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magicVer = String(bytes, 4, 3, Charsets.US_ASCII)
        val stringIdsSize = bb.getInt(56)
        val typeIdsSize = bb.getInt(64)
        val protoIdsSize = bb.getInt(72)
        val fieldIdsSize = bb.getInt(80)
        val methodIdsSize = bb.getInt(88)
        val classDefsSize = bb.getInt(96)
        return DexStats(
            dexName = dexEntryName ?: sourceFile.name,
            version = "DEX $magicVer",
            fileSizeBytes = bytes.size.toLong(),
            classDefCount = classDefsSize,
            stringCount = stringIdsSize,
            typeCount = typeIdsSize,
            fieldCount = fieldIdsSize,
            protoCount = protoIdsSize,
            methodCount = methodIdsSize
        )
    }

    fun dexToSmali(
        sourceFile: File,
        dexEntryName: String?,
        outDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: ((done: Int, total: Int, currentClass: String) -> Unit)? = null
    ): SmaliExportResult {
        val dexFile = loadDexFile(sourceFile, dexEntryName)
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()

        val options = BaksmaliOptions().apply {
            apiLevel = dexFile.opcodes.api
            parameterRegisters = true
            localsDirective = true
            sequentialLabels = true
        }

        val classes = dexFile.classes.toList()
        val total = classes.size.coerceAtLeast(1)
        var smaliCount = 0
        for ((idx, cls) in classes.withIndex()) {
            if (isCancelled()) {
                throw java.util.concurrent.CancellationException("用户已取消 Dex 转 Smali")
            }
            val rel = cls.type.removePrefix("L").removeSuffix(";").ifBlank { "Class_$idx" } + ".smali"
            val target = File(outDir, rel)
            target.parentFile?.mkdirs()
            java.io.BufferedWriter(java.io.OutputStreamWriter(target.outputStream(), Charsets.UTF_8)).use { bw ->
                val writer = BaksmaliWriter(bw)
                ClassDefinition(options, cls).writeTo(writer)
                writer.flush()
            }
            smaliCount++
            if (idx == 0 || (idx + 1) % 15 == 0 || idx + 1 == classes.size) {
                onProgress?.invoke(idx + 1, total, cls.type)
            }
        }
        require(smaliCount > 0) { "Baksmali 反编译未生成 .smali 文件" }
        return SmaliExportResult(
            outputDir = outDir,
            classCount = classes.size,
            fileCount = smaliCount
        )
    }

    fun readStringPool(sourceFile: File, dexEntryName: String? = null): List<String> {
        if (dexEntryName.isNullOrBlank() && sourceFile.extension.equals("dex", ignoreCase = true)) {
            SdNativeEngine.readDexStrings(sourceFile.absolutePath)?.let { return it }
        }
        val dex = loadDexFile(sourceFile, dexEntryName)
        val count = dex.stringSection.size
        val list = ArrayList<String>(count)
        for (i in 0 until count) {
            list.add(dex.stringSection[i])
        }
        return list
    }

    fun rewriteDexStrings(
        sourceFile: File,
        dexEntryName: String?,
        replacements: Map<String, String>,
        outDex: File
    ): Int {
        if (replacements.isEmpty()) {
            outDex.parentFile?.mkdirs()
            outDex.writeBytes(loadDexBytes(sourceFile, dexEntryName))
            return 0
        }
        val dex = loadDexFile(sourceFile, dexEntryName)
        var changedCount = 0
        val rewriter = DexRewriter(object : RewriterModule() {
            override fun getEncodedValueRewriter(rewriters: Rewriters): Rewriter<EncodedValue> {
                val base = super.getEncodedValueRewriter(rewriters)
                return Rewriter { v ->
                    if (v is StringEncodedValue) {
                        val next = replacements[v.value]
                        if (next != null && next != v.value) {
                            changedCount++
                            return@Rewriter ImmutableStringEncodedValue(next)
                        }
                    }
                    base.rewrite(v)
                }
            }

            override fun getInstructionRewriter(rewriters: Rewriters): Rewriter<com.android.tools.smali.dexlib2.iface.instruction.Instruction> {
                val base = super.getInstructionRewriter(rewriters)
                return Rewriter { ins ->
                    if (ins is com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction21c) {
                        val ref = ins.reference
                        if (ref is StringReference) {
                            val next = replacements[ref.string]
                            if (next != null && next != ref.string) {
                                changedCount++
                                return@Rewriter com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c(
                                    ins.opcode, ins.registerA,
                                    com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference(next)
                                )
                            }
                        }
                    } else if (ins is com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction31c) {
                        val ref = ins.reference
                        if (ref is StringReference) {
                            val next = replacements[ref.string]
                            if (next != null && next != ref.string) {
                                changedCount++
                                return@Rewriter com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction31c(
                                    ins.opcode, ins.registerA,
                                    com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference(next)
                                )
                            }
                        }
                    }
                    base.rewrite(ins)
                }
            }
        })
        val rewritten: DexFile = rewriter.dexFileRewriter.rewrite(dex)
        outDex.parentFile?.mkdirs()
        DexPool.writeTo(FileDataStore(outDex), rewritten)
        return changedCount
    }

    fun readClassDetail(
        sourceFile: File,
        dexEntryName: String?,
        classDescriptor: String
    ): Triple<ClassInfoModel, List<FieldModel>, List<MethodModel>>? {
        val dex = loadDexFile(sourceFile, dexEntryName)
        val cls = dex.classes.firstOrNull { it.type == classDescriptor } ?: return null
        val info = ClassInfoModel(
            descriptor = cls.type,
            accessFlags = cls.accessFlags,
            accessText = formatClassAccessFlags(cls.accessFlags),
            superclass = cls.superclass ?: "Ljava/lang/Object;",
            interfaces = cls.interfaces.toList(),
            sourceFile = cls.sourceFile.orEmpty()
        )
        val fields = cls.fields.map { f ->
            FieldModel(
                name = f.name,
                type = f.type,
                accessFlags = f.accessFlags,
                accessText = formatFieldAccessFlags(f.accessFlags),
                initialValueText = formatEncodedValue(f.initialValue)
            )
        }
        val methods = cls.methods.map { m ->
            val params = m.parameterTypes.joinToString("")
            MethodModel(
                name = m.name,
                signature = "($params)${m.returnType}",
                accessFlags = m.accessFlags,
                accessText = formatMethodAccessFlags(m.accessFlags)
            )
        }
        return Triple(info, fields, methods)
    }

    fun rewriteClassInfo(
        sourceFile: File,
        dexEntryName: String?,
        classDescriptor: String,
        newAccessText: String,
        newSuperclass: String,
        newInterfaces: List<String>,
        newSourceFile: String,
        outDex: File
    ) {
        val dex = loadDexFile(sourceFile, dexEntryName)
        val targetFlags = parseAccessFlags(newAccessText, isClass = true)
        val rewriter = DexRewriter(object : RewriterModule() {
            override fun getClassDefRewriter(rewriters: Rewriters): Rewriter<ClassDef> {
                val base = super.getClassDefRewriter(rewriters)
                return Rewriter { cls ->
                    if (cls.type == classDescriptor) {
                        ImmutableClassDef(
                            cls.type,
                            targetFlags,
                            newSuperclass.trim().ifEmpty { null },
                            newInterfaces.filter { it.isNotBlank() },
                            newSourceFile.trim().ifEmpty { null },
                            cls.annotations,
                            cls.staticFields,
                            cls.instanceFields,
                            cls.directMethods,
                            cls.virtualMethods
                        )
                    } else {
                        base.rewrite(cls)
                    }
                }
            }
        })
        outDex.parentFile?.mkdirs()
        DexPool.writeTo(FileDataStore(outDex), rewriter.dexFileRewriter.rewrite(dex))
    }

    fun upsertClassField(
        sourceFile: File,
        dexEntryName: String?,
        classDescriptor: String,
        oldFieldName: String?,
        oldFieldType: String?,
        newAccessText: String,
        newName: String,
        newType: String,
        newConstValue: String,
        outDex: File
    ) {
        val dex = loadDexFile(sourceFile, dexEntryName)
        val newFlags = parseAccessFlags(newAccessText, isClass = false)
        val encodedVal = parseEncodedValue(newType.trim(), newConstValue)
        val isStatic = (newFlags and AccessFlags.STATIC.value) != 0

        val rewriter = DexRewriter(object : RewriterModule() {
            override fun getClassDefRewriter(rewriters: Rewriters): Rewriter<ClassDef> {
                val base = super.getClassDefRewriter(rewriters)
                return Rewriter { cls ->
                    if (cls.type != classDescriptor) return@Rewriter base.rewrite(cls)
                    val staticList = cls.staticFields.toMutableList()
                    val instanceList = cls.instanceFields.toMutableList()
                    if (!oldFieldName.isNullOrEmpty() && !oldFieldType.isNullOrEmpty()) {
                        staticList.removeAll { it.name == oldFieldName && it.type == oldFieldType }
                        instanceList.removeAll { it.name == oldFieldName && it.type == oldFieldType }
                    }
                    val newField: Field = ImmutableField(
                        classDescriptor,
                        newName.trim(),
                        newType.trim(),
                        newFlags,
                        if (isStatic) encodedVal else null,
                        emptySet(),
                        emptySet()
                    )
                    if (isStatic) staticList.add(newField) else instanceList.add(newField)
                    ImmutableClassDef(
                        cls.type,
                        cls.accessFlags,
                        cls.superclass,
                        cls.interfaces,
                        cls.sourceFile,
                        cls.annotations,
                        staticList,
                        instanceList,
                        cls.directMethods,
                        cls.virtualMethods
                    )
                }
            }
        })
        outDex.parentFile?.mkdirs()
        DexPool.writeTo(FileDataStore(outDex), rewriter.dexFileRewriter.rewrite(dex))
    }

    fun formatClassAccessFlags(flags: Int): String =
        AccessFlags.getAccessFlagsForClass(flags).joinToString(" ") { it.toString() }.ifBlank { "default" }

    fun formatFieldAccessFlags(flags: Int): String =
        AccessFlags.getAccessFlagsForField(flags).joinToString(" ") { it.toString() }.ifBlank { "default" }

    fun formatMethodAccessFlags(flags: Int): String =
        AccessFlags.getAccessFlagsForMethod(flags).joinToString(" ") { it.toString() }.ifBlank { "default" }

    fun parseAccessFlags(text: String, isClass: Boolean): Int {
        var acc = 0
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        for (t in tokens) {
            val flag = AccessFlags.getAccessFlag(t) ?: AccessFlags.values().firstOrNull { it.name.equals(t, true) }
            if (flag != null) acc = acc or flag.value
        }
        return acc
    }

    fun formatEncodedValue(v: EncodedValue?): String {
        return when (v) {
            null -> ""
            is StringEncodedValue -> v.value
            is IntEncodedValue -> v.value.toString()
            is LongEncodedValue -> v.value.toString()
            is BooleanEncodedValue -> v.value.toString()
            is FloatEncodedValue -> v.value.toString()
            is DoubleEncodedValue -> v.value.toString()
            is ByteEncodedValue -> v.value.toString()
            is ShortEncodedValue -> v.value.toString()
            is CharEncodedValue -> v.value.toString()
            else -> v.toString()
        }
    }

    private fun parseEncodedValue(type: String, text: String): EncodedValue? {
        if (text.isEmpty()) return null
        return when (type) {
            "Ljava/lang/String;" -> ImmutableStringEncodedValue(text)
            "I" -> text.toIntOrNull()?.let { ImmutableIntEncodedValue(it) }
            "J" -> text.toLongOrNull()?.let { ImmutableLongEncodedValue(it) }
            "Z" -> text.lowercase().toBooleanStrictOrNull()?.let { ImmutableBooleanEncodedValue.forBoolean(it) }
            "F" -> text.toFloatOrNull()?.let { ImmutableFloatEncodedValue(it) }
            "D" -> text.toDoubleOrNull()?.let { ImmutableDoubleEncodedValue(it) }
            "B" -> text.toByteOrNull()?.let { ImmutableByteEncodedValue(it) }
            "S" -> text.toShortOrNull()?.let { ImmutableShortEncodedValue(it) }
            "C" -> text.firstOrNull()?.let { ImmutableCharEncodedValue(it) }
            else -> null
        }
    }
}
