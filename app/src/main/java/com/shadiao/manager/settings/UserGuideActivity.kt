package com.shadiao.manager.settings

import android.app.Dialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class UserGuideActivity : AppCompatActivity() {

    private data class GuideSection(
        val category: String,
        val title: String,
        val summary: String,
        val imageAsset: String? = null,
        val imageCaption: String? = null,
        val steps: List<String>
    )

    private val sections = listOf(
        GuideSection(
            category = "最新更新：v4.6.65 安装改成直接弹窗 & 修复空间紧时报错",
            title = "0. 点击安装包直接弹出安装框，不再多跳页面（v4.6.63）",
            summary = "按你的使用习惯改成跟 MT管理器 一样：点安装直接弹系统安装框，不用再先进一个页面再点一次「立即安装」，同时修复了空间紧时报错「Failed to allocate ... only 0 allocatable」的问题。",
            steps = listOf(
                "1）直接弹窗安装：点击任意安装包选择安装时，直接弹出系统安装确认框，省掉多余页面和重复点击。",
                "2）修复空间紧报错：内置安装器不再提前强行占坑分配空间；即使手机剩余空间偏紧也能正常拉起安装，遇到受限时自动切换为直接安装弹窗。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.62 逆向基准测试闭环与多引擎目录创建加固",
            title = "0. 逆向基础功能全链路基准测试 + 多引擎写回目录防丢加固（v4.6.62）",
            summary = "在逆向基准 APK 全链路实测中修复 3 处写回前未自动创建工作/输出目录的潜在 ENOENT 隐患，并新增标准多 DEX+SO+AXML/ARSC 基准端到端测试套件。",
            steps = listOf(
                "1）核心写回加固：ApkRepacker 单类 Smali 重编、DexAdvancedEngine 常量池写回、ApkBinaryResourceEngine 资源根/共存/精简/还原均强制创建父目录，消除 ENOENT 风险。",
                "2）逆向基准测试套件：新增 ReverseBenchmarkE2ETest，现场构建多 DEX+混淆+跨 DEX 调用+AXML/ARSC+AArch64 .so 基准 APK，闭环验证读取/修改/写回/4KB 对齐/v2 签名。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.61 修复多 DEX 混淆对抗 ENOENT 报错与内存优化",
            title = "0. 多 DEX 逐个流式重写 + 防止缓存目录被系统清理（v4.6.61）",
            summary = "修复对多 DEX 大包执行「DEX 混淆对抗」到重写 classes2.dex 时偶发工作目录丢失（ENOENT）并降低 60% 内存占用。",
            steps = listOf(
                "1）工作目录迁出 cacheDir：临时重写目录改存 filesDir 并每次写回前强制校验创建目录，避免系统清理缓存导致中断。",
                "2）逐个 DEX 流式重写 + 真包端到端实测：第二阶段逐个加载重写并立即释放内存，已在真实多 DEX 安装包上实测全部写回通过。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.60 修复 DEX 混淆对抗写回崩溃",
            title = "0. 修复重写 classes.dex 时字段/方法排序契约报错（v4.6.60）",
            summary = "修复对混淆 APK（如 MT管理器等）执行「DEX 混淆对抗」到 62% 重写 classes.dex 时触发 TimSort 排序崩溃的问题。",
            steps = listOf(
                "1）根因修复：字段与方法重命名引用改用不可变引用对象，彻底消除重命名后新旧名字混用导致的排序崩溃。",
                "2）同步验证：已通过单元测试与完整 APK 重编译签名校验。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.59 全场景 0 跳过自动化测试补齐",
            title = "0. 补齐混淆切换、SO 全指令、16MB 压测与坏包容错测试（v4.6.59）",
            summary = "在保留全部 415 项原有测试基础上，补齐智能混淆切 JADX 断言、ARM64/ARM32 全指令编码闭环、16MB 大文件零拷贝压测、损坏压缩包容错与开屏耗时校验。",
            steps = listOf(
                "1）上传源码即可跑全量 GitHub Actions 自动流，任何一项失败或跳过都会拦截。",
                "2）软件本体保持 SDNative v4.7 首选、4 大开源备用与 150ms 秒进优化。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.58 开屏秒开优化 + 全功能自动流测试",
            title = "0. 消除启动白屏等待，秒进双栏文件夹（v4.6.58）",
            summary = "优化冷启动流程：消除开屏白屏等待并压缩动画至 150 毫秒，侧滑抽屉延后至首帧渲染后加载，打开软件更快直达文件夹。",
            steps = listOf(
                "1）开屏秒进主界面：启动时同步在后台预热 SDNative C++ 引擎，主界面首帧优先渲染双栏文件列表。",
                "2）GitHub Actions 全功能自动流测试：源码包内置 0 跳过单元测试与 Android 14 模拟器实机测试脚本。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.57 Root 深度系统权限工具（SDNative v4.7）",
            title = "0. 分区读写挂载、SELinux 切换与文件权限/上下文修改（v4.6.57）",
            summary = "升级到 SDNative v4.7，由自研 C++ 引擎优先读取系统挂载表与文件权限/SELinux 属性，配合 Root/Shizuku 实现一键挂载读写、SELinux 模式切换及可视化 chmod/chown/chcon 修改。",
            steps = listOf(
                "1）系统权限总面板：打开左侧抽屉 ->「Root 深度系统权限工具」，可直接查看 /、/system、/vendor、/data 分区的读写状态和 SELinux 状态，支持一键挂载 /system 读写或切换 SELinux 模式。",
                "2）修改任意文件权限与 SELinux：长按文件或文件夹选「权限/SELinux」，可视化勾选读/写/执行权限或点 0644/0755 快捷预设，也可修改 UID:GID 所有者与 SELinux 上下文。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.56 智能反编译切换 + SO 全指令编码器（SDNative v4.6）",
            title = "0. 复杂代码自动升级精修 + SO 改指令支持完整 ARM64/ARM32 语法（v4.6.56）",
            summary = "升级到 SDNative v4.6：反编译新增混淆/复杂度智能判断，同时把 SO「改指令」编码器写进自研 C++ 引擎并大幅扩充常用指令。",
            steps = listOf(
                "1）反编译智能切换：日常类继续由 SDNative 秒开；若检测到大量复杂字节码或混淆代码，会自动切换到备用引擎 JADX 精修输出（失败仍保留自研结果）。",
                "2）SO 改指令全语法支持（SDNative v4.6）：打开任意 .so 文件点右上角「改指令」，现已由 C++ 原生支持 ARM64（NOP、RET、BRK、MOV/MOVZ/MOVN/MOVK、ADD/SUB、CMP、B/BL/B.EQ/B.NE、CBZ/CBNZ、BR/BLR、LDR/STR）与 ARM32（MOV/MVN、ADD/SUB、CMP、B/BL/BEQ/BNE、LDR/STR、BX LR）直接汇编写入。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.55 自研第 5 套 DEX→Java 反编译引擎（SDNative v4.5）",
            title = "0. 摆脱第三方开源依赖，纯 C++ 自研 DEX 反编译引擎上线（v4.6.55）",
            summary = "升级到 SDNative v4.5，新增第 5 套完全自研的 C++20 DEX→Java 反编译引擎，不依赖 JADX / CFR / Vineflower / Procyon / dexlib2，秒级还原类结构、字段、方法签名与 Dalvik 字节码逻辑。",
            steps = listOf(
                "1）切换自研引擎：在任意 APK 或 DEX 里点开类源码，点击顶部菜单「切换引擎」，即可在 JADX、CFR、Vineflower、Procyon 之外选择第 5 套「SDNative (自研 C++)」。",
                "2）零第三方库纯 C++ 解析：直接通过 mmap 读取 DEX 文件头、字符串池、类型/字段/方法表、类注解与代码区（code_item），生成可读 Java 伪代码与方法体，大 DEX 秒开不卡顿。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.54 自研引擎 SDNative v4.0 全指令集反汇编",
            title = "0. 补全 ARM64 / ARM32 / 浮点指令反汇编，突破 2000 行上限（v4.6.54）",
            summary = "升级到 SDNative v4.0，大幅扩充 AArch64 与 ARM32 指令解码表并加入浮点/SIMD指令支持，反汇编上限由 2000 行提升至 50000 行（配合分页流畅浏览）。",
            steps = listOf(
                "1）全常用指令覆盖：补齐 AArch64 的 LDP/STP 函数序言尾声、LDRB/STRB/LDRH、逻辑移位/CMP/TST/TBZ、BR/BLR/BRK 与 FADD/FSUB/FMUL/FDIV/FCMP/FMOV 浮点指令。",
                "2）ARM32 + VFP 增强：补齐 PUSH/POP、移位立即数、LDR/STR 偏移与 VADD/VSUB/VMUL/VDIV 浮点指令。",
                "3）突破 2000 行截断：单次反汇编上限提升到 50000 行，大 .so 文件完整看清代码逻辑。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.53 自研引擎 SDNative v3.5 DEX/ARSC 原生解析",
            title = "0. 超大 DEX 常量池与 ARSC 字符串表纯 C++ 秒开（v4.6.53）",
            summary = "升级到 SDNative v3.5，不再依赖第三方 Java 对象图就能直接读取 DEX 字符串池、类列表与 ARSC 全局字符串表，打开大包更省内存、更稳更快。",
            steps = listOf(
                "1）Dex 编辑器秒开大 DEX：打开几十 MB 的 classes.dex 时，SDNative v3.5 直接在 C++ mmap 映射区解码字符串池与类索引，大幅减少卡顿和内存飙升。",
                "2）ARSC 全局常量池原生解析：支持 UTF-8 与 UTF-16LE 两种编码的 C++ 极速读取，异常时自动无缝回退兜底。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.52 自研引擎 SDNative v3.0 局部免重压改包",
            title = "0. 改 APK 仅压缩改动文件，未改条目零解压直拷（v4.6.52）",
            summary = "升级到 SDNative v3.0，修改大安装包里的 dex/xml/arsc 时不再把整包上千个文件重新解压再压缩，改包速度提升数倍。",
            steps = listOf(
                "1）未改动条目零重压直拷：重打包时，SDNative v3.0 直接从原 APK 拷贝未修改文件的原始压缩字节，只对替换或新增的文件做 zlib 压缩。",
                "2）自动重算 Android 对齐：.so 动态库自动按 4096 字节、resources.arsc 按 4 字节重新对齐，兼容 Android 11+ 免解压安装要求。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.51 自研引擎 SDNative v2.1 压缩包直读加速",
            title = "0. ZIP / APK 中央目录 C++ 极速解析 + 开源中文注释（v4.6.51）",
            summary = "把 ZIP / APK / JAR / XAPK 压缩包目录解析塞进自研 SDNative v2.1 C++ 引擎，同时补全 C++ 源码开源中文注释。",
            steps = listOf(
                "1）点开大 APK / 大 ZIP 压缩包更快：不再靠 Java 逐个创建对象，而是由 SDNative v2.1 直接用 mmap 零拷贝定位中央目录（支持 ZIP64 超大包），秒出内部文件列表。",
                "2）开源源码中文注释补全：C++ 核心文件 sdnative.cpp 已加上完整的中文模块说明和函数注释，方便开源阅读与二次开发。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.50 自研引擎 SDNative v2.0 全面提速",
            title = "0. 零拷贝复制/对比、64MB 秒搜与千行级 SO 反汇编（v4.6.50）",
            summary = "把大文件复制、目录统计、删除、文件内容搜索、二进制对比和 SO 反汇编全部切入自研 SDNative v2.0 C++ 原生引擎，大幅减少卡顿。",
            steps = listOf(
                "1）大文件复制/移动/删除更快：本地复制接入内核零拷贝（sendfile），文件夹统计与批量删除直接走 C++ 原生递归遍历，大目录秒出结果。",
                "2）搜索文件内容突破 2MB 限制：在精准匹配模式下，支持用 C++ mmap 零拷贝秒搜最高 64MB 大文件内容。",
                "3）二进制对比突破 8MB 限制 & SO 反汇编翻 5 倍：左右两栏对比大文件不再只看前 8MB，SO 代码节区一次反汇编上限提升到 2000 行。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.49 自研 C++ 原生引擎实装",
            title = "0. 远程 5 协议、SO 直接改指令与加密数据库解密（v4.6.49）",
            summary = "补齐最后 3 项高级能力：手机直接连 FTP/SFTP/SMB 网盘、SO 文件看流程图并直接改指令、加密 SQLite/WCDB 输入密码直接打开。",
            steps = listOf(
                "1）远程文件管理支持 5 大协议：打开左侧抽屉 ->「远程文件管理」，可切换本机 HTTP 局域网传文件、WebDAV、FTP、SFTP（SSH）以及电脑共享 SMB，支持浏览目录、上传、下载和删文件。",
                "2）SO / ELF 看控制流并直接改指令：点开任意 .so 文件，顶部新增「CFG」标签页可看代码基本块跳转流程；点右上角「改指令」，输入地址和指令（如 NOP、RET、MOV W0, #1）就能直接写回 .so 文件并自动备份 .bak。",
                "3）加密数据库（SQLCipher / WCDB）直接解密：点开微信等加密数据库时，会弹出密码框（支持普通密码和 64 位十六进制密钥，可勾选 WCDB 3.x 兼容模式），解密后就能像普通数据库一样看表、改数据和批量跑 SQL。"
            )
        ),
        GuideSection(
            category = "最新更新：v4.6.31 ~ v4.6.40 实用升级",
            title = "0. 云端字符串解密、自选文件夹、任务区折叠与大 DEX 秒开（v4.6.40）",
            summary = "云端拆包能自动解密隐藏文字并自选保存目录，后台任务自动折叠不占屏，打开独立 DEX 或超大 classes2.dex 切换引擎不再闪退或卡死。",
            steps = listOf(
                "0）云端大包上传防断连与实时进度（v4.6.39）：上传几十兆的大安装包到 GitHub 时，现在会实时显示已上传 MB 数与百分比，遇到网络波动断开会自动重连最多 3 次并清理残留临时包，大幅降低半路断线失败的概率。",
                "1）云端拆包优先原包直拆与空包拦截（v4.6.40）：直接用原安装包进行云端反编译，只有拆不出源码时才尝试修复压缩包；如果遇到加固包完全拆不出代码会直接提示并拦截空包，不再出现 0.00 MB 假结果；同时保留隐藏文字解密与「字符串解密汇总.txt」：点首页右上角「三个点 -> ☁️ 云端一键拆包」上传 APK 后，云端会自动先修复损坏的压缩包结构并开启智能反混淆，还会自动扫描并解密代码里隐藏的 Unicode、Base64、十六进制、字节数组异或、反转字符串，直接把明文标在代码行末尾，并额外生成一份「字符串解密汇总.txt」放在结果包里。",
                "2）导出和云端拆包都能「📁 选择目录...」：不管是点 APK 的「导出反编译压缩包」，还是在「☁️ 云端一键拆包」里手动选 APK，都可以直接点「📁 选择目录...」自由挑手机里的任意文件夹来存成品包，不用再手动输入长路径。",
                "3）后台任务区自动折叠：点顶部「任务区」时，已经跑完的任务会自动收起来只留标题和进度条，想看详细日志或复制 AI 诊断报告，点卡片右上角的「▾ 展开」就行。",
                "4）点开独立 .dex 也能顺畅看 Java 与切换 4 大引擎：从文件列表直接点开单独的 .dex 文件进入「Dex 编辑器」，点开任意类后点右上角「切到 Java」，再点「三个点 -> 反编译引擎」随意切换 JADX / CFR / Vineflower / Procyon，再也不会报错找不到临时文件；遇到没有方法体的空接口时点「方法流程图 (CFG)」也会给出明确提示。",
                "5）打开超大 DEX（如 classes2.dex）更稳更快：现在采用流式读取并单次解析字符串常量池与类列表，大幅减少内存占用，不容易卡死或闪退。"
            )
        ),
        GuideSection(
            category = "第一步：认识主界面和左右两个窗口",
            title = "1. 左右两栏怎么看、怎么换位置",
            summary = "软件打开就是左右两个文件窗口，两边互相独立，方便把左边的文件直接放到右边去。",
            imageAsset = "guide/guide_home.jpg",
            imageCaption = "首页双栏示意图（点击图片可放大查看）",
            steps = listOf(
                "1）怎么切换当前操作哪一边：你想操作左边，就点一下左边列表；想操作右边，就点一下右边列表。最上面会显示你当前正在看哪个文件夹。",
                "2）怎么交换左右两个窗口（⇄）：点屏幕最下面那一排第 4 个「双向箭头 ⇄」，左边和右边的文件夹就会立刻对调。",
                "3）怎么让另一边跳到当前文件夹：长按下面第 4 个「双向箭头 ⇄」，另一边窗口就会自动跟着跳过来。",
                "4）怎么退回上一层：点列表最上面的「..」，或者点屏幕最下面最右边的「向上箭头 ↑」，就能退回上一层文件夹。",
                "5）怎么前进和后退：点最下面第 1 个「←」和第 2 个「→」，就像浏览器一样往前/往后翻刚才看过的文件夹。"
            )
        ),
        GuideSection(
            category = "第一步：认识主界面和左右两个窗口",
            title = "2. 怎么复制、移动、新建、改名和删除",
            summary = "不用先复制再去找路径粘贴，直接从一边传到另一边就行。",
            imageAsset = "guide/guide_sec2.png",
            imageCaption = "双栏复制、移动与回收站恢复指引（点击放大）",
            steps = listOf(
                "1）复制或移动到另一边：先让另一边窗口停在你要放进去的文件夹里，然后回到这边「长按」你要操作的文件，点「复制 ->」或「移动 ->」，文件就直接过去了。",
                "2）新建文件夹或空白文件：点最下面中间的「+」号，选新建文件夹或新建文件，输入名字点确定就行。",
                "3）误删了怎么找回来：平时删文件不会直接彻底抹掉，而是先放进「回收站」。万一删错了，点左上角三道杠 ->「回收站」就能一键还原回原来的地方。"
            )
        ),
        GuideSection(
            category = "第一步：认识主界面和左右两个窗口",
            title = "2.5 实时进度条、隐藏到任务区与自动刷新（v4.6.30 新增）",
            summary = "解压、压缩、删除、复制、移动全都有实时进度条，还能点「隐藏」放到右上角「任务区」查看记录。",
            steps = listOf(
                "1）实时看到干了多少、还有多少：解压、压缩、删除大文件夹、复制或移动文件时，弹窗标题会实时显示「正在解压...(已完成/总数)」，下面能看到当前正在处理哪个文件以及总进度条，不会傻等以为卡死。",
                "2）点右上角「隐藏」继续干别的：如果文件很大，点进度窗口右上角的蓝色「隐藏」，它就会缩到顶部「任务区」里继续跑，你可以照常浏览其他文件夹。",
                "3）所有任务都在「任务区」留有记录：不管任务成功还是失败，都会自动保存记录在顶部「任务区」里（重启软件也不会丢），点开就能看结果或失败原因。",
                "4）删除/操作完自动刷新：删除单个文件、批量删除或解压/复制完成后，左右两边文件列表会自动刷新，不需要再手动点刷新。"
            )
        ),
        GuideSection(
            category = "第二步：快捷手势与常用功能入口",
            title = "3. 底部往上滑：一秒找回最近打开的文件夹",
            summary = "不用一层一层点文件夹，从底部往上滑就能直接跳。",
            imageAsset = "guide/guide_recent.jpg",
            imageCaption = "底部上滑弹出的「最近 / 书签」面板（点击放大）",
            steps = listOf(
                "1）怎么呼出：手指放在屏幕最下面那一排工具栏上，轻轻往上一滑（或者长按「+」号），就会弹出「最近 / 书签」面板。",
                "2）快速搜索：点面板右上角的「放大镜」，输入文件夹名字就能立刻过滤出来。",
                "3）收藏常用文件夹：点面板右上角「三个点」->「添加分组/书签」，或者长按文件夹选「添加书签」，以后点一下就能直达。"
            )
        ),
        GuideSection(
            category = "第二步：快捷手势与常用功能入口",
            title = "4. 在浏览器下载完文件，怎么一键找到它",
            summary = "不用去记浏览器把东西下载到哪个角落了。",
            imageAsset = "guide/guide_locate.jpg",
            imageCaption = "在系统分享面板点「定位所在位置」直接跳进文件夹（点击放大）",
            steps = listOf(
                "1）在手机浏览器、下载管理或者其他软件里，找到你刚下载好的文件，点「分享」或「用其他应用打开」。",
                "2）在弹出来的图标列表里，找到并点一下「定位所在位置」（SD管理器图标）。",
                "3）软件会自动打开并进到对应文件夹，自动滚动到那个文件并用金黄色高亮标出，不用自己翻找。"
            )
        ),
        GuideSection(
            category = "第二步（新增）：DEX / ARSC / 网页与文档全套工具",
            title = "v4.5.0 新增：MT 风格全功能逆向与文档查看",
            summary = "点 .dex、AndroidManifest.xml、resources.arsc、网页和 Markdown 都有完整工具，耗时操作都会显示进度条。",
            steps = listOf(
                "1）点 .dex 文件：可选 Dex编辑器++（多 DEX 树状浏览/常量/搜索）、Dex编辑器（类列表+字符常量池+类信息/字段/方法编辑）、Dex修复、Dex属性、Dex转Jar、Dex转Smali、Dex字符串解密、翻译模式、Dex对比。",
                "2）点 AndroidManifest.xml：可选「反编译」看 XML 源码，或选「字符常量池」直接改包名/权限等字符串并保存。",
                "3）点 resources.arsc：进入 Arsc 编辑器，支持字符常量池、搜索资源值（字符串/整数/十六进制）、ID 定位资源，以及 11 种资源类型下拉编辑。",
                "4）点未知文件或「打开方式...」：弹出 5 标签网格窗口（内置/文本/图片/视频/音频），不再强行跳十六进制。",
                "5）点 HTML 网页 / Markdown(.md)：HTML 支持全屏与网页调试；.md 支持缩放、搜索、全屏、一键切换编辑，还能在右上角设置点击时是每次询问、直接编辑还是直接预览。"
            )
        ),
        GuideSection(
            category = "第三步：看手机自带应用和系统根目录",
            title = "5. 怎么打开系统根目录 / 和手机自带软件",
            summary = "手机没 Root 也能用，只要配合 Shizuku 授权就行。",
            imageAsset = "guide/guide_apps.jpg",
            imageCaption = "「已安装应用」支持用户应用与系统应用切换与秒开缓存（点击放大）",
            steps = listOf(
                "1）看手机里的全部软件：点左上角「三道杠」打开侧边栏 -> 点「已安装应用」。顶部可以切换「用户应用」和「系统应用」，点任意软件就能提取出它的安装包（APK）。",
                "2）为什么第二次点进去这么快：软件会自动记住刚加载好的列表，返回后再点进去不用重新转圈；如果你刚装了新软件，点右上角「三个点 -> 刷新」即可。",
                "3）怎么进系统根目录 /：在侧边栏点「根目录 /」。如果手机已经 Root，会弹出超级用户授权；如果没 Root，请先在手机里启动 Shizuku，再点「根目录 /」并允许授权，就能正常浏览系统目录。"
            )
        ),
        GuideSection(
            category = "第三步：看手机自带应用和系统根目录",
            title = "6. 左侧边栏和深浅主题怎么用",
            summary = "常用工具、存储空间、回收站和设置都在左侧边栏里。",
            imageAsset = "guide/guide_drawer.jpg",
            imageCaption = "左侧边栏功能总览（点击图片可放大）",
            steps = listOf(
                "1）打开侧边栏：点左上角「三道杠」，或者从屏幕最左边往右滑。",
                "2）怎么切换深色/浅色主题：点侧边栏下面的「设置」-> 点「主题颜色」，选择「深色主题」、「浅色主题」或「跟随系统」，首页、设置、帮助和文件查看器都会一起变色。"
            )
        ),
        GuideSection(
            category = "第四步：各种文件直接点开就能看",
            title = "7. 图片、视频、音乐、PDF、表格、字体怎么看",
            summary = "常见文件全部内置好了播放器/查看器，不用每次都跳到别的软件。",
                        imageCaption = "多媒体、文档表格与压缩包处理指引（点击放大）",
            steps = listOf(
                "• 看图片与 GIF 逐帧拆帧：点开 JPG / PNG / WEBP 可双指缩放、旋转 90°；点开 GIF 动图会显示逐帧进度条，支持暂停/播放、上一帧/下一帧微调、「导出当前帧」和「全部拆帧 PNG」直接把每一帧存成图片。",
                "• 看 SVG 矢量图与点九图（.9.png）：点开 .svg 文件可直接缩放查看并导出 PNG；点开 .9.png 可进入点九图编辑器，可视化调整拉伸黑线和文字内容边距并保存。",
                "• 看网页与网页调试（.html / .htm）：点开即可直接运行 HTML 动画和 JS 脚本；点击工具栏「网页调试」可打开控制台，实时查看 Console 日志、DOM 节点、LocalStorage 和执行 JS 表达式。",
                "• 看视频与音乐（MP4 / MKV / MP3 / FLAC 等）：直接点开播放，视频支持快进/快退 10 秒和 0.5x~2.0x 倍速；极少数特殊编码若播不了，点右上角「系统打开」。",
                "• 看 PDF 文档与字体（.ttf / .otf）：PDF 支持翻页和输入页码跳页；字体可直接预览不同字号的中英文效果。",
                "• 编辑数据库（.db / .sqlite）：点开能浏览所有数据表，支持新增行、修改单元格、删除行，以及直接输入并执行自定义 SQL 语句。",
                "• 多格式压缩包与分卷打包：除 ZIP / JAR / APKS 外，现已支持 7Z、TAR、TAR.GZ/TGZ、TAR.BZ2、TAR.XZ、TAR.ZST、GZ/BZ2/XZ/ZST 以及 .001 分卷压缩与解压；长按文件选「压缩打包...」即可挑选格式和分卷大小。"
            )
        ),
        GuideSection(
            category = "第五步：修改安装包（APK）傻瓜式步骤",
            title = "8. 怎么改软件文字、打包签名、做多开共存",
            summary = "不用懂编程也能改软件名称、文字和共存分身。",
            imageAsset = "guide/guide_sec8.png",
            imageCaption = "APK 内部浏览、ARSC/XML 编辑与签名指引（点击放大）",
            steps = listOf(
                "1）查看安装包信息：随便点一下一个 .apk 文件，就会弹出卡片，显示软件名、包名、版本号和风险提示，还可以直接点「安装」或「浏览」。",
                "2）怎么修改软件里的文字：点开一个 APK 选「浏览」，找到并点开「resources.arsc」，选第一个「Arsc 编辑器++」，在顶部搜索框搜你想改的字（比如软件名字），点进去改成新文字并保存。",
                "3）怎么修改软件权限或配置文件：在 APK 里点开「AndroidManifest.xml」选「反编译/编辑」，用放大镜搜关键词改完保存即可。",
                "4）怎么给修改后的安装包签名：改完保存会自动重新打包并签名；如果你自己单独做了未签名的 APK，长按该文件选「签名」就能一键签名安装。",
                "5）怎么把分包（APKS / XAPK / APKM）转成普通安装包：点击或长按该文件，选择「转单个 APK」，稍等几秒就会生成可直接安装的单个 .apk 文件。"
            )
        ),
        GuideSection(
            category = "第六步：代码编辑器、对比与出错排查",
            title = "9. 写代码、对比两个文件差异、遇到闪退怎么办",
            summary = "内置编辑器、十六进制查看、文件对比和日志记录。",
                        imageCaption = "代码编辑、文件对比与崩溃日志导出指引（点击放大）",
            steps = listOf(
                "• 编辑文本/代码：点击 .txt / .json / .xml / .kt / .java / .smali 等文件会直接进入编辑器，支持行号、自动换行、查找替换、撤销/重做和底部快捷符号栏。",
                "• 对比两个文件有哪里不一样：把旧文件放左栏、新文件放右栏，长按其中一个选「文件对比」，软件会自动标出两边不一样的地方。",
                "• 遇到闪退或异常怎么办：进入「设置 -> 运行日志 / 崩溃日志」，里面记录了每次操作的报错原因，可以一键复制发给开发者排查。"
            )
        ),
        GuideSection(
            category = "第七步：批量效率工具与新功能速查",
            title = "10. 批量重命名、文件夹同步、文本逐字合并与 APK 输出位置",
            summary = "不用写命令，点几下就能批量改名、同步两个文件夹、合并文本差异。",
                        imageCaption = "批量重命名、文件夹同步与 APK 输出目录指引（点击放大）",
            steps = listOf(
                "0）多选、连选与批量删除：在任意文件上「左右横滑」或长按选「多选...」（也可点右上角三个点 ->「多选模式」），即可进入多选模式；点击单选、再次横滑切换，长按另一项还能「连选」中间全部文件。底部工具栏支持一键「全选 / 反选 / 复制 / 移动 / 压缩 / 改名 / 删除 / 退出」。",
                "1）批量重命名：长按任意文件选「批量重命名...」（或点右上角三个点 ->「批量重命名...」）。支持普通替换、正则表达式（支持 $1 分组）、命名模板（如 {name}_{n:3}.{ext}、{date}）以及全大写/全小写转换。下面会实时预览改完的名字，有重名冲突会变红提醒，确认无误再点「执行重命名」。",
                "2）文件夹对比与同步：左边窗口打开目录 A、右边窗口打开目录 B，点右上角「三个点 -> 文件夹对比与同步」。软件会自动扫描并标出「仅左侧、仅右侧、左侧较新、右侧较新、大小不同」，然后可选择「双向增量同步」、「左 → 右增量」、「左 → 右镜像（删右侧多余）」或「右 → 左镜像」一键完成。",
                "3）文本逐字对比与合并：左栏放旧文件、右栏放新文件，长按其中一个选「打开方式 -> 对比结果」，左右两栏会同步对齐并高亮具体改动的字符；点击顶部「仅看差异」可只看修改行，点击任意差异行可直接选「左 → 右」或「右 → 左」合并，最后点右上角「保存」。",
                "4）改完的 APK 在哪里：所有去除签名校验、改包名、多开共存、批量替换等生成的安装包，都会直接保存在原 APK 所在的当前文件夹里，名字带有对应后缀，刷新一下就能看到。"
            )
        ),
        GuideSection(
            category = "第八步：进阶逆向分析（多引擎反编译 / DEX↔JAR / SO / Smali 导航）",
            title = "11. 多引擎 Java 反编译、DEX 与 JAR 互转、SO/ELF 与 Smali 跳转",
            summary = "一个反编译引擎看不顺眼随时换另外三个；DEX/JAR 一键互转；SO 底层库和 Smali 跳转全部内置。",
                        imageCaption = "四引擎反编译、DEX↔JAR 与 SO/Smali 导航指引（点击放大）",
            steps = listOf(
                "1）四引擎 Java 反编译（JADX / CFR / Vineflower / Procyon）：在 APK 里打开任意 .dex -> 点开一个类 -> 点右上角「切到 Java」，再点右上角「三个点 -> 反编译引擎」就能自由切换 JADX、CFR、Vineflower 或 Procyon；直接点开本地 .class 或 .jar 里的 .class 文件也能用 CFR / Vineflower / Procyon 查看 Java 源码。",
                "2）DEX 与 JAR 互转：在 APK 里点 classes.dex 选「DEX 转 JAR」，或直接点本地的 .dex 文件选「DEX 转 JAR」，会在原文件同一文件夹里生成同名的 .jar 文件；反过来，长按 .jar 或 .class 文件 ->「打开方式 -> Jar 功能 / Class 功能 -> 转 DEX」，就能在当前文件夹生成 .dex 文件。",
                "3）SO / ELF 底层库分析：直接点击本地的 .so 文件，或者进入 APK 的 lib 目录点击里面的 .so，会自动打开 SO/ELF 分析器，顶部 5 个标签页分别查看「概览与依赖库、节区表、符号表、字符串、.text 基础反汇编」，还支持关键词搜索和一键转到十六进制查看。",
                "4）Smali 大纲、跳转定义与查找引用：在 Smali 代码页面点右上角「三个点」，选「类结构大纲」可一键跳到任意 .field 或 .method；把光标停在某行调用指令或标签上点「跳转定义」，同类的标签/方法/字段会直接跳到定义行，跨类引用会自动跳到 APK 里对应的类；点「查找引用」可列出当前类内所有调用位置。"
            )
        ),
        GuideSection(
            category = "第九步：悬浮记录器、终端与脚本插件",
            title = "12. 悬浮 Activity 记录器、交互式终端与脚本运行器",
            summary = "不用连电脑，手机上就能看当前界面类名、敲 Shell 命令、跑自定义脚本。",
            imageAsset = "guide/guide_sec12.png",
            imageCaption = "悬浮 Activity 记录器、终端与脚本运行器指引（点击放大）",
            steps = listOf(
                "1）悬浮 Activity 记录器：打开左侧边栏 -> 点「悬浮 Activity 记录器」，首次使用按提示开启「显示在其他应用上层」悬浮窗权限。开启后屏幕上方会出现可拖动的小浮窗，实时显示当前打开的软件包名和 Activity 类名（配合 Root 或 Shizuku 使用），点「复制」或「历史」可查看最近 20 条切换记录，再点一次侧边栏按钮或点浮窗「✕」即可关闭。",
                "2）交互式终端：打开左侧边栏 -> 点「交互式终端」，会自动进入你当前窗口所在的文件夹。底部支持历史命令「↑ / ↓」和常用快捷按钮（ls -la、pwd、id、df -h、clear、Ctrl+C），点顶部绿色「sh」可切换为 Root（su）模式。",
                "3）脚本 / 插件运行器：打开左侧边栏 -> 点「脚本 / 插件运行器」，内置设备信息、查找大文件、筛选包名、网络 Ping 等常用脚本，也可以点右上角「+ 新建」写自己的 .sh 脚本，或者在文件列表长按任意 .sh 文件 ->「打开方式 -> Linux 脚本 -> 运行脚本」，勾选「以 Root 权限运行」即可流式查看输出日志。"
            )
        ),
        GuideSection(
            category = "第十步：精确定位、加强去签、安全锁与静默装卸",
            title = "13. 精确定位高亮、加强版去签名校验、应用锁防误删与批量静默装卸",
            summary = "定位直达具体文件并高亮；去签名校验支持多模式绕过；重要文件防误删、多选 APK 静默装卸一步到位。",
                        imageCaption = "v4.4.0 精确定位、去签名校验、应用锁与静默装卸指引（点击放大）",
            steps = listOf(
                "1）精确定位到具体文件：从系统分享选「定位所在位置」、从「已安装应用」点「定位到安装包所在目录」、或搜索结果点跳转，软件会自动打开所在文件夹、滚动到该文件所在位置并用金黄色高亮标出。",
                "2）加强版去签名校验：点开 APK ->「功能」->「去除签名校验」，支持 PMS Hook + 原包回填过签 + 强力校验方法绕过；点「扫描」后可点「复制结果」一键复制全部签名校验引用位置；成品直接输出到原 APK 所在文件夹。",
                "3）应用锁与防误删保护：在「设置 -> 安全与防误删」中可设置 4~8 位数字 PIN 应用锁；在文件列表长按任意文件或文件夹选「防误删保护」，删除时会自动拦截并提示（也可在设置里集中管理受保护项）。",
                "4）Root / Shizuku 批量静默安装与卸载：在文件列表长按多选多个 .apk 文件后点底部「安装」即可静默批量安装；进入「已安装应用」长按多选后点右下角红色「卸」按钮即可批量静默卸载。"
            )
        ),
        GuideSection(
            category = "第十一步：跨平台逆向分析与效率优化 (v4.6.3)",
            title = "14. 逆向分析套件、统一解压/重命名/删除弹窗、连选与系统建议打开",
            summary = "从左上角侧边栏「逆向分析套件」或「打开方式 -> 内置 -> 逆向分析」即可调用全部 9 项离线分析工具；文件操作全面精简合并。",
            steps = listOf(
                "0）☁️ 首页「☁️ 云拆」傻瓜式入口 + 内置通用模板：不用记任何复杂步骤！点右上角「三个点 -> ☁️ 云端一键拆包」或打开左侧边栏点「☁️ 云端一键拆包」，就能直接看到全部云端功能。第一次用只需点「一键绑定 GitHub 令牌」，软件会自动建好仓库并自动把软件内置的「通用拆包模板」放进去（不需要你另外找配置文件，如果想手动传给别人，也可以在弹窗或设置里点「导出内置通用模板」另存一份 .zip）。绑好后点「选择当前目录的 APK 立即上传拆包」，拆完会自动记在「☁️ 云端下载区」里，里面把「1完整全量包」和「2AI专用精简包」分开列好，顶部还能自由挑选保存路径（当前目录 / 另一窗口 / Download），想下哪个就点哪个单独下载，也可以随时删除。",
                "1）一键导出反编译工程：点开 APK -> 点「功能」->「逆向分析」->「导出反编译工程」，即可将整个 APK 一次性反编译打包成单个 .zip 压缩包（不留多余文件夹），内含源码、明文 XML、META-INF 签名文件与证书指纹、以及 H5/Flutter/RN/Unity 等多语言 assets 与 .so 清单，直接丢给 AI 分析。",
                "2）统一解压弹窗：长按压缩包 -> 点「解压...」，在一个弹窗里自由选择解压到当前目录/文件夹/另一窗口，并可勾选「解压后删除源文件」。",
                "3）删除防占内存：删除单文件或批量删除时，默认直接永久删除不占内存；如需备份可手动勾选「移入回收站」。",
                "4）连选与系统建议：多选栏新增「连选」按钮（点起点再点终点选中区间）；「打开方式」新增「系统建议」标签页，直接调用本机已安装 App 打开。"
            )
        ),
        GuideSection(
            category = "第十二步：小白也能懂的实战流程与工具百科",
            title = "15. 拿到一个 APK 安装包后，怎么一步步分析？（傻瓜流程）",
            imageAsset = "guide/guide_sec14.png",
            imageCaption = "导出反编译工程 + 最小化到顶部任务区（点击放大）",
            summary = "不用懂专业术语，按下面 4 步点就行，从看基本情况到把源码导出来丢给 AI 全包圆。",
            steps = listOf(
                "第 1 步（先看基本信息）：在文件列表里直接点一下那个 .apk，弹窗里就能看到包名、版本号、最低安卓版本，以及「加固状态」是不是显示“未检测到加固”。",
                "第 2 步（一眼看清有没有加壳）：在刚才的弹窗点「功能」->「逆向分析」->「查壳与能力识别」，直接翻到报告最底下一行看「📌 一句话结论：已加壳 / 未加壳」就行，不用管上面复杂的专业数字！软件内置了 360、腾讯乐固、梆梆、爱加密、百度、网易易盾、阿里等 25 种以上常见壳识别；想找隐藏网址或暗门文字就点「混淆 / Base64 字符串提取」。",
                "第 3 步（直接进里面翻文件）：点 APK 弹窗里的「查看」，就能像打开文件夹一样看到里面的 AndroidManifest.xml（权限与页面清单）、classes.dex（Java 代码）和 res/（图片与界面文字），点任意文件都能直接反编译看。",
                "第 4 步（一键导出全套源码丢给 AI）：不想一个个翻，点 APK 弹窗「功能」->「逆向分析」->「导出反编译工程」，选好导出路径点开始；如果软件太大嫌等得久，点「最小化到任务区」就可以切回主界面干别的，顶部「任务区」会显示百分比进度，导完点一下就能定位到生成的 .zip 压缩包，直接发给 AI 分析。"
            )
        ),
        GuideSection(
            category = "第十二步：小白也能懂的实战流程与工具百科",
            title = "16. 每个高阶按钮到底是干嘛的？（大白话词典）",
            summary = "把界面上那些听着像天书的按钮翻成大白话，告诉你它干啥用、什么时候才需要点。",
            steps = listOf(
                "• 导出反编译工程：把安装包直接打包成单个 .zip（含 Java 源码、签名证书与多语言资源清单），不留多余文件夹，最常用。",
                "• 去除签名校验：自己改完打包后如果装上去闪退、提示“安装包已损坏”，就用它绕过软件自身的防篡改检查。",
                "• 注入日志记录 / 悬浮 Activity 记录器：想看一个软件运行到哪一步、正在打开哪个界面或后台在干嘛时用。",
                "• 注入文件提供器：让外部软件能顺利读取本软件内部文件时才用，平时浏览文件不需要点。",
                "• 查壳 / 加密疑似度：看文件有没有加密保护。普通 .apk 看到 7.x 只是因为它是压缩包，属于正常现象，重点看下面有没有列出具体加固名字。",
                "• PE / Mach-O / WASM、Python 解包、Unity 元数据：分别对应电脑软件（.exe/.dll）、苹果程序、网页程序、Python 脚本和 Unity 游戏包，平常分析普通安卓软件用不到。"
            )
        )
    )

    private lateinit var listContainer: LinearLayout
    private lateinit var countTv: TextView
    private var isDark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isDark = ThemeHelper.isDarkMode(this)
        val d = resources.displayMetrics.density

        val bgPage = Color.parseColor(if (isDark) "#121418" else "#F5F6F8")
        val bgTopBar = Color.parseColor(if (isDark) "#1B1F26" else "#2B3440")
        val bgSearchBar = Color.parseColor(if (isDark) "#1A1D24" else "#FFFFFF")
        val bgInput = Color.parseColor(if (isDark) "#262B34" else "#F1F3F5")
        val fgInput = Color.parseColor(if (isDark) "#E6E9EF" else "#212121")
        val hintInput = Color.parseColor(if (isDark) "#8A94A6" else "#757575")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgPage)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar (matches main app dark slate header)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgTopBar)
            setPadding((8 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((10 * d).toInt(), (4 * d).toInt(), (14 * d).toInt(), (4 * d).toInt())
            setOnClickListener { finish() }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "新手教程与使用帮助"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        countTv = TextView(this).apply {
            text = "大白话图文指南 · 共 ${sections.size} 个操作步骤"
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
        titleCol.addView(countTv)
        topBar.addView(btnBack)
        topBar.addView(titleCol)
        root.addView(topBar)

        // Search box
        val searchBoxWrap = LinearLayout(this).apply {
            setBackgroundColor(bgSearchBar)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        }
        val searchInput = EditText(this).apply {
            hint = "想查什么直接搜（比如：交换、视频、根目录、回收站、改字）"
            textSize = 13.5f
            setTextColor(fgInput)
            setHintTextColor(hintInput)
            setSingleLine(true)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                setColor(bgInput)
                cornerRadius = 8 * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        searchBoxWrap.addView(searchInput)
        root.addView(searchBoxWrap)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (24 * d).toInt())
        }
        scroll.addView(listContainer)
        root.addView(scroll)
        setContentView(root)

        renderSections("")

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                renderSections(s?.toString().orEmpty())
            }
        })
    }

    private fun renderSections(query: String) {
        val d = resources.displayMetrics.density
        listContainer.removeAllViews()
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = if (q.isEmpty()) sections else sections.filter { sec ->
            sec.category.lowercase(Locale.ROOT).contains(q) ||
                sec.title.lowercase(Locale.ROOT).contains(q) ||
                sec.summary.lowercase(Locale.ROOT).contains(q) ||
                sec.steps.any { it.lowercase(Locale.ROOT).contains(q) }
        }
        countTv.text = if (q.isEmpty()) "大白话图文指南 · 共 ${sections.size} 个功能讲解" else "找到 ${filtered.size} 条相关帮助"

        val catColor = Color.parseColor(if (isDark) "#64B5F6" else "#1976D2")
        val cardBg = Color.parseColor(if (isDark) "#1E222A" else "#FFFFFF")
        val cardStroke = Color.parseColor(if (isDark) "#2E3440" else "#E5E7EB")
        val titleColor = Color.parseColor(if (isDark) "#F1F5F9" else "#212121")
        val summaryColor = Color.parseColor(if (isDark) "#94A3B8" else "#546E7A")
        val dividerColor = Color.parseColor(if (isDark) "#2E3440" else "#F0F0F0")
        val stepColor = Color.parseColor(if (isDark) "#CBD5E1" else "#37474F")
        val captionBg = Color.parseColor(if (isDark) "#262B34" else "#F8FAFC")

        if (filtered.isEmpty()) {
            listContainer.addView(TextView(this).apply {
                text = "没有找到“$query”相关的教程，换个词试试看。"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(summaryColor)
                setPadding(0, (40 * d).toInt(), 0, 0)
            })
            return
        }

        var lastCategory = ""
        for (sec in filtered) {
            if (sec.category != lastCategory) {
                lastCategory = sec.category
                listContainer.addView(TextView(this).apply {
                    text = sec.category
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(catColor)
                    setPadding((4 * d).toInt(), (10 * d).toInt(), 0, (6 * d).toInt())
                })
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(cardBg)
                    cornerRadius = 10 * d
                    setStroke((1 * d).toInt(), cardStroke)
                }
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * d).toInt()
                }
            }

            card.addView(TextView(this).apply {
                text = sec.title
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(titleColor)
            })

            card.addView(TextView(this).apply {
                text = sec.summary
                textSize = 13f
                setTextColor(summaryColor)
                setPadding(0, (4 * d).toInt(), 0, (8 * d).toInt())
            })

            card.addView(View(this).apply {
                setBackgroundColor(dividerColor)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                    bottomMargin = (8 * d).toInt()
                }
            })

            if (sec.imageAsset != null) {
                val bmp = runCatching {
                    assets.open(sec.imageAsset).use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp != null) {
                    val imgWrap = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        background = GradientDrawable().apply {
                            setColor(captionBg)
                            cornerRadius = 8 * d
                            setStroke((1 * d).toInt(), cardStroke)
                        }
                        setPadding((8 * d).toInt(), (8 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (10 * d).toInt()
                        }
                        setOnClickListener {
                            showZoomImageDialog(sec.imageAsset, sec.title)
                        }
                    }
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        adjustViewBounds = true
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            (220 * d).toInt()
                        )
                    }
                    imgWrap.addView(iv)
                    if (!sec.imageCaption.isNullOrBlank()) {
                        imgWrap.addView(TextView(this).apply {
                            text = sec.imageCaption
                            textSize = 11.5f
                            setTextColor(catColor)
                            gravity = Gravity.CENTER
                            setPadding(0, (5 * d).toInt(), 0, 0)
                        })
                    }
                    card.addView(imgWrap)
                }
            }

            sec.steps.forEach { step ->
                card.addView(TextView(this).apply {
                    text = step
                    textSize = 13.5f
                    setLineSpacing(0f, 1.3f)
                    setTextColor(stepColor)
                    setPadding(0, 0, 0, (6 * d).toInt())
                })
            }

            listContainer.addView(card)
        }
    }

    private fun showZoomImageDialog(assetPath: String, title: String) {
        val bmp = runCatching {
            assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return
        val d = resources.displayMetrics.density
        val dlg = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE111317"))
            setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(TextView(this).apply {
            text = "关闭 ✕"
            textSize = 14f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setOnClickListener { dlg.dismiss() }
        })
        box.addView(top)
        box.addView(ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setOnClickListener { dlg.dismiss() }
        })
        dlg.setContentView(box)
        dlg.show()
    }
}
