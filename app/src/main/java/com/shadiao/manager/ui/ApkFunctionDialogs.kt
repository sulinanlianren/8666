package com.shadiao.manager.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.shadiao.manager.R

/**
 * 1:1 MT-style dialogs for all 15 APK functions shown in the reference video.
 */
object ApkFunctionDialogs {

    private val BLUE = Color.parseColor("#2196F3")
    private val TEXT_DARK = Color.parseColor("#222222")
    private val TEXT_GRAY = Color.parseColor("#757575")

    data class SignOptions(val keyName: String, val scheme: String, val customV1Name: String?)
    data class OptimizeOptions(val perf: Boolean, val size: Boolean, val extreme: Boolean, val autoSign: Boolean)
    data class XmlReplaceOptions(
        val find: String,
        val replace: String,
        val searchType: String,
        val idToName: Boolean,
        val caseSensitive: Boolean,
        val regex: Boolean,
        val autoSign: Boolean
    )
    data class CoexistOptions(val newPkg: String, val fixAuthorities: Boolean, val fixPermissions: Boolean, val autoSign: Boolean)
    data class ResObfuscateOptions(
        val renameFiles: Boolean,
        val rootDir: String,
        val namingMode: Int,
        val renameResNames: Boolean,
        val nameTemplate: String,
        val autoSign: Boolean
    )
    data class ResPruneOptions(val selectedTypes: List<String>)
    data class ResDeobfuscateOptions(val autoDetectExt: Boolean, val renameArscNames: Boolean, val autoSign: Boolean)
    data class SigBypassOptions(
        val injectClass: String,
        val useOrigApk: Boolean,
        val soName: String,
        val origApkPath: String,
        val extractPath: String,
        val autoSign: Boolean
    )
    data class DexDecryptOptions(
        val sandbox: Boolean,
        val fastAlgo: Boolean,
        val customFunc: Boolean,
        val targetClasses: String,
        val autoSign: Boolean
    )
    data class DexAntiObfOptions(val restoreMode: Boolean, val genMapping: Boolean, val autoSign: Boolean)
    data class LogInjectOptions(
        val mode: String,
        val rewriteLine: Boolean,
        val customFormat: Boolean,
        val customFile: Boolean,
        val targetClasses: String,
        val autoSign: Boolean
    )
    data class DexRepartitionOptions(val mode: String, val maxCount: Int, val autoSign: Boolean)
    data class FileProviderOptions(val className: String, val authority: String, val writeManifest: Boolean, val autoSign: Boolean)

    // 1. APK 签名
    fun showApkSignDialog(
        context: Context,
        packageName: String,
        onManageKeys: () -> Unit,
        onConfirm: (SignOptions) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "APK 签名")

        var selectedKey = "默认"
        var selectedScheme = "V1 + V2 + V3"

        body.addView(dropdownRow(context, "签名密钥", selectedKey, listOf("默认", "内置调试密钥 (shadiao_repack.p12)")) {
            selectedKey = it
        })
        body.addView(dropdownRow(context, "签名方案", selectedScheme, listOf("V1 + V2 + V3", "V1 + V2", "V2 + V3", "V1")) {
            selectedScheme = it
        })

        val v1Switch = SwitchCompat(context)
        val v1Input = EditText(context).apply {
            setText("CERT")
            hint = "V1 签名文件名前缀"
            visibility = View.GONE
        }
        v1Switch.setOnCheckedChangeListener { _, checked ->
            v1Input.visibility = if (checked) View.VISIBLE else View.GONE
        }
        body.addView(switchRow(context, "自定义 V1 签名数据文件名", v1Switch))
        body.addView(v1Input)

        body.addView(TextView(context).apply {
            text = "当前签名选项仅应用于此包名\n>> ${packageName.ifBlank { "未知包名" }}"
            textSize = 12.5f
            setTextColor(BLUE)
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
        })

        val btnManage = actionBtn(context, "管理") {
            dialog.dismiss()
            onManageKeys()
        }
        footer.addView(btnManage)
        footer.addView(spacer(context))
        footer.addView(actionBtn(context, "取消") { dialog.dismiss() })
        footer.addView(actionBtn(context, "确定") {
            dialog.dismiss()
            val v1Name = if (v1Switch.isChecked) v1Input.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } else null
            onConfirm(SignOptions(selectedKey, selectedScheme, v1Name))
        })

        dialog.show()
    }

    // 3. APK 优化
    fun showApkOptimizeDialog(context: Context, onConfirm: (OptimizeOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "APK 优化")

        val swPerf = SwitchCompat(context).apply { isChecked = true }
        val swSize = SwitchCompat(context).apply { isChecked = false }
        val swExtreme = SwitchCompat(context).apply { isChecked = false }
        body.addView(switchRow(context, "性能优化", swPerf))
        body.addView(switchRow(context, "大小优化", swSize))
        body.addView(switchRow(context, "启用极限压缩", swExtreme))

        body.addView(descText(context,
            "性能优化：将图片、音频等资源文件以存储方式进行打包和 4K 对齐\n\n" +
                "大小优化：尽可能对所有文件以压缩方式进行打包以减小体积\n\n" +
                "极限压缩：使用极限压缩算法对必要的数据重新进行压缩，以获得更小的体积，或处理步骤需要等待较长的时间",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(OptimizeOptions(swPerf.isChecked, swSize.isChecked, swExtreme.isChecked, cbAutoSign.isChecked))
        }
        dialog.show()
    }

    // 4. XML 批量替换
    fun showXmlBatchReplaceDialog(context: Context, onConfirm: (XmlReplaceOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "XML 批量替换")

        val findInput = EditText(context).apply { hint = "输入要查找的内容" }
        val replInput = EditText(context).apply { hint = "输入替换后的内容" }
        body.addView(labeledInput(context, "查找内容", findInput))
        body.addView(labeledInput(context, "替换内容", replInput))

        var searchType = "代码"
        body.addView(dropdownRow(context, "搜索类型", searchType, listOf("代码", "字符串", "资源ID", "颜色", "整数")) {
            searchType = it
        })

        val cbIdToName = CheckBox(context).apply { text = "ID 转名称"; isChecked = true; setTextColor(TEXT_DARK) }
        val cbCase = CheckBox(context).apply { text = "区分大小写"; isChecked = false; setTextColor(TEXT_DARK) }
        val cbRegex = CheckBox(context).apply { text = "正则表达式"; isChecked = false; setTextColor(TEXT_DARK) }
        body.addView(cbIdToName)
        body.addView(cbCase)
        body.addView(cbRegex)

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            val f = findInput.text?.toString().orEmpty()
            if (f.isEmpty()) {
                Toast.makeText(context, "查找内容不能为空", Toast.LENGTH_SHORT).show()
                return@addAutoSignFooter
            }
            onConfirm(
                XmlReplaceOptions(
                    find = f,
                    replace = replInput.text?.toString().orEmpty(),
                    searchType = searchType,
                    idToName = cbIdToName.isChecked,
                    caseSensitive = cbCase.isChecked,
                    regex = cbRegex.isChecked,
                    autoSign = cbAutoSign.isChecked
                )
            )
        }
        dialog.show()
    }

    // 5. APK 共存
    fun showCoexistDialog(context: Context, oldPkg: String, onConfirm: (CoexistOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "APK 共存")

        val base = oldPkg.ifBlank { "com.example.app" }
        val pkgInput = EditText(context).apply { setText("$base.clone"); hint = "例如 com.example.clone" }
        body.addView(labeledInput(context, "新包名 (applicationId)", pkgInput))

        val swAuth = SwitchCompat(context).apply { isChecked = true }
        val swPerm = SwitchCompat(context).apply { isChecked = true }
        body.addView(switchRow(context, "同步修改 Provider Authorities", swAuth))
        body.addView(switchRow(context, "同步修改权限与进程名", swPerm))

        body.addView(descText(context,
            "将修改 Manifest 与 resources.arsc 包名，并保留原始组件完整类名，使修改版与原版可在同一设备共存安装。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(CoexistOptions(pkgInput.text.toString().trim(), swAuth.isChecked, swPerm.isChecked, cbAutoSign.isChecked))
        }
        dialog.show()
    }

    // 6. RES 资源混淆
    fun showResObfuscateDialog(context: Context, onConfirm: (ResObfuscateOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "RES 资源混淆")

        val swRenameFiles = SwitchCompat(context).apply { isChecked = true }
        body.addView(switchRow(context, "重命名资源文件", swRenameFiles))

        val rootInput = EditText(context).apply { setText("r"); hint = "例如 r 或 r1" }
        body.addView(labeledInput(context, "文件放置路径", rootInput))

        body.addView(TextView(context).apply {
            text = "文件命名方式"
            textSize = 12.5f
            setTextColor(TEXT_GRAY)
            setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
        })
        val rg = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val modes = listOf(
            "数字字母组合（混合大小写）",
            "数字字母组合（不混合大小写）",
            "特殊字符随机组合",
            "指定字符随机组合"
        )
        modes.forEachIndexed { idx, label ->
            rg.addView(RadioButton(context).apply {
                id = 1000 + idx
                text = label
                setTextColor(TEXT_DARK)
                textSize = 13.5f
            })
        }
        rg.check(1000)
        body.addView(rg)

        val swRenameNames = SwitchCompat(context).apply { isChecked = true }
        body.addView(switchRow(context, "重命名资源名称", swRenameNames))

        val nameInput = EditText(context).apply { setText("SD_Bin"); hint = "自定义资源名称前缀" }
        body.addView(nameInput)

        body.addView(descText(context,
            "如果想要生成不重复的资源名称，您可以在自定义名称末尾加上：{RAN}",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            val modeIdx = (rg.checkedRadioButtonId - 1000).coerceAtLeast(0)
            onConfirm(
                ResObfuscateOptions(
                    renameFiles = swRenameFiles.isChecked,
                    rootDir = rootInput.text.toString().trim().trim('/'),
                    namingMode = modeIdx,
                    renameResNames = swRenameNames.isChecked,
                    nameTemplate = nameInput.text.toString().trim(),
                    autoSign = cbAutoSign.isChecked
                )
            )
        }
        dialog.show()
    }

    // 7. RES 资源精简
    fun showResPruneDialog(
        context: Context,
        packageName: String,
        resTypes: List<String>,
        onConfirm: (ResPruneOptions) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "RES 资源精简")

        val rootCb = CheckBox(context).apply {
            text = packageName.ifBlank { "resources.arsc" }
            setTextColor(TEXT_DARK)
            typeface = Typeface.DEFAULT_BOLD
        }
        body.addView(rootCb)

        val typeBoxes = mutableListOf<Pair<String, CheckBox>>()
        val typesToShow = resTypes.ifEmpty {
            listOf("anim", "animator", "bool", "color", "dimen", "drawable", "integer", "interpolator", "layout", "string", "style")
        }
        typesToShow.forEach { typeName ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((18 * d).toInt(), 0, 0, 0)
            }
            val arrow = TextView(context).apply {
                text = "›"
                textSize = 16f
                setTextColor(TEXT_GRAY)
                setPadding(0, 0, (8 * d).toInt(), 0)
            }
            val cb = CheckBox(context).apply {
                text = typeName
                setTextColor(TEXT_DARK)
                textSize = 13.5f
            }
            row.addView(arrow)
            row.addView(cb)
            body.addView(row)
            typeBoxes.add(typeName to cb)
        }

        rootCb.setOnCheckedChangeListener { _, checked ->
            typeBoxes.forEach { it.second.isChecked = checked }
        }

        footer.addView(spacer(context))
        footer.addView(actionBtn(context, "取消") { dialog.dismiss() })
        footer.addView(actionBtn(context, "确定") {
            val selected = typeBoxes.filter { it.second.isChecked }.map { it.first }
            if (selected.isEmpty()) {
                Toast.makeText(context, "请勾选要删除的资源配置项", Toast.LENGTH_SHORT).show()
                return@actionBtn
            }
            dialog.dismiss()
            onConfirm(ResPruneOptions(selected))
        })
        dialog.show()
    }

    // 8. RES 反资源混淆
    fun showResDeobfuscateDialog(context: Context, onConfirm: (ResDeobfuscateOptions) -> Unit) {
        val (dialog, body, footer) = buildShell(context, "RES 反资源混淆")
        val swExt = SwitchCompat(context).apply { isChecked = true }
        val swArsc = SwitchCompat(context).apply { isChecked = true }
        body.addView(switchRow(context, "自动识别文件后缀名", swExt))
        body.addView(switchRow(context, "重命名 Arsc 资源名称", swArsc))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(ResDeobfuscateOptions(swExt.isChecked, swArsc.isChecked, cbAutoSign.isChecked))
        }
        dialog.show()
    }

    // 9. 去除签名校验
    fun showSigBypassDialog(
        context: Context,
        onScanOnly: () -> Unit,
        onConfirm: (SigBypassOptions) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "去除签名校验", infoAction = {
            AlertDialog.Builder(context)
                .setTitle("技术原理说明")
                .setMessage("通过动态代理替换 ActivityThread.sPackageManager 与 PackageManager.mPM，在应用读取自身签名时返回原安装包证书。")
                .setPositiveButton("关闭", null)
                .show()
        })

        val clsInput = EditText(context).apply { setText("com.shadiao.pms.PmsHookApp") }
        val swOrig = SwitchCompat(context).apply { isChecked = true }
        val soInput = EditText(context).apply { setText("SignatureKiller0") }
        val origPathInput = EditText(context).apply { setText("assets/origin0.apk") }
        val extractPathInput = EditText(context).apply { setText("files/origin0.apk") }

        body.addView(labeledInput(context, "注入类名", clsInput))
        body.addView(switchRow(context, "使用原包过签", swOrig))
        body.addView(labeledInput(context, "注入 so 库名", soInput))
        body.addView(labeledInput(context, "注入原包路径", origPathInput))
        body.addView(labeledInput(context, "原包解压路径", extractPathInput))

        body.addView(descText(context,
            "免责声明：该功能仅用于 APP 安全性测试，请勿用于违法用途！使用该功能即表示同意该声明。如果您想了解本功能的过滤机制，可点击右上角的说明按钮获取技术原理。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        footer.addView(cbAutoSign)
        footer.addView(spacer(context))
        footer.addView(actionBtn(context, "扫描") {
            dialog.dismiss()
            onScanOnly()
        })
        footer.addView(actionBtn(context, "取消") { dialog.dismiss() })
        footer.addView(actionBtn(context, "确定") {
            dialog.dismiss()
            onConfirm(
                SigBypassOptions(
                    injectClass = clsInput.text.toString().trim(),
                    useOrigApk = swOrig.isChecked,
                    soName = soInput.text.toString().trim(),
                    origApkPath = origPathInput.text.toString().trim(),
                    extractPath = extractPathInput.text.toString().trim(),
                    autoSign = cbAutoSign.isChecked
                )
            )
        })
        dialog.show()
    }

    // 10. DEX 字符串解密
    fun showDexStringDecryptDialog(
        context: Context,
        onReportOnly: () -> Unit,
        onConfirm: (DexDecryptOptions) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "DEX 字符串解密")

        val swSandbox = SwitchCompat(context).apply { isChecked = false }
        val swFast = SwitchCompat(context).apply { isChecked = true }
        val swCustom = SwitchCompat(context).apply { isChecked = false }
        body.addView(switchRow(context, "启用安全沙箱", swSandbox))
        body.addView(switchRow(context, "使用加速版算法", swFast))
        body.addView(switchRow(context, "自定义解密函数", swCustom))

        val classInput = EditText(context).apply {
            hint = "一行一条，处理所有的类请留空"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        body.addView(classScopeHeader(context, "需要解密的类", onPreview = {
            dialog.dismiss()
            onReportOnly()
        }, onHelp = {
            Toast.makeText(context, "留空将扫描全部 DEX 中的 Base64/Hex/URL/Unicode 编码字符串并尝试还原", Toast.LENGTH_LONG).show()
        }))
        body.addView(classInput)

        body.addView(descText(context, "尝试对 Dex 中被加密的字符串进行还原，目前已支持多种常见编码与字符串格式。", d))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(
                DexDecryptOptions(
                    sandbox = swSandbox.isChecked,
                    fastAlgo = swFast.isChecked,
                    customFunc = swCustom.isChecked,
                    targetClasses = classInput.text?.toString().orEmpty(),
                    autoSign = cbAutoSign.isChecked
                )
            )
        }
        dialog.show()
    }

    // 11. 数据复用优化
    fun showDataReuseDialog(context: Context, onConfirm: (Boolean) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "数据复用优化", infoAction = {
            Toast.makeText(context, "将校验冗余资源并对 resources.arsc / .so / 内嵌 APK 执行 4K/4B 对齐", Toast.LENGTH_LONG).show()
        })

        body.addView(descText(context,
            "当你将一个 apk 文件打包进它本身时，整个 apk 文件体积将增加一倍。此外部的 apk 和内部的 apk 绝大多数数据都是重复的，造成空间浪费。\n\n" +
                "对于此类 apk 文件，使用该功能优化后，文件体积可缩小至接近原始体积。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(cbAutoSign.isChecked)
        }
        dialog.show()
    }

    // 12. DEX 混淆对抗
    fun showDexAntiObfuscationDialog(
        context: Context,
        onOpenTools: () -> Unit,
        onConfirm: (DexAntiObfOptions) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "DEX 混淆对抗")

        val swRestore = SwitchCompat(context).apply { isChecked = true }
        val swMapping = SwitchCompat(context).apply { isChecked = true }
        body.addView(switchRow(context, "使用还原模式", swRestore))
        body.addView(switchRow(context, "生成 mapping 文件", swMapping))

        val advRow = TextView(context).apply {
            text = "高级选项（打开 DEX 浏览 / 搜索 / 批量替换） ▾"
            textSize = 13.5f
            setTextColor(BLUE)
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            setOnClickListener {
                dialog.dismiss()
                onOpenTools()
            }
        }
        body.addView(advRow)

        body.addView(descText(context,
            "一些 APK 会使用非标准难以分辨的符号名称对 dex 进行混淆，如 Oo0、空字符等，使我们很难对代码进行代码分析。\n" +
                "本功能可快速对 dex 进行二次混淆分析，识别特殊混淆符号消除视觉干扰。\n" +
                "点击上方“高级选项”可直接进入 Smali / JADX 浏览、DEX 全局搜索与批量字符串替换。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(DexAntiObfOptions(swRestore.isChecked, swMapping.isChecked, cbAutoSign.isChecked))
        }
        dialog.show()
    }

    // 13. 注入日志记录
    fun showLogInjectDialog(context: Context, onPickClass: () -> Unit, onConfirm: (LogInjectOptions) -> Unit) {
        val (dialog, body, footer) = buildShell(context, "注入日志记录")

        var mode = "打印字符串"
        body.addView(dropdownRow(context, "注入方案", mode, listOf("打印字符串", "打印方法入口", "自定义 Tag (ShadiaoLog)")) {
            mode = it
        })

        val cbLine = CheckBox(context).apply { text = "重写源文件与行号"; isChecked = true; setTextColor(TEXT_DARK) }
        val cbFmt = CheckBox(context).apply { text = "自定义日志输出格式"; isChecked = false; setTextColor(TEXT_DARK) }
        val cbFile = CheckBox(context).apply { text = "自定义日志文件路径"; isChecked = false; setTextColor(TEXT_DARK) }
        body.addView(cbLine)
        body.addView(cbFmt)
        body.addView(cbFile)

        val classInput = EditText(context).apply {
            hint = "输入完整类名（例如 com.example.MainActivity），或点击“预览”从列表选择"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        body.addView(classScopeHeader(context, "需要注入的类", onPreview = {
            dialog.dismiss()
            onPickClass()
        }, onHelp = {
            Toast.makeText(context, "可点击右侧“预览”直接浏览 DEX 类列表并选择目标类注入 Log.d", Toast.LENGTH_LONG).show()
        }))
        body.addView(classInput)

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(
                LogInjectOptions(
                    mode = mode,
                    rewriteLine = cbLine.isChecked,
                    customFormat = cbFmt.isChecked,
                    customFile = cbFile.isChecked,
                    targetClasses = classInput.text?.toString().orEmpty().trim(),
                    autoSign = cbAutoSign.isChecked
                )
            )
        }
        dialog.show()
    }

    // 14. DEX 重新划分
    fun showDexRepartitionDialog(context: Context, onConfirm: (DexRepartitionOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "DEX 重新划分")

        var mode = "按限制分配"
        body.addView(dropdownRow(context, "分配方式", mode, listOf("按限制分配", "按类数量分配", "均匀分配")) { mode = it })

        val countInput = EditText(context).apply {
            setText("65536")
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "最大为 65536（建议 64000）"
        }
        body.addView(labeledInput(context, "方法数量", countInput))

        body.addView(descText(context,
            "分配方式说明：限制每个 dex 中的方法数量，最大为 65536。限制越大生成的 dex 数量越少，反之则越多。如无特殊需求，建议输入 64000 来为后续的 dex 修改留出空间。\n" +
                "如果处理后生成了多个 dex，则该 app 将不能在安卓 5.0 以下系统运行。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            val max = (countInput.text.toString().toIntOrNull() ?: 65536).coerceIn(100, 65536)
            onConfirm(DexRepartitionOptions(mode, max, cbAutoSign.isChecked))
        }
        dialog.show()
    }

    // 15. 注入文件提供器
    fun showFileProviderDialog(context: Context, packageName: String, onConfirm: (FileProviderOptions) -> Unit) {
        val d = context.resources.displayMetrics.density
        val (dialog, body, footer) = buildShell(context, "注入文件提供器")

        val clsInput = EditText(context).apply { setText("com.shadiao.injected.ShadiaoFileProvider") }
        val authInput = EditText(context).apply {
            setText(if (packageName.isNotBlank()) "$packageName.shadiao.fileprovider" else "")
            hint = "留空则使用 <包名>.shadiao.fileprovider"
        }
        val swManifest = SwitchCompat(context).apply { isChecked = true }

        body.addView(labeledInput(context, "Provider 类名", clsInput))
        body.addView(labeledInput(context, "Authority", authInput))
        body.addView(switchRow(context, "同步写入 AndroidManifest.xml", swManifest))
        body.addView(descText(context,
            "向目标 APK 的 DEX 编译注入独立的 ShadiaoFileProvider，并在 AndroidManifest.xml 中注册 <provider> 节点（grantUriPermissions=true）。",
            d
        ))

        val cbAutoSign = autoSignCheckBox(context, checked = true)
        addAutoSignFooter(context, dialog, footer, cbAutoSign) {
            onConfirm(
                FileProviderOptions(
                    className = clsInput.text.toString().trim(),
                    authority = authInput.text.toString().trim(),
                    writeManifest = swManifest.isChecked,
                    autoSign = cbAutoSign.isChecked
                )
            )
        }
        dialog.show()
    }

    // --- UI Helpers ---

    private fun buildShell(
        context: Context,
        titleText: String,
        infoAction: (() -> Unit)? = null
    ): Triple<AlertDialog, LinearLayout, LinearLayout> {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val titleView = TextView(context).apply {
            text = titleText
            textSize = 18.5f
            setTextColor(TEXT_DARK)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(titleView)
        if (infoAction != null) {
            val infoBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_drawer_info)
                setColorFilter(TEXT_GRAY)
                setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
                setOnClickListener { infoAction() }
            }
            headerRow.addView(infoBtn)
        }
        root.addView(headerRow)

        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(body)
        }
        root.addView(scroll)

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (12 * d).toInt(), 0, 0)
        }
        root.addView(footer)

        val dialog = AlertDialog.Builder(context).setView(root).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        return Triple(dialog, body, footer)
    }

    private fun switchRow(context: Context, label: String, sw: SwitchCompat): View {
        val d = context.resources.displayMetrics.density
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
            addView(TextView(context).apply {
                text = label
                textSize = 14.5f
                setTextColor(TEXT_DARK)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(sw)
        }
    }

    private fun dropdownRow(
        context: Context,
        label: String,
        initial: String,
        options: List<String>,
        onPick: (String) -> Unit
    ): View {
        val d = context.resources.displayMetrics.density
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val tvLabel = TextView(context).apply {
            text = label
            textSize = 14.5f
            setTextColor(TEXT_GRAY)
            setPadding(0, 0, (12 * d).toInt(), 0)
        }
        val tvVal = TextView(context).apply {
            text = initial
            textSize = 14.5f
            setTextColor(TEXT_DARK)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val arrow = TextView(context).apply {
            text = "▾"
            textSize = 16f
            setTextColor(TEXT_GRAY)
        }
        row.addView(tvLabel)
        row.addView(tvVal)
        row.addView(arrow)
        row.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle(label)
                .setItems(options.toTypedArray()) { _, idx ->
                    val chosen = options[idx]
                    tvVal.text = chosen
                    onPick(chosen)
                }
                .show()
        }
        return row
    }

    private fun labeledInput(context: Context, label: String, input: EditText): View {
        val d = context.resources.displayMetrics.density
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(TEXT_GRAY)
            })
            addView(input)
        }
    }

    private fun classScopeHeader(context: Context, label: String, onPreview: () -> Unit, onHelp: () -> Unit): View {
        val d = context.resources.displayMetrics.density
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (2 * d).toInt())
            addView(TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(TEXT_GRAY)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(context).apply {
                text = "预览"
                textSize = 13f
                setTextColor(BLUE)
                setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
                setOnClickListener { onPreview() }
            })
            addView(TextView(context).apply {
                text = "?"
                textSize = 14f
                setTextColor(BLUE)
                typeface = Typeface.DEFAULT_BOLD
                setPadding((6 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
                setOnClickListener { onHelp() }
            })
        }
    }

    private fun descText(context: Context, textStr: String, d: Float): TextView {
        return TextView(context).apply {
            text = textStr
            textSize = 12f
            setTextColor(TEXT_GRAY)
            setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
        }
    }

    private fun autoSignCheckBox(context: Context, checked: Boolean): CheckBox {
        return CheckBox(context).apply {
            text = "自动签名"
            isChecked = checked
            setTextColor(TEXT_DARK)
            textSize = 14f
        }
    }

    private fun addAutoSignFooter(
        context: Context,
        dialog: AlertDialog,
        footer: LinearLayout,
        cbAutoSign: CheckBox,
        onOk: () -> Unit
    ) {
        footer.addView(cbAutoSign)
        footer.addView(spacer(context))
        footer.addView(actionBtn(context, "取消") { dialog.dismiss() })
        footer.addView(actionBtn(context, "确定") {
            dialog.dismiss()
            onOk()
        })
    }

    private fun actionBtn(context: Context, label: String, onClick: () -> Unit): TextView {
        val d = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            textSize = 14.5f
            setTextColor(BLUE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun spacer(context: Context): View {
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
    }
}
