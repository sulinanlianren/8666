/**
 * ============================================================================
 * SDNative v4.5 —— SD管理器 (com.shadiao.manager) 自研 C++20 原生核心引擎
 * 编译产物：libsdnative.so (arm64-v8a / armeabi-v7a / x86_64)
 *
 * 开源说明：
 *   本文件为 SD管理器 原创原生加速引擎，仅使用 Android NDK 标准 C++20、
 *   Linux/POSIX 系统调用与系统内置 zlib (-lz)，无任何第三方闭源库依赖。
 *
 * 核心模块清单：
 *   1. 文件系统加速：opendir/readdir/lstat 极速目录遍历、递归删除、目录体积统计
 *   2. 零拷贝 I/O：Linux sendfile 内核态文件复制、mmap 顺序预读搜索
 *   3. 逆向分析加速：mmap 大文件全量二进制字节对比、AArch64/ARM32 原生指令反汇编
 *   4. 压缩包引擎（v2.1）：mmap 零拷贝 ZIP/APK 中央目录 (Central Directory) 解析
 *   5. 局部免重压改包引擎（v3.0 新增）：未修改条目零解压直接原始字节拷贝，仅压缩替换/新增条目，
 *      并自动为 .so (4096B) 与 resources.arsc (4B) 重算 Android 0xD935 对齐扩展字段
 * ============================================================================
 */

#include <jni.h>
#include <string>
#include <vector>
#include <unordered_map>
#include <unordered_set>
#include <algorithm>
#include <cstdint>
#include <cctype>
#include <dirent.h>
#include <sys/stat.h>
#include <sys/xattr.h>
#include <sys/mman.h>
#include <sys/sendfile.h>
#include <fcntl.h>
#include <unistd.h>
#include <cstring>
#include <cstdio>
#include <zlib.h>

// 读取小端序 16/32/64 位整数（用于解析 ELF 与 ZIP 二进制结构）
static inline uint16_t readU16LE(const uint8_t* p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static inline uint32_t readU32LE(const uint8_t* p) {
    return (uint32_t)p[0] |
           ((uint32_t)p[1] << 8) |
           ((uint32_t)p[2] << 16) |
           ((uint32_t)p[3] << 24);
}

static inline uint64_t readU64LE(const uint8_t* p) {
    return (uint64_t)readU32LE(p) | ((uint64_t)readU32LE(p + 4) << 32);
}

static inline void writeU16LE(uint8_t* p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
}

static inline void writeU32LE(uint8_t* p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
    p[2] = (uint8_t)((v >> 16) & 0xFF);
    p[3] = (uint8_t)((v >> 24) & 0xFF);
}

// 校验字符串是否为合法且不含 4 字节代理项的 UTF-8（确保 JNI NewStringUTF 绝对安全）
static bool isValidJniUtf8(const char* s, size_t len) {
    size_t i = 0;
    while (i < len) {
        uint8_t c = (uint8_t)s[i];
        if (c == 0) return false;
        if (c < 0x80) {
            i++;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= len || ((uint8_t)s[i + 1] & 0xC0) != 0x80) return false;
            i += 2;
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= len || ((uint8_t)s[i + 1] & 0xC0) != 0x80 || ((uint8_t)s[i + 2] & 0xC0) != 0x80) return false;
            i += 3;
        } else {
            return false;
        }
    }
    return true;
}

// 递归删除文件或目录（直接调用 POSIX unlink / rmdir，避免 Java File 对象开销）
static bool deleteRecursiveNative(const std::string& path) {
    struct stat st{};
    if (lstat(path.c_str(), &st) != 0) return false;
    if (!S_ISDIR(st.st_mode)) {
        return unlink(path.c_str()) == 0;
    }
    DIR* dir = opendir(path.c_str());
    if (!dir) return false;
    struct dirent* ent;
    while ((ent = readdir(dir)) != nullptr) {
        if (strcmp(ent->d_name, ".") == 0 || strcmp(ent->d_name, "..") == 0) continue;
        std::string child = path + "/" + ent->d_name;
        deleteRecursiveNative(child);
    }
    closedir(dir);
    return rmdir(path.c_str()) == 0;
}

// 递归统计目录内的子目录数、文件数与总字节数
static void countStatsNative(const std::string& path, jlong& dirs, jlong& files, jlong& bytes) {
    struct stat st{};
    if (lstat(path.c_str(), &st) != 0) return;
    if (!S_ISDIR(st.st_mode)) {
        files++;
        bytes += (jlong)st.st_size;
        return;
    }
    DIR* dir = opendir(path.c_str());
    if (!dir) return;
    struct dirent* ent;
    while ((ent = readdir(dir)) != nullptr) {
        if (strcmp(ent->d_name, ".") == 0 || strcmp(ent->d_name, "..") == 0) continue;
        std::string child = path + "/" + ent->d_name;
        struct stat cst{};
        if (lstat(child.c_str(), &cst) == 0) {
            if (S_ISDIR(cst.st_mode)) {
                dirs++;
                countStatsNative(child, dirs, files, bytes);
            } else {
                files++;
                bytes += (jlong)cst.st_size;
            }
        }
    }
    closedir(dir);
}

// [SDNative v4.5 增强] AArch64 (ARM64) 完整常用指令 + 浮点/SIMD 解码器
static std::string decodeAArch64Native(uint32_t insn, uint64_t vaddr) {
    char buf[112];
    if (insn == 0xD503201FU) return "NOP";
    if (insn == 0xD503203FU) return "YIELD";
    if (insn == 0xD503205FU) return "WFE";
    if (insn == 0xD503207FU) return "WFI";
    if (insn == 0xD503209FU) return "SEV";
    if (insn == 0xD65F03C0U) return "RET";

    // RET Xn / BR Xn / BLR Xn
    if ((insn & 0xFFFFFC1FU) == 0xD65F0000U) {
        snprintf(buf, sizeof(buf), "RET X%u", (insn >> 5) & 0x1FU);
        return buf;
    }
    if ((insn & 0xFFFFFC1FU) == 0xD61F0000U) {
        snprintf(buf, sizeof(buf), "BR X%u", (insn >> 5) & 0x1FU);
        return buf;
    }
    if ((insn & 0xFFFFFC1FU) == 0xD63F0000U) {
        snprintf(buf, sizeof(buf), "BLR X%u", (insn >> 5) & 0x1FU);
        return buf;
    }

    // SVC / BRK / HLT
    if ((insn & 0xFFE0001FU) == 0xD4000001U) {
        snprintf(buf, sizeof(buf), "SVC #0x%x", (insn >> 5) & 0xFFFFU);
        return buf;
    }
    if ((insn & 0xFFE0001FU) == 0xD4200000U) {
        snprintf(buf, sizeof(buf), "BRK #0x%x", (insn >> 5) & 0xFFFFU);
        return buf;
    }
    if ((insn & 0xFFE0001FU) == 0xD4400000U) {
        snprintf(buf, sizeof(buf), "HLT #0x%x", (insn >> 5) & 0xFFFFU);
        return buf;
    }

    // B / BL
    if ((insn & 0xFC000000U) == 0x94000000U || (insn & 0xFC000000U) == 0x14000000U) {
        bool isLink = (insn >> 31) != 0;
        int32_t imm26 = (int32_t)(insn & 0x03FFFFFFU);
        if (imm26 & 0x02000000) imm26 |= ~0x03FFFFFF;
        uint64_t target = vaddr + (int64_t)imm26 * 4;
        snprintf(buf, sizeof(buf), "%s 0x%llx", isLink ? "BL" : "B", (unsigned long long)target);
        return buf;
    }

    // B.cond
    if ((insn & 0xFF000010U) == 0x54000000U) {
        static const char* conds[16] = {
            "EQ","NE","CS","CC","MI","PL","VS","VC",
            "HI","LS","GE","LT","GT","LE","AL","NV"
        };
        uint32_t cond = insn & 0xFU;
        int32_t imm19 = (int32_t)((insn >> 5) & 0x7FFFFU);
        if (imm19 & 0x40000) imm19 |= ~0x7FFFF;
        uint64_t target = vaddr + (int64_t)imm19 * 4;
        snprintf(buf, sizeof(buf), "B.%s 0x%llx", conds[cond], (unsigned long long)target);
        return buf;
    }

    // CBZ / CBNZ
    if ((insn & 0x7E000000U) == 0x34000000U) {
        bool is64 = (insn >> 31) != 0;
        bool isNz = ((insn >> 24) & 1U) != 0;
        uint32_t rt = insn & 0x1FU;
        int32_t imm19 = (int32_t)((insn >> 5) & 0x7FFFFU);
        if (imm19 & 0x40000) imm19 |= ~0x7FFFF;
        uint64_t target = vaddr + (int64_t)imm19 * 4;
        snprintf(buf, sizeof(buf), "%s %c%u, 0x%llx",
                 isNz ? "CBNZ" : "CBZ", is64 ? 'X' : 'W', rt, (unsigned long long)target);
        return buf;
    }

    // TBZ / TBNZ
    if ((insn & 0x7E000000U) == 0x36000000U) {
        bool isNz = ((insn >> 24) & 1U) != 0;
        uint32_t bit = ((insn >> 31) << 5) | ((insn >> 19) & 0x1FU);
        uint32_t rt = insn & 0x1FU;
        int32_t imm14 = (int32_t)((insn >> 5) & 0x3FFFU);
        if (imm14 & 0x2000) imm14 |= ~0x3FFF;
        uint64_t target = vaddr + (int64_t)imm14 * 4;
        snprintf(buf, sizeof(buf), "%s X%u, #%u, 0x%llx",
                 isNz ? "TBNZ" : "TBZ", rt, bit, (unsigned long long)target);
        return buf;
    }

    // ADR / ADRP
    if ((insn & 0x1F000000U) == 0x10000000U) {
        bool isPage = (insn >> 31) != 0;
        uint32_t rd = insn & 0x1FU;
        int64_t immhi = (int32_t)((insn >> 5) & 0x7FFFFU);
        if (immhi & 0x40000) immhi |= ~0x7FFFFLL;
        int64_t immlo = (insn >> 29) & 3U;
        int64_t imm = (immhi << 2) | immlo;
        uint64_t target = isPage ? ((vaddr & ~0xFFFULL) + (imm << 12)) : (vaddr + imm);
        snprintf(buf, sizeof(buf), "%s X%u, 0x%llx", isPage ? "ADRP" : "ADR", rd, (unsigned long long)target);
        return buf;
    }

    // MOVZ / MOVN / MOVK
    if ((insn & 0x1F800000U) == 0x12800000U) {
        bool is64 = (insn >> 31) != 0;
        uint32_t opc = (insn >> 29) & 3U;
        uint32_t rd = insn & 0x1FU;
        uint32_t imm16 = (insn >> 5) & 0xFFFFU;
        uint32_t hw = (insn >> 21) & 3U;
        const char* op = (opc == 0) ? "MOVN" : ((opc == 2) ? (hw == 0 ? "MOV" : "MOVZ") : "MOVK");
        if (hw == 0) {
            snprintf(buf, sizeof(buf), "%s %c%u, #0x%x", op, is64 ? 'X' : 'W', rd, imm16);
        } else {
            snprintf(buf, sizeof(buf), "%s %c%u, #0x%x, LSL #%u", op, is64 ? 'X' : 'W', rd, imm16, hw * 16);
        }
        return buf;
    }

    // ADD / ADDS / SUB / SUBS (Immediate)
    if ((insn & 0x1F000000U) == 0x11000000U) {
        bool is64 = (insn >> 31) != 0;
        bool isSub = ((insn >> 30) & 1U) != 0;
        bool setFlags = ((insn >> 29) & 1U) != 0;
        uint32_t rd = insn & 0x1FU;
        uint32_t rn = (insn >> 5) & 0x1FU;
        uint32_t imm12 = (insn >> 10) & 0xFFFU;
        uint32_t sh = ((insn >> 22) & 1U) ? 12 : 0;
        char rc = is64 ? 'X' : 'W';
        if (setFlags && rd == 31) {
            snprintf(buf, sizeof(buf), "%s %c%u, #0x%x%s",
                     isSub ? "CMP" : "CMN", rc, rn, imm12, sh ? ", LSL #12" : "");
        } else if (!isSub && !setFlags && imm12 == 0 && (rd == 31 || rn == 31)) {
            snprintf(buf, sizeof(buf), "MOV %c%s, %c%s",
                     rc, rd == 31 ? "SP" : std::to_string(rd).c_str(),
                     rc, rn == 31 ? "SP" : std::to_string(rn).c_str());
        } else {
            const char* op = isSub ? (setFlags ? "SUBS" : "SUB") : (setFlags ? "ADDS" : "ADD");
            snprintf(buf, sizeof(buf), "%s %c%u, %c%u, #0x%x%s",
                     op, rc, rd, rc, rn, imm12, sh ? ", LSL #12" : "");
        }
        return buf;
    }

    // ADD / ADDS / SUB / SUBS (Shifted Register)
    if ((insn & 0x1F200000U) == 0x0B000000U) {
        bool is64 = (insn >> 31) != 0;
        bool isSub = ((insn >> 30) & 1U) != 0;
        bool setFlags = ((insn >> 29) & 1U) != 0;
        uint32_t rd = insn & 0x1FU;
        uint32_t rn = (insn >> 5) & 0x1FU;
        uint32_t rm = (insn >> 16) & 0x1FU;
        char rc = is64 ? 'X' : 'W';
        if (setFlags && rd == 31) {
            snprintf(buf, sizeof(buf), "%s %c%u, %c%u", isSub ? "CMP" : "CMN", rc, rn, rc, rm);
        } else {
            const char* op = isSub ? (setFlags ? "SUBS" : "SUB") : (setFlags ? "ADDS" : "ADD");
            snprintf(buf, sizeof(buf), "%s %c%u, %c%u, %c%u", op, rc, rd, rc, rn, rc, rm);
        }
        return buf;
    }

    // Logical (Shifted Register): AND / ORR / MOV / EOR / ANDS / TST
    if ((insn & 0x1F000000U) == 0x0A000000U) {
        bool is64 = (insn >> 31) != 0;
        uint32_t opc = (insn >> 29) & 3U;
        bool N = ((insn >> 21) & 1U) != 0;
        uint32_t rd = insn & 0x1FU;
        uint32_t rn = (insn >> 5) & 0x1FU;
        uint32_t rm = (insn >> 16) & 0x1FU;
        uint32_t imm6 = (insn >> 10) & 0x3FU;
        char rc = is64 ? 'X' : 'W';
        if (opc == 1 && !N && rn == 31 && imm6 == 0) {
            snprintf(buf, sizeof(buf), "MOV %c%u, %c%u", rc, rd, rc, rm);
        } else if (opc == 3 && !N && rd == 31) {
            snprintf(buf, sizeof(buf), "TST %c%u, %c%u", rc, rn, rc, rm);
        } else {
            const char* ops[4] = { "AND", "ORR", "EOR", "ANDS" };
            snprintf(buf, sizeof(buf), "%s %c%u, %c%u, %c%u", ops[opc], rc, rd, rc, rn, rc, rm);
        }
        return buf;
    }

    // LDP / STP (64-bit / 32-bit GPR, 常见函数序言/尾声)
    if ((insn & 0x3E000000U) == 0x28000000U) {
        uint32_t opc = (insn >> 30) & 3U;
        bool isLoad = ((insn >> 22) & 1U) != 0;
        uint32_t mode = (insn >> 23) & 3U; // 1=post, 2=offset, 3=pre
        if ((opc == 0 || opc == 2) && (mode >= 1 && mode <= 3)) {
            bool is64 = (opc == 2);
            int32_t imm7 = (int32_t)((insn >> 15) & 0x7FU);
            if (imm7 & 0x40) imm7 |= ~0x7F;
            int32_t off = imm7 * (is64 ? 8 : 4);
            uint32_t rt = insn & 0x1FU;
            uint32_t rt2 = (insn >> 10) & 0x1FU;
            uint32_t rn = (insn >> 5) & 0x1FU;
            char rc = is64 ? 'X' : 'W';
            char rnBuf[8];
            if (rn == 31) snprintf(rnBuf, sizeof(rnBuf), "SP");
            else snprintf(rnBuf, sizeof(rnBuf), "X%u", rn);
            if (mode == 3) {
                snprintf(buf, sizeof(buf), "%s %c%u, %c%u, [%s, #%d]!", isLoad ? "LDP" : "STP", rc, rt, rc, rt2, rnBuf, off);
            } else if (mode == 1) {
                snprintf(buf, sizeof(buf), "%s %c%u, %c%u, [%s], #%d", isLoad ? "LDP" : "STP", rc, rt, rc, rt2, rnBuf, off);
            } else {
                snprintf(buf, sizeof(buf), "%s %c%u, %c%u, [%s, #%d]", isLoad ? "LDP" : "STP", rc, rt, rc, rt2, rnBuf, off);
            }
            return buf;
        }
    }

    // LDR / STR / LDRB / STRB / LDRH / STRH (Unsigned Immediate)
    if ((insn & 0x3B000000U) == 0x39000000U) {
        uint32_t size = (insn >> 30) & 3U;
        bool isV = ((insn >> 26) & 1U) != 0;
        uint32_t opc = (insn >> 22) & 3U;
        uint32_t rt = insn & 0x1FU;
        uint32_t rn = (insn >> 5) & 0x1FU;
        uint32_t imm12 = (insn >> 10) & 0xFFFU;
        char rnBuf[8];
        if (rn == 31) snprintf(rnBuf, sizeof(rnBuf), "SP");
        else snprintf(rnBuf, sizeof(rnBuf), "X%u", rn);
        if (!isV && (opc == 0 || opc == 1)) {
            uint32_t scale = 1U << size;
            const char* mn = (opc == 1)
                ? (size == 0 ? "LDRB" : (size == 1 ? "LDRH" : "LDR"))
                : (size == 0 ? "STRB" : (size == 1 ? "STRH" : "STR"));
            char rc = (size == 3) ? 'X' : 'W';
            snprintf(buf, sizeof(buf), "%s %c%u, [%s, #0x%x]", mn, rc, rt, rnBuf, imm12 * scale);
            return buf;
        } else if (isV && (opc == 0 || opc == 1)) {
            // SIMD/FP LDR/STR S/D/B/H
            static const char fpRegs[4] = { 'B', 'H', 'S', 'D' };
            uint32_t scale = 1U << size;
            snprintf(buf, sizeof(buf), "%s %c%u, [%s, #0x%x]",
                     opc == 1 ? "LDR" : "STR", fpRegs[size], rt, rnBuf, imm12 * scale);
            return buf;
        }
    }

    // AArch64 浮点运算 (FADD / FSUB / FMUL / FDIV / FCMP / FMOV)
    if ((insn & 0x5F200800U) == 0x1E200800U) {
        uint32_t ftype = (insn >> 22) & 3U;
        if (ftype == 0 || ftype == 1) {
            char fc = (ftype == 1) ? 'D' : 'S';
            uint32_t op = (insn >> 12) & 0xFU;
            uint32_t rd = insn & 0x1FU;
            uint32_t rn = (insn >> 5) & 0x1FU;
            uint32_t rm = (insn >> 16) & 0x1FU;
            const char* mn = nullptr;
            if (op == 2) mn = "FADD";
            else if (op == 3) mn = "FSUB";
            else if (op == 0) mn = "FMUL";
            else if (op == 1) mn = "FDIV";
            if (mn) {
                snprintf(buf, sizeof(buf), "%s %c%u, %c%u, %c%u", mn, fc, rd, fc, rn, fc, rm);
                return buf;
            }
        }
    }
    if ((insn & 0x5F203C1FU) == 0x1E202000U) {
        uint32_t ftype = (insn >> 22) & 3U;
        if (ftype == 0 || ftype == 1) {
            char fc = (ftype == 1) ? 'D' : 'S';
            snprintf(buf, sizeof(buf), "FCMP %c%u, %c%u", fc, (insn >> 5) & 0x1FU, fc, (insn >> 16) & 0x1FU);
            return buf;
        }
    }
    if ((insn & 0x5FFFFC00U) == 0x1E204000U) {
        uint32_t ftype = (insn >> 22) & 3U;
        if (ftype == 0 || ftype == 1) {
            char fc = (ftype == 1) ? 'D' : 'S';
            snprintf(buf, sizeof(buf), "FMOV %c%u, %c%u", fc, insn & 0x1FU, fc, (insn >> 5) & 0x1FU);
            return buf;
        }
    }

    snprintf(buf, sizeof(buf), ".word 0x%08X", insn);
    return buf;
}

// [SDNative v4.5 增强] ARM32 (ARMv7 + VFP 浮点) 常用指令解码器
static std::string decodeArm32Native(uint32_t insn, uint64_t vaddr) {
    char buf[112];
    if (insn == 0xE320F000U || insn == 0xE1A00000U) return "NOP";
    if (insn == 0xE12FFF1EU) return "BX LR";
    if ((insn & 0x0FFFFFF0U) == 0x012FFF10U) {
        snprintf(buf, sizeof(buf), "BX R%u", insn & 0xFU);
        return buf;
    }
    if ((insn & 0x0FFFFFF0U) == 0x012FFF30U) {
        snprintf(buf, sizeof(buf), "BLX R%u", insn & 0xFU);
        return buf;
    }
    if ((insn & 0x0F000000U) == 0x0F000000U) {
        snprintf(buf, sizeof(buf), "SVC #0x%x", insn & 0x00FFFFFFU);
        return buf;
    }
    if ((insn & 0x0F000000U) == 0x0B000000U || (insn & 0x0F000000U) == 0x0A000000U) {
        bool isLink = ((insn >> 24) & 1U) != 0;
        int32_t imm24 = (int32_t)(insn & 0x00FFFFFFU);
        if (imm24 & 0x00800000) imm24 |= ~0x00FFFFFF;
        uint64_t target = vaddr + 8 + (int64_t)imm24 * 4;
        snprintf(buf, sizeof(buf), "%s 0x%llx", isLink ? "BL" : "B", (unsigned long long)target);
        return buf;
    }
    // PUSH / POP (STMDB SP! / LDMIA SP!)
    if ((insn & 0x0FFF0000U) == 0x092D0000U) {
        snprintf(buf, sizeof(buf), "PUSH {mask=0x%04x}", insn & 0xFFFFU);
        return buf;
    }
    if ((insn & 0x0FFF0000U) == 0x08BD0000U) {
        snprintf(buf, sizeof(buf), "POP {mask=0x%04x}", insn & 0xFFFFU);
        return buf;
    }
    // MOV / MVN imm
    if ((insn & 0x0FEF0000U) == 0x03A00000U || (insn & 0x0FEF0000U) == 0x03E00000U) {
        bool isMvn = ((insn >> 21) & 0xFU) == 0xFU;
        uint32_t rd = (insn >> 12) & 0xFU;
        uint32_t rot = ((insn >> 8) & 0xFU) * 2U;
        uint32_t imm8 = insn & 0xFFU;
        uint32_t val = rot ? ((imm8 >> rot) | (imm8 << (32 - rot))) : imm8;
        snprintf(buf, sizeof(buf), "%s R%u, #0x%x", isMvn ? "MVN" : "MOV", rd, val);
        return buf;
    }
    // ADD / SUB / CMP imm
    if ((insn & 0x0FE00000U) == 0x02800000U || (insn & 0x0FE00000U) == 0x02400000U ||
        (insn & 0x0FF0F000U) == 0x03500000U) {
        uint32_t opc = (insn >> 21) & 0xFU;
        uint32_t rn = (insn >> 16) & 0xFU;
        uint32_t rd = (insn >> 12) & 0xFU;
        uint32_t rot = ((insn >> 8) & 0xFU) * 2U;
        uint32_t imm8 = insn & 0xFFU;
        uint32_t val = rot ? ((imm8 >> rot) | (imm8 << (32 - rot))) : imm8;
        if (opc == 10) {
            snprintf(buf, sizeof(buf), "CMP R%u, #0x%x", rn, val);
        } else {
            snprintf(buf, sizeof(buf), "%s R%u, R%u, #0x%x", opc == 2 ? "SUB" : "ADD", rd, rn, val);
        }
        return buf;
    }
    // LDR / STR imm
    if ((insn & 0x0E500000U) == 0x04100000U || (insn & 0x0E500000U) == 0x04000000U) {
        bool isLoad = ((insn >> 20) & 1U) != 0;
        bool isByte = ((insn >> 22) & 1U) != 0;
        bool isUp = ((insn >> 23) & 1U) != 0;
        uint32_t rn = (insn >> 16) & 0xFU;
        uint32_t rt = (insn >> 12) & 0xFU;
        uint32_t off = insn & 0xFFFU;
        snprintf(buf, sizeof(buf), "%s%s R%u, [R%u, #%s0x%x]",
                 isLoad ? "LDR" : "STR", isByte ? "B" : "", rt, rn, isUp ? "" : "-", off);
        return buf;
    }
    // VFP 浮点 VADD / VSUB / VMUL / VDIV (S/D)
    if ((insn & 0x0F300E50U) == 0x0E200A00U || (insn & 0x0F300E50U) == 0x0E300A00U ||
        (insn & 0x0F300E50U) == 0x0E800A00U) {
        bool isDouble = ((insn >> 8) & 1U) != 0;
        char fc = isDouble ? 'D' : 'S';
        uint32_t p2 = (insn >> 20) & 0xFU;
        uint32_t d = (insn >> 12) & 0xFU;
        uint32_t n = (insn >> 16) & 0xFU;
        uint32_t m = insn & 0xFU;
        const char* mn = (p2 == 3) ? (((insn >> 6) & 1U) ? "VSUB" : "VADD")
                       : (p2 == 2) ? "VMUL"
                       : (p2 == 8) ? "VDIV" : nullptr;
        if (mn) {
            snprintf(buf, sizeof(buf), "%s.%s %c%u, %c%u, %c%u", mn, isDouble ? "F64" : "F32", fc, d, fc, n, fc, m);
            return buf;
        }
    }
    snprintf(buf, sizeof(buf), ".word 0x%08X", insn);
    return buf;
}

// ============================================================================
// ZIP 写入辅助工具（用于 SDNative v4.5 局部免重压改包）
// ============================================================================
static bool writeAllBytes(int fd, const uint8_t* buf, size_t len) {
    size_t written = 0;
    while (written < len) {
        ssize_t n = write(fd, buf + written, len - written);
        if (n <= 0) return false;
        written += (size_t)n;
    }
    return true;
}

static bool endsWithIgnoreCase(const std::string& s, const char* suffix) {
    size_t sl = s.size();
    size_t sufl = strlen(suffix);
    if (sl < sufl) return false;
    for (size_t i = 0; i < sufl; ++i) {
        if (std::tolower((unsigned char)s[sl - sufl + i]) != std::tolower((unsigned char)suffix[i])) {
            return false;
        }
    }
    return true;
}

static bool isApkV1SignatureFile(const std::string& name) {
    if (name == "META-INF/MANIFEST.MF") return true;
    if (name.rfind("META-INF/", 0) != 0) return false;
    return endsWithIgnoreCase(name, ".sf") ||
           endsWithIgnoreCase(name, ".rsa") ||
           endsWithIgnoreCase(name, ".dsa") ||
           endsWithIgnoreCase(name, ".ec") ||
           name.rfind("META-INF/SIG-", 0) == 0;
}

static bool shouldStoreUncompressed(const std::string& name, uint16_t origMethod) {
    return name == "resources.arsc" ||
           endsWithIgnoreCase(name, ".so") ||
           endsWithIgnoreCase(name, ".apk") ||
           origMethod == 0;
}

static uint32_t alignmentForEntry(const std::string& name) {
    return endsWithIgnoreCase(name, ".so") ? 4096U : 4U;
}

// 计算 Android 0xD935 对齐扩展字段，保证未压缩条目数据区按 4 字节或 4096 字节对齐
static std::vector<uint8_t> buildAlignmentExtra(uint64_t dataOffsetWithoutExtra, uint32_t alignment) {
    uint32_t rem = (uint32_t)(dataOffsetWithoutExtra % alignment);
    uint32_t total = (rem == 0) ? 0U : (alignment - rem);
    if (total == 0U) return {};
    if (total < 4U) total += alignment;
    uint16_t payloadLen = (uint16_t)(total - 4U);
    std::vector<uint8_t> extra(total, 0);
    extra[0] = 0x35; // 0xD935 Android zipalign tag
    extra[1] = 0xD9;
    extra[2] = (uint8_t)(payloadLen & 0xFF);
    extra[3] = (uint8_t)((payloadLen >> 8) & 0xFF);
    return extra;
}

struct NewZipCdRecord {
    std::string name;
    uint16_t flags;
    uint16_t method;
    uint16_t dosTime;
    uint16_t dosDate;
    uint32_t crc32;
    uint32_t compSize;
    uint32_t uncompSize;
    uint32_t extAttr;
    uint32_t lfhOffset;
};

static bool writeNewEntryFromFile(
    int outFd,
    uint64_t& curOffset,
    const std::string& name,
    const std::string& filePath,
    uint16_t dosTime,
    uint16_t dosDate,
    uint16_t origMethod,
    std::vector<NewZipCdRecord>& outCd
) {
    int inFd = open(filePath.c_str(), O_RDONLY);
    if (inFd < 0) return false;
    struct stat st{};
    if (fstat(inFd, &st) != 0 || st.st_size < 0 || (uint64_t)st.st_size >= 0xFFFFFFFFULL) {
        close(inFd);
        return false;
    }
    uint64_t fileSize = (uint64_t)st.st_size;
    bool forceStored = shouldStoreUncompressed(name, origMethod);
    uint16_t method = forceStored ? 0 : 8;
    uint16_t flags = 0x0800; // UTF-8 filename flag

    std::vector<uint8_t> extra;
    if (forceStored) {
        extra = buildAlignmentExtra(curOffset + 30ULL + name.size(), alignmentForEntry(name));
    }

    uint32_t lfhOffset = (uint32_t)curOffset;
    uint8_t lfh[30]{};
    writeU32LE(lfh + 0, 0x04034B50U);
    writeU16LE(lfh + 4, 20);
    writeU16LE(lfh + 6, flags);
    writeU16LE(lfh + 8, method);
    writeU16LE(lfh + 10, dosTime);
    writeU16LE(lfh + 12, dosDate);
    writeU32LE(lfh + 14, 0); // crc32 placeholder
    writeU32LE(lfh + 18, 0); // compSize placeholder
    writeU32LE(lfh + 22, (uint32_t)fileSize);
    writeU16LE(lfh + 26, (uint16_t)name.size());
    writeU16LE(lfh + 28, (uint16_t)extra.size());

    if (!writeAllBytes(outFd, lfh, 30) ||
        !writeAllBytes(outFd, reinterpret_cast<const uint8_t*>(name.data()), name.size()) ||
        (!extra.empty() && !writeAllBytes(outFd, extra.data(), extra.size()))) {
        close(inFd);
        return false;
    }
    curOffset += 30ULL + name.size() + extra.size();

    uint32_t crc = (uint32_t)crc32(0L, Z_NULL, 0);
    uint64_t compWritten = 0;

    if (forceStored) {
        uint8_t buf[65536];
        while (true) {
            ssize_t n = read(inFd, buf, sizeof(buf));
            if (n < 0) { close(inFd); return false; }
            if (n == 0) break;
            crc = (uint32_t)crc32(crc, buf, (uInt)n);
            if (!writeAllBytes(outFd, buf, (size_t)n)) { close(inFd); return false; }
            compWritten += (uint64_t)n;
        }
    } else {
        z_stream zs{};
        if (deflateInit2(&zs, Z_DEFAULT_COMPRESSION, Z_DEFLATED, -MAX_WBITS, 8, Z_DEFAULT_STRATEGY) != Z_OK) {
            close(inFd);
            return false;
        }
        uint8_t inBuf[65536];
        uint8_t outBuf[65536];
        bool eof = false;
        while (!eof) {
            ssize_t n = read(inFd, inBuf, sizeof(inBuf));
            if (n < 0) { deflateEnd(&zs); close(inFd); return false; }
            eof = (n == 0);
            zs.avail_in = (uInt)n;
            zs.next_in = inBuf;
            if (n > 0) crc = (uint32_t)crc32(crc, inBuf, (uInt)n);
            int flush = eof ? Z_FINISH : Z_NO_FLUSH;
            do {
                zs.avail_out = sizeof(outBuf);
                zs.next_out = outBuf;
                int ret = deflate(&zs, flush);
                if (ret == Z_STREAM_ERROR) { deflateEnd(&zs); close(inFd); return false; }
                size_t have = sizeof(outBuf) - zs.avail_out;
                if (have > 0) {
                    if (!writeAllBytes(outFd, outBuf, have)) { deflateEnd(&zs); close(inFd); return false; }
                    compWritten += have;
                }
            } while (zs.avail_out == 0);
        }
        deflateEnd(&zs);
    }
    close(inFd);

    if (compWritten >= 0xFFFFFFFFULL || curOffset + compWritten >= 0xFFFFFFFFULL) return false;
    curOffset += compWritten;

    // 回填 LFH 中的 CRC32 与压缩后大小
    uint8_t patch[8];
    writeU32LE(patch + 0, crc);
    writeU32LE(patch + 4, (uint32_t)compWritten);
    if (pwrite(outFd, patch, 8, (off_t)(lfhOffset + 14)) != 8) return false;

    outCd.push_back(NewZipCdRecord{
        name, flags, method, dosTime, dosDate, crc,
        (uint32_t)compWritten, (uint32_t)fileSize, 0, lfhOffset
    });
    return true;
}

extern "C" {

// 返回引擎名称、版本号及已启用的原生特性列表
JNIEXPORT jstring JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeGetEngineInfo(JNIEnv* env, jobject) {
    return env->NewStringUTF("SDNative v4.7 (C++20: readdir/lstat/sendfile/mmap/zip-cd/zip-fast-repack/dex-java/arm64+arm32-asm/sys-perm)");
}

// 高速递归删除指定文件或文件夹
JNIEXPORT jboolean JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeDeleteRecursive(JNIEnv* env, jobject, jstring jpath) {
    if (!jpath) return JNI_FALSE;
    const char* cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
    return deleteRecursiveNative(path) ? JNI_TRUE : JNI_FALSE;
}

// 统计目录内 [文件夹数量, 文件数量, 总字节数]
JNIEXPORT jlongArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeCountDirStats(JNIEnv* env, jobject, jstring jpath) {
    jlong out[3] = {0, 0, 0};
    if (jpath) {
        const char* cpath = env->GetStringUTFChars(jpath, nullptr);
        std::string path(cpath ? cpath : "");
        if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
        countStatsNative(path, out[0], out[1], out[2]);
    }
    jlongArray arr = env->NewLongArray(3);
    env->SetLongArrayRegion(arr, 0, 3, out);
    return arr;
}

// 极速列出目录项，返回格式："名称\t是否目录(1/0)\t字节大小\t修改时间毫秒"
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeListDirFast(JNIEnv* env, jobject, jstring jpath) {
    std::vector<std::string> rows;
    if (jpath) {
        const char* cpath = env->GetStringUTFChars(jpath, nullptr);
        std::string path(cpath ? cpath : "");
        if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
        DIR* dir = opendir(path.c_str());
        if (dir) {
            struct dirent* ent;
            char buf[64];
            while ((ent = readdir(dir)) != nullptr) {
                if (strcmp(ent->d_name, ".") == 0 || strcmp(ent->d_name, "..") == 0) continue;
                size_t nameLen = strlen(ent->d_name);
                if (!isValidJniUtf8(ent->d_name, nameLen)) continue;
                std::string child = path + "/" + ent->d_name;
                struct stat st{};
                if (stat(child.c_str(), &st) != 0) {
                    if (lstat(child.c_str(), &st) != 0) continue;
                }
                int isDir = S_ISDIR(st.st_mode) ? 1 : 0;
                jlong sz = isDir ? 0LL : (jlong)st.st_size;
                jlong mtimeMs = (jlong)st.st_mtime * 1000LL;
                snprintf(buf, sizeof(buf), "\t%d\t%lld\t%lld", isDir, (long long)sz, (long long)mtimeMs);
                rows.emplace_back(std::string(ent->d_name) + buf);
            }
            closedir(dir);
        }
    }
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray res = env->NewObjectArray((jsize)rows.size(), strCls, nullptr);
    for (size_t i = 0; i < rows.size(); ++i) {
        jstring s = env->NewStringUTF(rows[i].c_str());
        env->SetObjectArrayElement(res, (jsize)i, s);
        env->DeleteLocalRef(s);
    }
    return res;
}

// mmap 零拷贝字节序列搜索，返回命中偏移地址数组（最多 maxHits 个）
JNIEXPORT jlongArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeMmapSearch(
    JNIEnv* env, jobject, jstring jpath, jbyteArray jpat, jint maxHits) {
    std::vector<jlong> hits;
    if (jpath && jpat && maxHits > 0) {
        const char* cpath = env->GetStringUTFChars(jpath, nullptr);
        std::string path(cpath ? cpath : "");
        if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
        jsize patLen = env->GetArrayLength(jpat);
        if (patLen > 0) {
            jbyte* pat = env->GetByteArrayElements(jpat, nullptr);
            int fd = open(path.c_str(), O_RDONLY);
            if (fd >= 0) {
                struct stat st{};
                if (fstat(fd, &st) == 0 && st.st_size >= patLen) {
                    size_t fsize = (size_t)st.st_size;
                    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
                    if (mapped != MAP_FAILED) {
                        madvise(mapped, fsize, MADV_SEQUENTIAL);
                        const uint8_t* data = static_cast<const uint8_t*>(mapped);
                        const uint8_t* p = reinterpret_cast<const uint8_t*>(pat);
                        size_t limit = fsize - (size_t)patLen;
                        for (size_t i = 0; i <= limit; ++i) {
                            if (data[i] == p[0] && memcmp(data + i, p, (size_t)patLen) == 0) {
                                hits.push_back((jlong)i);
                                if ((int)hits.size() >= maxHits) break;
                            }
                        }
                        munmap(mapped, fsize);
                    }
                }
                close(fd);
            }
            env->ReleaseByteArrayElements(jpat, pat, JNI_ABORT);
        }
    }
    jlongArray arr = env->NewLongArray((jsize)hits.size());
    if (!hits.empty()) env->SetLongArrayRegion(arr, 0, (jsize)hits.size(), hits.data());
    return arr;
}

// 内核级 sendfile 零拷贝文件复制（不经过用户态内存缓冲）
JNIEXPORT jboolean JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeCopyFile(
    JNIEnv* env, jobject, jstring jsrc, jstring jdst) {
    if (!jsrc || !jdst) return JNI_FALSE;
    const char* csrc = env->GetStringUTFChars(jsrc, nullptr);
    const char* cdst = env->GetStringUTFChars(jdst, nullptr);
    std::string src(csrc ? csrc : ""), dst(cdst ? cdst : "");
    if (csrc) env->ReleaseStringUTFChars(jsrc, csrc);
    if (cdst) env->ReleaseStringUTFChars(jdst, cdst);

    int inFd = open(src.c_str(), O_RDONLY);
    if (inFd < 0) return JNI_FALSE;
    struct stat st{};
    if (fstat(inFd, &st) != 0) { close(inFd); return JNI_FALSE; }
    int outFd = open(dst.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (outFd < 0) { close(inFd); return JNI_FALSE; }

    off_t offset = 0;
    size_t remaining = (size_t)st.st_size;
    bool ok = true;
    while (remaining > 0) {
        size_t chunk = remaining > (64 * 1024 * 1024) ? (64 * 1024 * 1024) : remaining;
        ssize_t sent = sendfile(outFd, inFd, &offset, chunk);
        if (sent <= 0) { ok = false; break; }
        remaining -= (size_t)sent;
    }
    close(outFd);
    close(inFd);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// C++ 原生反汇编 .text 代码节区（支持 AArch64 eMachine=183 与 ARM32 eMachine=40）
JNIEXPORT jstring JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeDisassembleText(
    JNIEnv* env, jobject, jbyteArray jbytes, jint offset, jint len, jlong baseAddr, jint eMachine, jint maxLines) {
    if (!jbytes || offset < 0 || len <= 0 || maxLines <= 0) return env->NewStringUTF("");
    jsize totalLen = env->GetArrayLength(jbytes);
    if (offset + len > totalLen) return env->NewStringUTF("");
    jbyte* raw = env->GetByteArrayElements(jbytes, nullptr);
    if (!raw) return env->NewStringUTF("");

    const uint8_t* data = reinterpret_cast<const uint8_t*>(raw) + offset;
    std::string out;
    out.reserve(std::min((int)maxLines, 2048) * 48);
    char lineBuf[160];
    int pos = 0;
    int lines = 0;
    while (pos + 4 <= len && lines < maxLines) {
        uint32_t word = readU32LE(data + pos);
        uint64_t vaddr = (uint64_t)baseAddr + (uint64_t)pos;
        std::string mnem = (eMachine == 183)
            ? decodeAArch64Native(word, vaddr)
            : (eMachine == 40 ? decodeArm32Native(word, vaddr) : "");
        if (mnem.empty()) {
            char tmp[32];
            snprintf(tmp, sizeof(tmp), ".word 0x%08X", word);
            mnem = tmp;
        }
        snprintf(lineBuf, sizeof(lineBuf), "0x%08llX:  %02X %02X %02X %02X    %s\n",
                 (unsigned long long)vaddr,
                 data[pos], data[pos + 1], data[pos + 2], data[pos + 3],
                 mnem.c_str());
        out.append(lineBuf);
        pos += 4;
        lines++;
    }
    if (pos < len) {
        snprintf(lineBuf, sizeof(lineBuf), "; ... 其余 %d 字节已省略 ...\n", len - pos);
        out.append(lineBuf);
    }
    env->ReleaseByteArrayElements(jbytes, raw, JNI_ABORT);
    return env->NewStringUTF(out.c_str());
}

// mmap 零拷贝双文件全量二进制字节对比（无 8MB 上限）
JNIEXPORT jlongArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeBinaryDiff(
    JNIEnv* env, jobject, jstring jleft, jstring jright, jint maxSamples) {
    std::vector<jlong> res = {-1, -1, -1, 0};
    if (jleft && jright) {
        const char* cl = env->GetStringUTFChars(jleft, nullptr);
        const char* cr = env->GetStringUTFChars(jright, nullptr);
        std::string lpath(cl ? cl : ""), rpath(cr ? cr : "");
        if (cl) env->ReleaseStringUTFChars(jleft, cl);
        if (cr) env->ReleaseStringUTFChars(jright, cr);

        int fdL = open(lpath.c_str(), O_RDONLY);
        int fdR = open(rpath.c_str(), O_RDONLY);
        if (fdL >= 0 && fdR >= 0) {
            struct stat stL{}, stR{};
            if (fstat(fdL, &stL) == 0 && fstat(fdR, &stR) == 0) {
                size_t szL = (size_t)stL.st_size;
                size_t szR = (size_t)stR.st_size;
                const uint8_t* ptrL = nullptr;
                const uint8_t* ptrR = nullptr;
                if (szL > 0) {
                    void* m = mmap(nullptr, szL, PROT_READ, MAP_PRIVATE, fdL, 0);
                    if (m != MAP_FAILED) { madvise(m, szL, MADV_SEQUENTIAL); ptrL = static_cast<const uint8_t*>(m); }
                }
                if (szR > 0) {
                    void* m = mmap(nullptr, szR, PROT_READ, MAP_PRIVATE, fdR, 0);
                    if (m != MAP_FAILED) { madvise(m, szR, MADV_SEQUENTIAL); ptrR = static_cast<const uint8_t*>(m); }
                }
                if ((szL == 0 || ptrL != nullptr) && (szR == 0 || ptrR != nullptr)) {
                    size_t minSz = std::min(szL, szR);
                    size_t maxSz = std::max(szL, szR);
                    jlong diffCount = (jlong)(maxSz - minSz);
                    std::vector<jlong> samples;
                    for (size_t i = 0; i < minSz; ++i) {
                        if (ptrL[i] != ptrR[i]) {
                            diffCount++;
                            if ((int)(samples.size() / 3) < maxSamples) {
                                samples.push_back((jlong)i);
                                samples.push_back((jlong)ptrL[i]);
                                samples.push_back((jlong)ptrR[i]);
                            }
                        }
                    }
                    for (size_t i = minSz; i < maxSz && (int)(samples.size() / 3) < maxSamples; ++i) {
                        samples.push_back((jlong)i);
                        samples.push_back(i < szL ? (jlong)ptrL[i] : -1);
                        samples.push_back(i < szR ? (jlong)ptrR[i] : -1);
                    }
                    res[0] = (jlong)szL;
                    res[1] = (jlong)szR;
                    res[2] = diffCount;
                    res[3] = (jlong)(samples.size() / 3);
                    res.insert(res.end(), samples.begin(), samples.end());
                }
                if (ptrL) munmap(const_cast<uint8_t*>(ptrL), szL);
                if (ptrR) munmap(const_cast<uint8_t*>(ptrR), szR);
            }
        }
        if (fdL >= 0) close(fdL);
        if (fdR >= 0) close(fdR);
    }
    jlongArray arr = env->NewLongArray((jsize)res.size());
    env->SetLongArrayRegion(arr, 0, (jsize)res.size(), res.data());
    return arr;
}

// [SDNative v2.1] mmap 零拷贝 ZIP / APK 中央目录 (Central Directory) 极速解析
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeListZipEntries(
    JNIEnv* env, jobject, jstring jzipPath) {
    if (!jzipPath) return nullptr;
    const char* cpath = env->GetStringUTFChars(jzipPath, nullptr);
    std::string zipPath(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jzipPath, cpath);

    int fd = open(zipPath.c_str(), O_RDONLY);
    if (fd < 0) return nullptr;

    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 22) {
        close(fd);
        return nullptr;
    }

    size_t fsize = (size_t)st.st_size;
    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapped == MAP_FAILED) {
        close(fd);
        return nullptr;
    }

    const uint8_t* data = static_cast<const uint8_t*>(mapped);
    bool ok = false;
    std::vector<std::string> entries;

    size_t minSearch = (fsize > 65557) ? (fsize - 65557) : 0;
    size_t eocdOff = SIZE_MAX;
    for (size_t pos = fsize - 22; ; --pos) {
        if (readU32LE(data + pos) == 0x06054B50U) {
            uint16_t commentLen = readU16LE(data + pos + 20);
            if (pos + 22 + commentLen == fsize) {
                eocdOff = pos;
                break;
            }
        }
        if (pos == minSearch) break;
    }

    if (eocdOff != SIZE_MAX) {
        uint16_t diskNo = readU16LE(data + eocdOff + 4);
        uint16_t cdDisk = readU16LE(data + eocdOff + 6);
        uint64_t totalEntries = readU16LE(data + eocdOff + 10);
        uint64_t cdSize = readU32LE(data + eocdOff + 12);
        uint64_t cdOffset = readU32LE(data + eocdOff + 16);

        if ((totalEntries == 0xFFFFU || cdSize == 0xFFFFFFFFU || cdOffset == 0xFFFFFFFFU) && eocdOff >= 20) {
            size_t locOff = eocdOff - 20;
            if (readU32LE(data + locOff) == 0x07064B50U) {
                uint64_t z64EocdOff = readU64LE(data + locOff + 8);
                if (z64EocdOff + 56 <= fsize && readU32LE(data + z64EocdOff) == 0x06064B50U) {
                    totalEntries = readU64LE(data + z64EocdOff + 32);
                    cdSize = readU64LE(data + z64EocdOff + 40);
                    cdOffset = readU64LE(data + z64EocdOff + 48);
                }
            }
        }

        if (diskNo == 0 && cdDisk == 0 && cdOffset + cdSize <= fsize && totalEntries <= 500000ULL) {
            entries.reserve((size_t)std::min(totalEntries, (uint64_t)65536));
            size_t p = (size_t)cdOffset;
            size_t cdEnd = (size_t)(cdOffset + cdSize);
            ok = true;
            char tailBuf[128];

            for (uint64_t idx = 0; idx < totalEntries; ++idx) {
                if (p + 46 > cdEnd || readU32LE(data + p) != 0x02014B50U) {
                    ok = false;
                    break;
                }
                uint16_t method = readU16LE(data + p + 10);
                uint32_t crc32Val = readU32LE(data + p + 16);
                uint64_t compSz = readU32LE(data + p + 20);
                uint64_t uncompSz = readU32LE(data + p + 24);
                uint16_t nameLen = readU16LE(data + p + 28);
                uint16_t extraLen = readU16LE(data + p + 30);
                uint16_t cmtLen = readU16LE(data + p + 32);

                if (p + 46 + nameLen + extraLen + cmtLen > cdEnd) {
                    ok = false;
                    break;
                }

                const char* namePtr = reinterpret_cast<const char*>(data + p + 46);
                if (!isValidJniUtf8(namePtr, nameLen) || memchr(namePtr, '\t', nameLen) || memchr(namePtr, '\n', nameLen)) {
                    ok = false;
                    break;
                }

                if (compSz == 0xFFFFFFFFU || uncompSz == 0xFFFFFFFFU) {
                    const uint8_t* ex = data + p + 46 + nameLen;
                    size_t exPos = 0;
                    while (exPos + 4 <= extraLen) {
                        uint16_t hid = readU16LE(ex + exPos);
                        uint16_t hsz = readU16LE(ex + exPos + 2);
                        if (exPos + 4 + hsz > extraLen) break;
                        if (hid == 0x0001U) {
                            size_t fieldOff = 4;
                            if (uncompSz == 0xFFFFFFFFU && fieldOff + 8 <= 4 + hsz) {
                                uncompSz = readU64LE(ex + exPos + fieldOff);
                                fieldOff += 8;
                            }
                            if (compSz == 0xFFFFFFFFU && fieldOff + 8 <= 4 + hsz) {
                                compSz = readU64LE(ex + exPos + fieldOff);
                            }
                            break;
                        }
                        exPos += 4 + hsz;
                    }
                }

                int isDir = (nameLen > 0 && namePtr[nameLen - 1] == '/') ? 1 : 0;
                snprintf(tailBuf, sizeof(tailBuf), "\t%d\t%llu\t%llu\t%u\t%u",
                         isDir,
                         (unsigned long long)uncompSz,
                         (unsigned long long)compSz,
                         (unsigned int)method,
                         (unsigned int)crc32Val);
                std::string row(namePtr, nameLen);
                row.append(tailBuf);
                entries.emplace_back(std::move(row));

                p += 46 + nameLen + extraLen + cmtLen;
            }
        }
    }

    munmap(mapped, fsize);
    close(fd);

    if (!ok) return nullptr;

    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray res = env->NewObjectArray((jsize)entries.size(), strCls, nullptr);
    for (size_t i = 0; i < entries.size(); ++i) {
        jstring s = env->NewStringUTF(entries[i].c_str());
        env->SetObjectArrayElement(res, (jsize)i, s);
        env->DeleteLocalRef(s);
    }
    return res;
}

// ============================================================================
// [SDNative v4.5 新增] APK / ZIP 局部免重压快速改包引擎
// 核心原理：
//   - 未修改条目：直接从源包 mmap 映射区拷贝已压缩原始字节，零解压、零重压
//   - 替换/新增条目：仅对发生改动的条目使用 zlib 进行压缩（.so / resources.arsc 不压缩）
//   - 对齐修正：自动重算 .so (4096B) 与 resources.arsc (4B) 的 0xD935 对齐扩展字段
//   - 若源包为 ZIP64 (>4GB) 或结构异常，返回 JNI_FALSE 由 Java 层安全兜底
// ============================================================================
JNIEXPORT jboolean JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeRepackZipFast(
    JNIEnv* env, jobject,
    jstring jsrcZip,
    jstring jdstZip,
    jobjectArray jreplaceNames,
    jobjectArray jreplacePaths,
    jobjectArray jremoveNames,
    jboolean stripApkV1Sig) {
    if (!jsrcZip || !jdstZip) return JNI_FALSE;

    auto jstrToStd = [&](jstring js) -> std::string {
        if (!js) return "";
        const char* c = env->GetStringUTFChars(js, nullptr);
        std::string s(c ? c : "");
        if (c) env->ReleaseStringUTFChars(js, c);
        return s;
    };

    std::string srcZip = jstrToStd(jsrcZip);
    std::string dstZip = jstrToStd(jdstZip);

    std::unordered_map<std::string, std::string> replaceMap;
    std::vector<std::string> replaceOrder;
    if (jreplaceNames && jreplacePaths) {
        jsize rn = env->GetArrayLength(jreplaceNames);
        jsize rp = env->GetArrayLength(jreplacePaths);
        jsize n = std::min(rn, rp);
        for (jsize i = 0; i < n; ++i) {
            jstring jn = (jstring)env->GetObjectArrayElement(jreplaceNames, i);
            jstring jp = (jstring)env->GetObjectArrayElement(jreplacePaths, i);
            std::string name = jstrToStd(jn);
            std::string path = jstrToStd(jp);
            env->DeleteLocalRef(jn);
            env->DeleteLocalRef(jp);
            if (!name.empty() && !path.empty()) {
                replaceMap[name] = path;
                replaceOrder.push_back(name);
            }
        }
    }

    std::unordered_set<std::string> removeSet;
    if (jremoveNames) {
        jsize rmLen = env->GetArrayLength(jremoveNames);
        for (jsize i = 0; i < rmLen; ++i) {
            jstring jr = (jstring)env->GetObjectArrayElement(jremoveNames, i);
            std::string rname = jstrToStd(jr);
            env->DeleteLocalRef(jr);
            if (!rname.empty()) removeSet.insert(rname);
        }
    }

    int inFd = open(srcZip.c_str(), O_RDONLY);
    if (inFd < 0) return JNI_FALSE;
    struct stat st{};
    if (fstat(inFd, &st) != 0 || st.st_size < 22 || (uint64_t)st.st_size >= 0xFFFFFFFFULL) {
        close(inFd);
        return JNI_FALSE;
    }

    size_t fsize = (size_t)st.st_size;
    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, inFd, 0);
    if (mapped == MAP_FAILED) {
        close(inFd);
        return JNI_FALSE;
    }
    const uint8_t* data = static_cast<const uint8_t*>(mapped);

    // 定位源包 EOCD
    size_t minSearch = (fsize > 65557) ? (fsize - 65557) : 0;
    size_t eocdOff = SIZE_MAX;
    for (size_t pos = fsize - 22; ; --pos) {
        if (readU32LE(data + pos) == 0x06054B50U) {
            uint16_t cmtLen = readU16LE(data + pos + 20);
            if (pos + 22 + cmtLen == fsize) {
                eocdOff = pos;
                break;
            }
        }
        if (pos == minSearch) break;
    }
    if (eocdOff == SIZE_MAX) { munmap(mapped, fsize); close(inFd); return JNI_FALSE; }

    uint16_t diskNo = readU16LE(data + eocdOff + 4);
    uint16_t cdDisk = readU16LE(data + eocdOff + 6);
    uint16_t totalEntries = readU16LE(data + eocdOff + 10);
    uint32_t cdSize = readU32LE(data + eocdOff + 12);
    uint32_t cdOffset = readU32LE(data + eocdOff + 16);

    // ZIP64 或分卷包回退 Java 层处理
    if (diskNo != 0 || cdDisk != 0 || totalEntries == 0xFFFFU ||
        cdSize == 0xFFFFFFFFU || cdOffset == 0xFFFFFFFFU ||
        (uint64_t)cdOffset + (uint64_t)cdSize > fsize) {
        munmap(mapped, fsize);
        close(inFd);
        return JNI_FALSE;
    }

    int outFd = open(dstZip.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0644);
    if (outFd < 0) {
        munmap(mapped, fsize);
        close(inFd);
        return JNI_FALSE;
    }

    bool ok = true;
    uint64_t curOffset = 0;
    std::vector<NewZipCdRecord> newCd;
    newCd.reserve(totalEntries + replaceOrder.size());
    std::unordered_set<std::string> replacedDone;

    size_t p = cdOffset;
    size_t cdEnd = (size_t)cdOffset + (size_t)cdSize;

    for (uint16_t idx = 0; idx < totalEntries; ++idx) {
        if (p + 46 > cdEnd || readU32LE(data + p) != 0x02014B50U) {
            ok = false;
            break;
        }
        uint16_t flags = readU16LE(data + p + 8);
        uint16_t method = readU16LE(data + p + 10);
        uint16_t dosTime = readU16LE(data + p + 12);
        uint16_t dosDate = readU16LE(data + p + 14);
        uint32_t crc32Val = readU32LE(data + p + 16);
        uint32_t compSz = readU32LE(data + p + 20);
        uint32_t uncompSz = readU32LE(data + p + 24);
        uint16_t nameLen = readU16LE(data + p + 28);
        uint16_t extraLen = readU16LE(data + p + 30);
        uint16_t cmtLen = readU16LE(data + p + 32);
        uint32_t extAttr = readU32LE(data + p + 38);
        uint32_t srcLfhOff = readU32LE(data + p + 42);

        if (p + 46 + nameLen + extraLen + cmtLen > cdEnd) { ok = false; break; }
        std::string name(reinterpret_cast<const char*>(data + p + 46), nameLen);
        p += 46 + nameLen + extraLen + cmtLen;

        if ((stripApkV1Sig && isApkV1SignatureFile(name)) || removeSet.count(name)) {
            continue;
        }

        auto repIt = replaceMap.find(name);
        if (repIt != replaceMap.end()) {
            replacedDone.insert(name);
            if (!writeNewEntryFromFile(outFd, curOffset, name, repIt->second, dosTime, dosDate, method, newCd)) {
                ok = false;
                break;
            }
            continue;
        }

        // 未修改条目：校验 LFH 并直接拷贝原始压缩数据（零解压、零重压）
        if ((uint64_t)srcLfhOff + 30ULL > fsize || readU32LE(data + srcLfhOff) != 0x04034B50U) {
            ok = false;
            break;
        }
        if (method != 0 && method != 8) {
            ok = false;
            break;
        }
        uint16_t lfhNameLen = readU16LE(data + srcLfhOff + 26);
        uint16_t lfhExtraLen = readU16LE(data + srcLfhOff + 28);
        uint64_t srcDataOff = (uint64_t)srcLfhOff + 30ULL + lfhNameLen + lfhExtraLen;
        if (srcDataOff + compSz > fsize) {
            ok = false;
            break;
        }

        bool isDir = !name.empty() && name.back() == '/';
        uint16_t cleanFlags = (uint16_t)(flags & ~0x0008U); // 清除 data descriptor 标志，Sizes 已写入 LFH
        std::vector<uint8_t> extra;
        if (!isDir && method == 0) {
            extra = buildAlignmentExtra(curOffset + 30ULL + name.size(), alignmentForEntry(name));
        }

        if (curOffset + 30ULL + name.size() + extra.size() + compSz >= 0xFFFFFFFFULL) {
            ok = false;
            break;
        }
        uint32_t newLfhOff = (uint32_t)curOffset;
        uint8_t lfh[30]{};
        writeU32LE(lfh + 0, 0x04034B50U);
        writeU16LE(lfh + 4, 20);
        writeU16LE(lfh + 6, cleanFlags);
        writeU16LE(lfh + 8, method);
        writeU16LE(lfh + 10, dosTime);
        writeU16LE(lfh + 12, dosDate);
        writeU32LE(lfh + 14, crc32Val);
        writeU32LE(lfh + 18, compSz);
        writeU32LE(lfh + 22, uncompSz);
        writeU16LE(lfh + 26, (uint16_t)name.size());
        writeU16LE(lfh + 28, (uint16_t)extra.size());

        if (!writeAllBytes(outFd, lfh, 30) ||
            !writeAllBytes(outFd, reinterpret_cast<const uint8_t*>(name.data()), name.size()) ||
            (!extra.empty() && !writeAllBytes(outFd, extra.data(), extra.size())) ||
            (compSz > 0 && !writeAllBytes(outFd, data + srcDataOff, compSz))) {
            ok = false;
            break;
        }
        curOffset += 30ULL + name.size() + extra.size() + compSz;
        newCd.push_back(NewZipCdRecord{
            name, cleanFlags, method, dosTime, dosDate,
            crc32Val, compSz, uncompSz, extAttr, newLfhOff
        });
    }

    // 写入新增条目（源包中原本不存在的文件）
    if (ok) {
        for (const auto& name : replaceOrder) {
            if (replacedDone.count(name) || removeSet.count(name)) continue;
            if (!writeNewEntryFromFile(outFd, curOffset, name, replaceMap[name], 0, 0x5421, 8, newCd)) {
                ok = false;
                break;
            }
        }
    }

    // 写入新的 Central Directory 与 EOCD
    if (ok) {
        if (newCd.size() > 65535ULL || curOffset >= 0xFFFFFFFFULL) {
            ok = false;
        } else {
            uint32_t newCdOffset = (uint32_t)curOffset;
            uint32_t newCdSize = 0;
            for (const auto& rec : newCd) {
                uint8_t cd[46]{};
                writeU32LE(cd + 0, 0x02014B50U);
                writeU16LE(cd + 4, 20);
                writeU16LE(cd + 6, 20);
                writeU16LE(cd + 8, rec.flags);
                writeU16LE(cd + 10, rec.method);
                writeU16LE(cd + 12, rec.dosTime);
                writeU16LE(cd + 14, rec.dosDate);
                writeU32LE(cd + 16, rec.crc32);
                writeU32LE(cd + 20, rec.compSize);
                writeU32LE(cd + 24, rec.uncompSize);
                writeU16LE(cd + 28, (uint16_t)rec.name.size());
                writeU16LE(cd + 30, 0);
                writeU16LE(cd + 32, 0);
                writeU16LE(cd + 34, 0);
                writeU16LE(cd + 36, 0);
                writeU32LE(cd + 38, rec.extAttr);
                writeU32LE(cd + 42, rec.lfhOffset);
                if (!writeAllBytes(outFd, cd, 46) ||
                    !writeAllBytes(outFd, reinterpret_cast<const uint8_t*>(rec.name.data()), rec.name.size())) {
                    ok = false;
                    break;
                }
                newCdSize += 46U + (uint32_t)rec.name.size();
            }
            if (ok) {
                uint8_t eocd[22]{};
                writeU32LE(eocd + 0, 0x06054B50U);
                writeU16LE(eocd + 4, 0);
                writeU16LE(eocd + 6, 0);
                writeU16LE(eocd + 8, (uint16_t)newCd.size());
                writeU16LE(eocd + 10, (uint16_t)newCd.size());
                writeU32LE(eocd + 12, newCdSize);
                writeU32LE(eocd + 16, newCdOffset);
                writeU16LE(eocd + 20, 0);
                if (!writeAllBytes(outFd, eocd, 22)) ok = false;
            }
        }
    }

    close(outFd);
    munmap(mapped, fsize);
    close(inFd);
    if (!ok) unlink(dstZip.c_str());
    return ok ? JNI_TRUE : JNI_FALSE;
}


// ============================================================================
// [SDNative v4.5 新增] DEX 与 ARSC 常量池 / 类索引纯 C++ 原生极速解析
// 不依赖 dexlib2 / ARSCLib Java 对象图，直接 mmap 解析 DEX 头部与字符串池，秒开超大 DEX
// ============================================================================

// 解码 DEX ULEB128 无符号变长整数，越界时返回 false
static bool readUleb128(const uint8_t* data, size_t fsize, size_t& pos, uint32_t& outVal) {
    uint32_t result = 0;
    int shift = 0;
    for (int i = 0; i < 5; ++i) {
        if (pos >= fsize) return false;
        uint8_t b = data[pos++];
        result |= (uint32_t)(b & 0x7FU) << shift;
        if ((b & 0x80U) == 0) {
            outVal = result;
            return true;
        }
        shift += 7;
    }
    return false;
}

// 从 mmap 的 DEX 映射区按 string_ids[idx] 读取单条 MUTF-8 字符串
static bool readDexStringAt(
    const uint8_t* data, size_t fsize,
    uint32_t stringIdsOff, uint32_t stringIdsSize,
    uint32_t idx, std::string& outStr
) {
    if (idx >= stringIdsSize) return false;
    size_t idOff = (size_t)stringIdsOff + (size_t)idx * 4ULL;
    if (idOff + 4ULL > fsize) return false;
    uint32_t strDataOff = readU32LE(data + idOff);
    if (strDataOff >= fsize) return false;

    size_t pos = strDataOff;
    uint32_t utf16Len = 0;
    if (!readUleb128(data, fsize, pos, utf16Len)) return false;

    size_t start = pos;
    while (pos < fsize && data[pos] != 0) {
        pos++;
    }
    if (pos >= fsize) return false;
    outStr.assign(reinterpret_cast<const char*>(data + start), pos - start);
    return isValidJniUtf8(outStr.c_str(), outStr.size());
}

// 校验 DEX 头部合法性并提取核心表偏移
struct DexHeaderMeta {
    uint32_t stringIdsSize;
    uint32_t stringIdsOff;
    uint32_t typeIdsSize;
    uint32_t typeIdsOff;
    uint32_t classDefsSize;
    uint32_t classDefsOff;
};

static bool parseDexHeaderMeta(const uint8_t* data, size_t fsize, DexHeaderMeta& m) {
    if (fsize < 112) return false;
    if (memcmp(data, "dex\n", 4) != 0) return false;
    uint32_t headerFileSize = readU32LE(data + 32);
    if (headerFileSize > fsize) return false;
    m.stringIdsSize = readU32LE(data + 56);
    m.stringIdsOff  = readU32LE(data + 60);
    m.typeIdsSize   = readU32LE(data + 64);
    m.typeIdsOff    = readU32LE(data + 68);
    m.classDefsSize = readU32LE(data + 96);
    m.classDefsOff  = readU32LE(data + 100);
    if ((uint64_t)m.stringIdsOff + (uint64_t)m.stringIdsSize * 4ULL > fsize) return false;
    if ((uint64_t)m.typeIdsOff + (uint64_t)m.typeIdsSize * 4ULL > fsize) return false;
    if ((uint64_t)m.classDefsOff + (uint64_t)m.classDefsSize * 32ULL > fsize) return false;
    if (m.stringIdsSize > 2000000U || m.classDefsSize > 500000U) return false;
    return true;
}

// 极速读取 DEX 全部字符串常量池（mmap 零拷贝，不构建 dexlib2 对象图）
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeReadDexStrings(
    JNIEnv* env, jobject, jstring jdexPath) {
    if (!jdexPath) return nullptr;
    const char* cpath = env->GetStringUTFChars(jdexPath, nullptr);
    std::string path(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jdexPath, cpath);

    int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) return nullptr;
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 112) { close(fd); return nullptr; }
    size_t fsize = (size_t)st.st_size;
    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapped == MAP_FAILED) { close(fd); return nullptr; }
    madvise(mapped, fsize, MADV_SEQUENTIAL);
    const uint8_t* data = static_cast<const uint8_t*>(mapped);

    DexHeaderMeta m{};
    jobjectArray res = nullptr;
    if (parseDexHeaderMeta(data, fsize, m)) {
        jclass strCls = env->FindClass("java/lang/String");
        res = env->NewObjectArray((jsize)m.stringIdsSize, strCls, nullptr);
        std::string tmp;
        for (uint32_t i = 0; i < m.stringIdsSize; ++i) {
            if (!readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, i, tmp)) {
                env->DeleteLocalRef(res);
                res = nullptr;
                break;
            }
            jstring js = env->NewStringUTF(tmp.c_str());
            env->SetObjectArrayElement(res, (jsize)i, js);
            env->DeleteLocalRef(js);
        }
    }

    munmap(mapped, fsize);
    close(fd);
    return res;
}

// 极速读取 DEX 全部类描述符列表（如 Lcom/example/MainActivity;）
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeReadDexClasses(
    JNIEnv* env, jobject, jstring jdexPath) {
    if (!jdexPath) return nullptr;
    const char* cpath = env->GetStringUTFChars(jdexPath, nullptr);
    std::string path(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jdexPath, cpath);

    int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) return nullptr;
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 112) { close(fd); return nullptr; }
    size_t fsize = (size_t)st.st_size;
    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapped == MAP_FAILED) { close(fd); return nullptr; }
    const uint8_t* data = static_cast<const uint8_t*>(mapped);

    DexHeaderMeta m{};
    jobjectArray res = nullptr;
    if (parseDexHeaderMeta(data, fsize, m)) {
        jclass strCls = env->FindClass("java/lang/String");
        res = env->NewObjectArray((jsize)m.classDefsSize, strCls, nullptr);
        std::string tmp;
        for (uint32_t i = 0; i < m.classDefsSize; ++i) {
            size_t cdOff = (size_t)m.classDefsOff + (size_t)i * 32ULL;
            uint32_t classIdx = readU32LE(data + cdOff);
            if (classIdx >= m.typeIdsSize) {
                env->DeleteLocalRef(res); res = nullptr; break;
            }
            uint32_t descStrIdx = readU32LE(data + (size_t)m.typeIdsOff + (size_t)classIdx * 4ULL);
            if (!readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, descStrIdx, tmp)) {
                env->DeleteLocalRef(res); res = nullptr; break;
            }
            jstring js = env->NewStringUTF(tmp.c_str());
            env->SetObjectArrayElement(res, (jsize)i, js);
            env->DeleteLocalRef(js);
        }
    }

    munmap(mapped, fsize);
    close(fd);
    return res;
}

// 极速解析 resources.arsc 全局字符常量池（支持 UTF-8 与 UTF-16LE 两种编码）
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeParseArscStrings(
    JNIEnv* env, jobject, jbyteArray jarscBytes) {
    if (!jarscBytes) return nullptr;
    jsize totalLen = env->GetArrayLength(jarscBytes);
    if (totalLen < 40) return nullptr;
    jbyte* raw = env->GetByteArrayElements(jarscBytes, nullptr);
    if (!raw) return nullptr;

    const uint8_t* data = reinterpret_cast<const uint8_t*>(raw);
    size_t sz = (size_t)totalLen;
    jobjectArray res = nullptr;

    // 校验 ResTable_header (type == 0x0002)
    uint16_t tblType = readU16LE(data + 0);
    uint16_t tblHdrSz = readU16LE(data + 2);
    if (tblType == 0x0002U && tblHdrSz >= 12U && tblHdrSz + 28ULL <= sz) {
        size_t spOff = tblHdrSz;
        uint16_t spType = readU16LE(data + spOff);
        uint16_t spHdrSz = readU16LE(data + spOff + 2);
        uint32_t spChunkSz = readU32LE(data + spOff + 4);
        if (spType == 0x0001U && spHdrSz >= 28U && spOff + spChunkSz <= sz) {
            uint32_t strCount = readU32LE(data + spOff + 8);
            uint32_t flags = readU32LE(data + spOff + 16);
            uint32_t stringsStart = readU32LE(data + spOff + 20);
            bool isUtf8 = (flags & 0x0100U) != 0;

            size_t offsetsBase = spOff + spHdrSz;
            size_t dataBase = spOff + stringsStart;
            if (strCount <= 2000000U &&
                offsetsBase + (size_t)strCount * 4ULL <= spOff + spChunkSz &&
                dataBase <= spOff + spChunkSz) {

                jclass strCls = env->FindClass("java/lang/String");
                res = env->NewObjectArray((jsize)strCount, strCls, nullptr);
                size_t chunkEnd = spOff + spChunkSz;

                for (uint32_t i = 0; i < strCount; ++i) {
                    uint32_t off = readU32LE(data + offsetsBase + (size_t)i * 4ULL);
                    size_t p = dataBase + off;
                    if (p >= chunkEnd) {
                        env->DeleteLocalRef(res); res = nullptr; break;
                    }
                    jstring js = nullptr;
                    if (isUtf8) {
                        // 跳过 UTF-16 字符数（1~2 字节）
                        if (p >= chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                        if (data[p] & 0x80U) p += 2; else p += 1;
                        // 读取 UTF-8 字节长度（1~2 字节）
                        if (p >= chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                        uint32_t byteLen = 0;
                        if (data[p] & 0x80U) {
                            if (p + 1 >= chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                            byteLen = ((uint32_t)(data[p] & 0x7FU) << 8) | data[p + 1];
                            p += 2;
                        } else {
                            byteLen = data[p++];
                        }
                        if (p + byteLen > chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                        std::string s(reinterpret_cast<const char*>(data + p), byteLen);
                        if (!isValidJniUtf8(s.c_str(), s.size())) {
                            env->DeleteLocalRef(res); res = nullptr; break;
                        }
                        js = env->NewStringUTF(s.c_str());
                    } else {
                        if (p + 2 > chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                        uint32_t charLen = readU16LE(data + p);
                        p += 2;
                        if (charLen & 0x8000U) {
                            if (p + 2 > chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                            charLen = ((charLen & 0x7FFFU) << 16) | readU16LE(data + p);
                            p += 2;
                        }
                        if (p + (size_t)charLen * 2ULL > chunkEnd) { env->DeleteLocalRef(res); res = nullptr; break; }
                        std::vector<jchar> u16(charLen);
                        for (uint32_t k = 0; k < charLen; ++k) {
                            u16[k] = (jchar)readU16LE(data + p + (size_t)k * 2ULL);
                        }
                        js = env->NewString(u16.data(), (jsize)charLen);
                    }
                    env->SetObjectArrayElement(res, (jsize)i, js);
                    env->DeleteLocalRef(js);
                }
            }
        }
    }

    env->ReleaseByteArrayElements(jarscBytes, raw, JNI_ABORT);
    return res;
}


// ============================================================================
// [SDNative v4.5 新增] 纯 C++20 自研第 5 反编译引擎 (DEX -> Java 源码重构)
// 零第三方依赖：不依赖 JADX / CFR / Vineflower / Procyon / dexlib2 / dex2jar，
// 直接 mmap 解析 DEX 类结构、字段、方法签名与 Dalvik 字节码并输出可读 Java 代码。
// ============================================================================

struct DexFullMeta {
    uint32_t stringIdsSize, stringIdsOff;
    uint32_t typeIdsSize, typeIdsOff;
    uint32_t protoIdsSize, protoIdsOff;
    uint32_t fieldIdsSize, fieldIdsOff;
    uint32_t methodIdsSize, methodIdsOff;
    uint32_t classDefsSize, classDefsOff;
};

static bool parseDexFullMeta(const uint8_t* data, size_t fsize, DexFullMeta& m) {
    if (fsize < 112 || memcmp(data, "dex\n", 4) != 0) return false;
    if (readU32LE(data + 32) > fsize) return false;
    m.stringIdsSize = readU32LE(data + 56); m.stringIdsOff = readU32LE(data + 60);
    m.typeIdsSize   = readU32LE(data + 64); m.typeIdsOff   = readU32LE(data + 68);
    m.protoIdsSize  = readU32LE(data + 72); m.protoIdsOff  = readU32LE(data + 76);
    m.fieldIdsSize  = readU32LE(data + 80); m.fieldIdsOff  = readU32LE(data + 84);
    m.methodIdsSize = readU32LE(data + 88); m.methodIdsOff = readU32LE(data + 92);
    m.classDefsSize = readU32LE(data + 96); m.classDefsOff = readU32LE(data + 100);
    if ((uint64_t)m.stringIdsOff + (uint64_t)m.stringIdsSize * 4ULL > fsize) return false;
    if ((uint64_t)m.typeIdsOff   + (uint64_t)m.typeIdsSize   * 4ULL > fsize) return false;
    if ((uint64_t)m.protoIdsOff  + (uint64_t)m.protoIdsSize  * 12ULL > fsize) return false;
    if ((uint64_t)m.fieldIdsOff  + (uint64_t)m.fieldIdsSize  * 8ULL > fsize) return false;
    if ((uint64_t)m.methodIdsOff + (uint64_t)m.methodIdsSize * 8ULL > fsize) return false;
    if ((uint64_t)m.classDefsOff + (uint64_t)m.classDefsSize * 32ULL > fsize) return false;
    return true;
}

static std::string dexTypeToJava(const std::string& desc, bool shortName = false) {
    if (desc.empty()) return "void";
    size_t arrDims = 0;
    while (arrDims < desc.size() && desc[arrDims] == '[') arrDims++;
    std::string base;
    if (arrDims < desc.size()) {
        char c = desc[arrDims];
        if (c == 'V') base = "void";
        else if (c == 'Z') base = "boolean";
        else if (c == 'B') base = "byte";
        else if (c == 'S') base = "short";
        else if (c == 'C') base = "char";
        else if (c == 'I') base = "int";
        else if (c == 'J') base = "long";
        else if (c == 'F') base = "float";
        else if (c == 'D') base = "double";
        else if (c == 'L' && desc.back() == ';') {
            base = desc.substr(arrDims + 1, desc.size() - arrDims - 2);
            std::replace(base.begin(), base.end(), '/', '.');
            if (shortName) {
                auto dot = base.rfind('.');
                if (dot != std::string::npos) base = base.substr(dot + 1);
            }
        } else {
            base = desc;
        }
    }
    for (size_t i = 0; i < arrDims; ++i) base += "[]";
    return base;
}

static std::string getTypeDescAt(const uint8_t* data, size_t fsize, const DexFullMeta& m, uint32_t typeIdx) {
    if (typeIdx >= m.typeIdsSize) return "?";
    uint32_t strIdx = readU32LE(data + (size_t)m.typeIdsOff + (size_t)typeIdx * 4ULL);
    std::string s;
    if (!readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, strIdx, s)) return "?";
    return s;
}

static std::string getFieldRefStr(const uint8_t* data, size_t fsize, const DexFullMeta& m, uint32_t fieldIdx) {
    if (fieldIdx >= m.fieldIdsSize) return "field_" + std::to_string(fieldIdx);
    size_t off = (size_t)m.fieldIdsOff + (size_t)fieldIdx * 8ULL;
    uint16_t clsIdx = readU16LE(data + off);
    uint32_t nameIdx = readU32LE(data + off + 4);
    std::string fname;
    if (!readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, nameIdx, fname)) fname = "f";
    std::string cname = dexTypeToJava(getTypeDescAt(data, fsize, m, clsIdx), true);
    return cname + "." + fname;
}

static std::string getMethodRefStr(const uint8_t* data, size_t fsize, const DexFullMeta& m, uint32_t methodIdx) {
    if (methodIdx >= m.methodIdsSize) return "method_" + std::to_string(methodIdx);
    size_t off = (size_t)m.methodIdsOff + (size_t)methodIdx * 8ULL;
    uint16_t clsIdx = readU16LE(data + off);
    uint32_t nameIdx = readU32LE(data + off + 4);
    std::string mname;
    if (!readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, nameIdx, mname)) mname = "m";
    std::string cname = dexTypeToJava(getTypeDescAt(data, fsize, m, clsIdx), true);
    return cname + "." + mname;
}

static std::string formatJavaModifiers(uint32_t flags, bool isClass) {
    std::string out;
    if (flags & 0x0001) out += "public ";
    else if (flags & 0x0002) out += "private ";
    else if (flags & 0x0004) out += "protected ";
    if (!isClass && (flags & 0x0008)) out += "static ";
    if (flags & 0x0010) out += "final ";
    if (!isClass && (flags & 0x0020)) out += "synchronized ";
    if (!isClass && (flags & 0x0100)) out += "native ";
    if (flags & 0x0400) out += "abstract ";
    return out;
}

static std::string escapeJavaStr(const std::string& raw) {
    std::string out;
    out.reserve(raw.size() + 8);
    for (unsigned char c : raw) {
        if (c == '"') out += "\\\"";
        else if (c == '\\') out += "\\\\";
        else if (c == '\n') out += "\\n";
        else if (c == '\r') out += "\\r";
        else if (c == '\t') out += "\\t";
        else if (c < 0x20) {
            char b[8];
            snprintf(b, sizeof(b), "\\u%04x", c);
            out += b;
        } else {
            out += (char)c;
        }
    }
    return out;
}

// 轻量 Dalvik 字节码反编译为可读 Java 语句
static void decompileCodeItemToJava(
    const uint8_t* data, size_t fsize, const DexFullMeta& m,
    uint32_t codeOff, std::string& out
) {
    if (codeOff == 0 || (size_t)codeOff + 16ULL > fsize) {
        out += "    // 无方法体 (abstract / native)\n";
        return;
    }
    uint32_t insnsSize = readU32LE(data + codeOff + 12);
    size_t insnsOff = (size_t)codeOff + 16ULL;
    if (insnsOff + (size_t)insnsSize * 2ULL > fsize) {
        out += "    // 方法字节码越界\n";
        return;
    }
    const uint16_t* insns = reinterpret_cast<const uint16_t*>(data + insnsOff);
    uint32_t pc = 0;
    char line[256];

    while (pc < insnsSize) {
        uint16_t w0 = insns[pc];
        uint8_t op = (uint8_t)(w0 & 0xFFU);
        uint32_t step = 1;

        if (op == 0x00) {
            // nop / packed-switch-payload / sparse-switch-payload / fill-array-data-payload
            if (w0 == 0x0100 && pc + 3 < insnsSize) {
                step = 4 + (uint32_t)insns[pc + 1] * 2U;
            } else if (w0 == 0x0200 && pc + 1 < insnsSize) {
                step = 2 + (uint32_t)insns[pc + 1] * 4U;
            } else if (w0 == 0x0300 && pc + 3 < insnsSize) {
                uint16_t elemW = insns[pc + 1];
                uint32_t sz = (uint32_t)insns[pc + 2] | ((uint32_t)insns[pc + 3] << 16);
                step = 4 + (sz * elemW + 1) / 2;
            }
        } else if (op == 0x01 || op == 0x04 || op == 0x07) {
            // move / move-wide / move-object vA, vB
            uint8_t vA = (w0 >> 8) & 0xFU, vB = (w0 >> 12) & 0xFU;
            snprintf(line, sizeof(line), "        v%u = v%u;\n", vA, vB);
            out += line;
        } else if (op == 0x0A || op == 0x0B || op == 0x0C) {
            // move-result* vAA
            snprintf(line, sizeof(line), "        v%u = _res;\n", (w0 >> 8) & 0xFFU);
            out += line;
        } else if (op == 0x0D) {
            snprintf(line, sizeof(line), "        v%u = _exception;\n", (w0 >> 8) & 0xFFU);
            out += line;
        } else if (op == 0x0E) {
            out += "        return;\n";
        } else if (op == 0x0F || op == 0x10 || op == 0x11) {
            snprintf(line, sizeof(line), "        return v%u;\n", (w0 >> 8) & 0xFFU);
            out += line;
        } else if (op == 0x12) {
            uint8_t vA = (w0 >> 8) & 0xFU;
            int8_t lit = (int8_t)((w0 >> 12) & 0xFU);
            if (lit & 0x8) lit |= (int8_t)0xF0;
            snprintf(line, sizeof(line), "        v%u = %d;\n", vA, (int)lit);
            out += line;
        } else if (op == 0x13 && pc + 1 < insnsSize) {
            int16_t lit = (int16_t)insns[pc + 1];
            snprintf(line, sizeof(line), "        v%u = %d;\n", (w0 >> 8) & 0xFFU, (int)lit);
            out += line;
            step = 2;
        } else if (op == 0x14 && pc + 2 < insnsSize) {
            int32_t lit = (int32_t)((uint32_t)insns[pc + 1] | ((uint32_t)insns[pc + 2] << 16));
            snprintf(line, sizeof(line), "        v%u = %d; // 0x%x\n", (w0 >> 8) & 0xFFU, lit, (uint32_t)lit);
            out += line;
            step = 3;
        } else if (op == 0x1A && pc + 1 < insnsSize) {
            uint16_t sIdx = insns[pc + 1];
            std::string s;
            if (readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, sIdx, s)) {
                snprintf(line, sizeof(line), "        v%u = \"%s\";\n", (w0 >> 8) & 0xFFU, escapeJavaStr(s).substr(0, 140).c_str());
            } else {
                snprintf(line, sizeof(line), "        v%u = str#%u;\n", (w0 >> 8) & 0xFFU, sIdx);
            }
            out += line;
            step = 2;
        } else if (op == 0x1B && pc + 2 < insnsSize) {
            uint32_t sIdx = (uint32_t)insns[pc + 1] | ((uint32_t)insns[pc + 2] << 16);
            std::string s;
            if (readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, sIdx, s)) {
                snprintf(line, sizeof(line), "        v%u = \"%s\";\n", (w0 >> 8) & 0xFFU, escapeJavaStr(s).substr(0, 140).c_str());
            } else {
                snprintf(line, sizeof(line), "        v%u = str#%u;\n", (w0 >> 8) & 0xFFU, sIdx);
            }
            out += line;
            step = 3;
        } else if (op == 0x1C && pc + 1 < insnsSize) {
            std::string tn = dexTypeToJava(getTypeDescAt(data, fsize, m, insns[pc + 1]), true);
            snprintf(line, sizeof(line), "        v%u = %s.class;\n", (w0 >> 8) & 0xFFU, tn.c_str());
            out += line;
            step = 2;
        } else if (op == 0x22 && pc + 1 < insnsSize) {
            std::string tn = dexTypeToJava(getTypeDescAt(data, fsize, m, insns[pc + 1]), true);
            snprintf(line, sizeof(line), "        v%u = new %s();\n", (w0 >> 8) & 0xFFU, tn.c_str());
            out += line;
            step = 2;
        } else if (op == 0x27) {
            snprintf(line, sizeof(line), "        throw v%u;\n", (w0 >> 8) & 0xFFU);
            out += line;
        } else if (op == 0x28) {
            int8_t off = (int8_t)((w0 >> 8) & 0xFFU);
            snprintf(line, sizeof(line), "        goto L_%04x;\n", (uint32_t)((int32_t)pc + off));
            out += line;
        } else if (op == 0x29 && pc + 1 < insnsSize) {
            int16_t off = (int16_t)insns[pc + 1];
            snprintf(line, sizeof(line), "        goto L_%04x;\n", (uint32_t)((int32_t)pc + off));
            out += line;
            step = 2;
        } else if (op >= 0x32 && op <= 0x37 && pc + 1 < insnsSize) {
            static const char* cmpOps[6] = {"==", "!=", "<", ">=", ">", "<="};
            uint8_t vA = (w0 >> 8) & 0xFU, vB = (w0 >> 12) & 0xFU;
            int16_t off = (int16_t)insns[pc + 1];
            snprintf(line, sizeof(line), "        if (v%u %s v%u) goto L_%04x;\n",
                     vA, cmpOps[op - 0x32], vB, (uint32_t)((int32_t)pc + off));
            out += line;
            step = 2;
        } else if (op >= 0x38 && op <= 0x3D && pc + 1 < insnsSize) {
            static const char* cmpZ[6] = {"== 0", "!= 0", "< 0", ">= 0", "> 0", "<= 0"};
            int16_t off = (int16_t)insns[pc + 1];
            snprintf(line, sizeof(line), "        if (v%u %s) goto L_%04x;\n",
                     (w0 >> 8) & 0xFFU, cmpZ[op - 0x38], (uint32_t)((int32_t)pc + off));
            out += line;
            step = 2;
        } else if (op >= 0x52 && op <= 0x5F && pc + 1 < insnsSize) {
            uint8_t vA = (w0 >> 8) & 0xFU, vB = (w0 >> 12) & 0xFU;
            std::string fref = getFieldRefStr(data, fsize, m, insns[pc + 1]);
            if (op <= 0x58) {
                snprintf(line, sizeof(line), "        v%u = v%u.%s;\n", vA, vB, fref.c_str());
            } else {
                snprintf(line, sizeof(line), "        v%u.%s = v%u;\n", vB, fref.c_str(), vA);
            }
            out += line;
            step = 2;
        } else if (op >= 0x60 && op <= 0x6D && pc + 1 < insnsSize) {
            uint8_t vAA = (w0 >> 8) & 0xFFU;
            std::string fref = getFieldRefStr(data, fsize, m, insns[pc + 1]);
            if (op <= 0x66) {
                snprintf(line, sizeof(line), "        v%u = %s;\n", vAA, fref.c_str());
            } else {
                snprintf(line, sizeof(line), "        %s = v%u;\n", fref.c_str(), vAA);
            }
            out += line;
            step = 2;
        } else if (op >= 0x6E && op <= 0x72 && pc + 2 < insnsSize) {
            // invoke-* {vC, vD, ...}, meth@BBBB
            uint8_t count = (w0 >> 12) & 0xFU;
            uint16_t mIdx = insns[pc + 1];
            uint16_t regs = insns[pc + 2];
            uint8_t vG = (w0 >> 8) & 0xFU;
            std::string mref = getMethodRefStr(data, fsize, m, mIdx);
            std::string args;
            for (uint8_t i = 0; i < count && i < 5; ++i) {
                uint8_t r = (i < 4) ? ((regs >> (i * 4)) & 0xFU) : vG;
                if (i > 0) args += ", ";
                args += "v" + std::to_string(r);
            }
            snprintf(line, sizeof(line), "        _res = %s(%s);\n", mref.c_str(), args.c_str());
            out += line;
            step = 3;
        } else if (op >= 0x74 && op <= 0x78 && pc + 2 < insnsSize) {
            // invoke-*/range
            uint8_t count = (w0 >> 8) & 0xFFU;
            uint16_t mIdx = insns[pc + 1];
            uint16_t startReg = insns[pc + 2];
            std::string mref = getMethodRefStr(data, fsize, m, mIdx);
            std::string args;
            for (uint8_t i = 0; i < count && i < 12; ++i) {
                if (i > 0) args += ", ";
                args += "v" + std::to_string(startReg + i);
            }
            snprintf(line, sizeof(line), "        _res = %s(%s);\n", mref.c_str(), args.c_str());
            out += line;
            step = 3;
        } else if (op >= 0x90 && op <= 0xAF && pc + 1 < insnsSize) {
            uint8_t vAA = (w0 >> 8) & 0xFFU;
            uint8_t vBB = insns[pc + 1] & 0xFFU;
            uint8_t vCC = (insns[pc + 1] >> 8) & 0xFFU;
            const char* sym = (op % 11 == 0) ? "+" : (op % 11 == 1) ? "-" : (op % 11 == 2) ? "*" : (op % 11 == 3) ? "/" : "op";
            snprintf(line, sizeof(line), "        v%u = v%u %s v%u;\n", vAA, vBB, sym, vCC);
            out += line;
            step = 2;
        } else {
            // 未显式展开的 Dalvik 指令按标准长度跳过并标注十六进制操作码
            if (op == 0x02 || op == 0x05 || op == 0x08 || op == 0x15 || op == 0x16 ||
                op == 0x19 || op == 0x1F || op == 0x20 || op == 0x21 || op == 0x23 ||
                (op >= 0x44 && op <= 0x51) || (op >= 0xD0 && op <= 0xE2)) {
                step = 2;
            } else if (op == 0x03 || op == 0x06 || op == 0x09 || op == 0x17 ||
                       (op >= 0x24 && op <= 0x26) || op == 0x2A || op == 0x2B || op == 0x2C) {
                step = 3;
            } else if (op == 0x18) {
                step = 5;
            }
            snprintf(line, sizeof(line), "        /* op 0x%02X @ 0x%04X */\n", op, pc);
            out += line;
        }
        pc += step;
        if (out.size() > 512 * 1024) {
            out += "        // ... 方法体过大，剩余字节码已截断 ...\n";
            break;
        }
    }
}

// JNI 接口：自研第 5 引擎直接将 DEX 中指定类反编译为 Java 源码
JNIEXPORT jstring JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeDecompileDexClassToJava(
    JNIEnv* env, jobject, jstring jdexPath, jstring jclassDesc) {
    if (!jdexPath || !jclassDesc) return nullptr;
    const char* cp = env->GetStringUTFChars(jdexPath, nullptr);
    const char* cc = env->GetStringUTFChars(jclassDesc, nullptr);
    std::string dexPath(cp ? cp : ""), targetDesc(cc ? cc : "");
    if (cp) env->ReleaseStringUTFChars(jdexPath, cp);
    if (cc) env->ReleaseStringUTFChars(jclassDesc, cc);

    int fd = open(dexPath.c_str(), O_RDONLY);
    if (fd < 0) return nullptr;
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 112) { close(fd); return nullptr; }
    size_t fsize = (size_t)st.st_size;
    void* mapped = mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapped == MAP_FAILED) { close(fd); return nullptr; }
    const uint8_t* data = static_cast<const uint8_t*>(mapped);

    DexFullMeta m{};
    std::string out;
    bool found = false;

    if (parseDexFullMeta(data, fsize, m)) {
        for (uint32_t i = 0; i < m.classDefsSize; ++i) {
            size_t cdOff = (size_t)m.classDefsOff + (size_t)i * 32ULL;
            uint32_t classIdx = readU32LE(data + cdOff);
            if (getTypeDescAt(data, fsize, m, classIdx) != targetDesc) continue;

            found = true;
            uint32_t accessFlags = readU32LE(data + cdOff + 4);
            uint32_t superIdx = readU32LE(data + cdOff + 8);
            uint32_t ifacesOff = readU32LE(data + cdOff + 12);
            uint32_t classDataOff = readU32LE(data + cdOff + 24);

            std::string fullJava = dexTypeToJava(targetDesc, false);
            auto lastDot = fullJava.rfind('.');
            if (lastDot != std::string::npos) {
                out += "package " + fullJava.substr(0, lastDot) + ";\n\n";
            }
            out += "// 由 SDNative v4.5 自研 C++ 引擎直接反编译（零第三方反编译库依赖）\n";
            bool isInterface = (accessFlags & 0x0200) != 0;
            bool isEnum = (accessFlags & 0x4000) != 0;
            out += formatJavaModifiers(accessFlags, true);
            out += isInterface ? "interface " : (isEnum ? "enum " : "class ");
            out += (lastDot != std::string::npos) ? fullJava.substr(lastDot + 1) : fullJava;

            if (superIdx != 0xFFFFFFFFU && !isInterface) {
                std::string sup = dexTypeToJava(getTypeDescAt(data, fsize, m, superIdx), false);
                if (sup != "java.lang.Object") out += " extends " + sup;
            }
            if (ifacesOff != 0 && (size_t)ifacesOff + 4 <= fsize) {
                uint32_t ifCnt = readU32LE(data + ifacesOff);
                if (ifCnt > 0 && (size_t)ifacesOff + 4 + ifCnt * 2ULL <= fsize) {
                    out += isInterface ? " extends " : " implements ";
                    for (uint32_t k = 0; k < ifCnt; ++k) {
                        if (k > 0) out += ", ";
                        uint16_t tid = readU16LE(data + ifacesOff + 4 + k * 2ULL);
                        out += dexTypeToJava(getTypeDescAt(data, fsize, m, tid), true);
                    }
                }
            }
            out += " {\n\n";

            if (classDataOff != 0 && (size_t)classDataOff < fsize) {
                size_t pos = classDataOff;
                uint32_t sfCnt = 0, ifCnt = 0, dmCnt = 0, vmCnt = 0;
                if (readUleb128(data, fsize, pos, sfCnt) &&
                    readUleb128(data, fsize, pos, ifCnt) &&
                    readUleb128(data, fsize, pos, dmCnt) &&
                    readUleb128(data, fsize, pos, vmCnt)) {

                    auto emitFields = [&](uint32_t cnt) {
                        uint32_t fieldIdx = 0;
                        for (uint32_t f = 0; f < cnt; ++f) {
                            uint32_t diff = 0, flg = 0;
                            if (!readUleb128(data, fsize, pos, diff) || !readUleb128(data, fsize, pos, flg)) break;
                            fieldIdx += diff;
                            if (fieldIdx < m.fieldIdsSize) {
                                size_t fOff = (size_t)m.fieldIdsOff + (size_t)fieldIdx * 8ULL;
                                uint16_t fType = readU16LE(data + fOff + 2);
                                uint32_t fNameIdx = readU32LE(data + fOff + 4);
                                std::string fname;
                                readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, fNameIdx, fname);
                                out += "    " + formatJavaModifiers(flg, false) +
                                       dexTypeToJava(getTypeDescAt(data, fsize, m, fType), true) +
                                       " " + fname + ";\n";
                            }
                        }
                    };
                    emitFields(sfCnt);
                    emitFields(ifCnt);
                    if (sfCnt + ifCnt > 0) out += "\n";

                    auto emitMethods = [&](uint32_t cnt) {
                        uint32_t methIdx = 0;
                        for (uint32_t j = 0; j < cnt; ++j) {
                            uint32_t diff = 0, flg = 0, codeOff = 0;
                            if (!readUleb128(data, fsize, pos, diff) ||
                                !readUleb128(data, fsize, pos, flg) ||
                                !readUleb128(data, fsize, pos, codeOff)) break;
                            methIdx += diff;
                            if (methIdx < m.methodIdsSize) {
                                size_t mOff = (size_t)m.methodIdsOff + (size_t)methIdx * 8ULL;
                                uint16_t protoIdx = readU16LE(data + mOff + 2);
                                uint32_t mNameIdx = readU32LE(data + mOff + 4);
                                std::string mname;
                                readDexStringAt(data, fsize, m.stringIdsOff, m.stringIdsSize, mNameIdx, mname);

                                std::string retType = "void";
                                std::string paramsStr;
                                if (protoIdx < m.protoIdsSize) {
                                    size_t pOff = (size_t)m.protoIdsOff + (size_t)protoIdx * 12ULL;
                                    uint32_t retIdx = readU32LE(data + pOff + 4);
                                    uint32_t paramsOff = readU32LE(data + pOff + 8);
                                    retType = dexTypeToJava(getTypeDescAt(data, fsize, m, retIdx), true);
                                    if (paramsOff != 0 && (size_t)paramsOff + 4 <= fsize) {
                                        uint32_t pCnt = readU32LE(data + paramsOff);
                                        if ((size_t)paramsOff + 4 + pCnt * 2ULL <= fsize) {
                                            for (uint32_t k = 0; k < pCnt; ++k) {
                                                if (k > 0) paramsStr += ", ";
                                                uint16_t pt = readU16LE(data + paramsOff + 4 + k * 2ULL);
                                                paramsStr += dexTypeToJava(getTypeDescAt(data, fsize, m, pt), true) + " p" + std::to_string(k);
                                            }
                                        }
                                    }
                                }
                                out += "    " + formatJavaModifiers(flg, false) + retType + " " + mname + "(" + paramsStr + ") {\n";
                                decompileCodeItemToJava(data, fsize, m, codeOff, out);
                                out += "    }\n\n";
                            }
                        }
                    };
                    emitMethods(dmCnt);
                    emitMethods(vmCnt);
                }
            }
            out += "}\n";
            break;
        }
    }

    munmap(mapped, fsize);
    close(fd);
    if (!found || !isValidJniUtf8(out.c_str(), out.size())) return nullptr;
    return env->NewStringUTF(out.c_str());
}


// ============================================================================
// 模块七：SDNative v4.6 原生 AArch64 / ARM32 指令编码器（用于 SO 改指令）
// ============================================================================
static std::string trimUpperStr(const std::string& s) {
    size_t a = 0, b = s.size();
    while (a < b && (s[a] == ' ' || s[a] == '\t' || s[a] == '\r' || s[a] == '\n')) ++a;
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\r' || s[b - 1] == '\n')) --b;
    std::string out = s.substr(a, b - a);
    for (char& c : out) {
        if (c >= 'a' && c <= 'z') c = (char)(c - 'a' + 'A');
    }
    return out;
}

static bool parseImm64(std::string tok, int64_t& outVal) {
    tok = trimUpperStr(tok);
    if (!tok.empty() && tok[0] == '#') tok = trimUpperStr(tok.substr(1));
    if (tok.empty()) return false;
    bool neg = false;
    if (tok[0] == '-') { neg = true; tok = tok.substr(1); }
    else if (tok[0] == '+') { tok = tok.substr(1); }
    if (tok.empty()) return false;
    char* endp = nullptr;
    uint64_t v = 0;
    if (tok.rfind("0X", 0) == 0) {
        v = strtoull(tok.c_str() + 2, &endp, 16);
    } else {
        v = strtoull(tok.c_str(), &endp, 10);
    }
    if (endp == nullptr || *endp != '\0') return false;
    outVal = neg ? -(int64_t)v : (int64_t)v;
    return true;
}

static bool parseA64Reg(std::string tok, bool& is64, int& regNum, bool allowSp = false) {
    tok = trimUpperStr(tok);
    if (tok == "XZR") { is64 = true; regNum = 31; return true; }
    if (tok == "WZR") { is64 = false; regNum = 31; return true; }
    if (allowSp && tok == "SP") { is64 = true; regNum = 31; return true; }
    if (allowSp && tok == "WSP") { is64 = false; regNum = 31; return true; }
    if (tok == "LR") { is64 = true; regNum = 30; return true; }
    if (tok.size() < 2) return false;
    if (tok[0] == 'X') is64 = true;
    else if (tok[0] == 'W') is64 = false;
    else return false;
    char* endp = nullptr;
    long r = strtol(tok.c_str() + 1, &endp, 10);
    if (endp == nullptr || *endp != '\0' || r < 0 || r > 30) return false;
    regNum = (int)r;
    return true;
}

static bool parseArm32Reg(std::string tok, int& regNum) {
    tok = trimUpperStr(tok);
    if (tok == "SP") { regNum = 13; return true; }
    if (tok == "LR") { regNum = 14; return true; }
    if (tok == "PC") { regNum = 15; return true; }
    if (tok == "FP") { regNum = 11; return true; }
    if (tok == "IP") { regNum = 12; return true; }
    if (tok.size() < 2 || tok[0] != 'R') return false;
    char* endp = nullptr;
    long r = strtol(tok.c_str() + 1, &endp, 10);
    if (endp == nullptr || *endp != '\0' || r < 0 || r > 15) return false;
    regNum = (int)r;
    return true;
}

static std::vector<std::string> splitAsmArgs(const std::string& s) {
    std::vector<std::string> out;
    std::string cur;
    int bracket = 0;
    for (char c : s) {
        if (c == '[') ++bracket;
        else if (c == ']' && bracket > 0) --bracket;
        if (c == ',' && bracket == 0) {
            out.push_back(trimUpperStr(cur));
            cur.clear();
        } else {
            cur.push_back(c);
        }
    }
    if (!cur.empty()) out.push_back(trimUpperStr(cur));
    return out;
}

static bool encodeArm32Imm(uint32_t val, uint32_t& outImm12) {
    for (uint32_t rot = 0; rot < 16; ++rot) {
        uint32_t r = (rot * 2);
        uint32_t rotated = (r == 0) ? val : ((val << r) | (val >> (32 - r)));
        if (rotated <= 0xFFU) {
            outImm12 = (rot << 8) | rotated;
            return true;
        }
    }
    return false;
}

static bool assembleAArch64Native(const std::string& asmText, uint64_t vaddr, uint32_t& outInsn) {
    std::string u = trimUpperStr(asmText);
    if (u.empty()) return false;
    if (u == "NOP") { outInsn = 0xD503201FU; return true; }
    if (u == "RET") { outInsn = 0xD65F03C0U; return true; }
    if (u.rfind(".WORD ", 0) == 0) {
        int64_t v = 0;
        if (!parseImm64(u.substr(6), v)) return false;
        outInsn = (uint32_t)v;
        return true;
    }
    if (u.rfind("0X", 0) == 0) {
        int64_t v = 0;
        if (!parseImm64(u, v)) return false;
        outInsn = (uint32_t)v;
        return true;
    }

    size_t sp = u.find_first_of(" \t");
    std::string op = (sp == std::string::npos) ? u : u.substr(0, sp);
    std::string rest = (sp == std::string::npos) ? "" : trimUpperStr(u.substr(sp + 1));
    auto args = splitAsmArgs(rest);

    if ((op == "BRK" || op == "HLT") && args.size() == 1) {
        int64_t imm = 0;
        if (!parseImm64(args[0], imm) || imm < 0 || imm > 0xFFFF) return false;
        uint32_t base = (op == "BRK") ? 0xD4200000U : 0xD4400000U;
        outInsn = base | ((uint32_t)imm << 5);
        return true;
    }
    if ((op == "BR" || op == "BLR" || op == "RET") && args.size() == 1) {
        bool is64 = false; int rn = 0;
        if (!parseA64Reg(args[0], is64, rn) || !is64 || rn == 31) return false;
        uint32_t base = (op == "BR") ? 0xD61F0000U : (op == "BLR" ? 0xD63F0000U : 0xD65F0000U);
        outInsn = base | ((uint32_t)rn << 5);
        return true;
    }
    if ((op == "B" || op == "BL") && args.size() == 1) {
        int64_t target = 0;
        if (!parseImm64(args[0], target)) return false;
        int64_t delta = target - (int64_t)vaddr;
        if ((delta & 3LL) != 0) return false;
        int64_t imm26 = delta >> 2;
        if (imm26 < -(1LL << 25) || imm26 >= (1LL << 25)) return false;
        outInsn = ((op == "BL") ? 0x94000000U : 0x14000000U) | ((uint32_t)imm26 & 0x03FFFFFFU);
        return true;
    }
    if (op.rfind("B.", 0) == 0 && args.size() == 1) {
        std::string cc = op.substr(2);
        int cond = -1;
        if (cc == "EQ") cond = 0; else if (cc == "NE") cond = 1;
        else if (cc == "CS" || cc == "HS") cond = 2; else if (cc == "CC" || cc == "LO") cond = 3;
        else if (cc == "MI") cond = 4; else if (cc == "PL") cond = 5;
        else if (cc == "VS") cond = 6; else if (cc == "VC") cond = 7;
        else if (cc == "HI") cond = 8; else if (cc == "LS") cond = 9;
        else if (cc == "GE") cond = 10; else if (cc == "LT") cond = 11;
        else if (cc == "GT") cond = 12; else if (cc == "LE") cond = 13;
        else if (cc == "AL") cond = 14;
        if (cond < 0) return false;
        int64_t target = 0;
        if (!parseImm64(args[0], target)) return false;
        int64_t delta = target - (int64_t)vaddr;
        if ((delta & 3LL) != 0) return false;
        int64_t imm19 = delta >> 2;
        if (imm19 < -(1LL << 18) || imm19 >= (1LL << 18)) return false;
        outInsn = 0x54000000U | (((uint32_t)imm19 & 0x7FFFFU) << 5) | (uint32_t)cond;
        return true;
    }
    if ((op == "CBZ" || op == "CBNZ") && args.size() == 2) {
        bool is64 = false; int rt = 0;
        if (!parseA64Reg(args[0], is64, rt)) return false;
        int64_t target = 0;
        if (!parseImm64(args[1], target)) return false;
        int64_t delta = target - (int64_t)vaddr;
        if ((delta & 3LL) != 0) return false;
        int64_t imm19 = delta >> 2;
        if (imm19 < -(1LL << 18) || imm19 >= (1LL << 18)) return false;
        uint32_t base = (is64 ? 0xB4000000U : 0x34000000U) | ((op == "CBNZ") ? 0x01000000U : 0U);
        outInsn = base | (((uint32_t)imm19 & 0x7FFFFU) << 5) | (uint32_t)rt;
        return true;
    }
    if ((op == "MOV" || op == "MOVZ" || op == "MOVN" || op == "MOVK") && (args.size() == 2 || args.size() == 3)) {
        bool rd64 = false; int rd = 0;
        if (!parseA64Reg(args[0], rd64, rd)) return false;
        if (op == "MOV" && args.size() == 2) {
            bool rm64 = false; int rm = 0;
            if (parseA64Reg(args[1], rm64, rm)) {
                if (rd64 != rm64) return false;
                uint32_t base = rd64 ? 0xAA0003E0U : 0x2A0003E0U;
                outInsn = base | ((uint32_t)rm << 16) | (uint32_t)rd;
                return true;
            }
        }
        int64_t imm = 0;
        if (!parseImm64(args[1], imm) || imm < 0 || imm > 0xFFFF) return false;
        uint32_t hw = 0;
        if (args.size() == 3) {
            if (args[2].rfind("LSL", 0) != 0) return false;
            int64_t sh = 0;
            if (!parseImm64(args[2].substr(3), sh)) return false;
            if (sh != 0 && sh != 16 && sh != 32 && sh != 48) return false;
            if (!rd64 && sh >= 32) return false;
            hw = (uint32_t)(sh / 16);
        }
        uint32_t opc = (op == "MOVN") ? 0x12800000U : (op == "MOVK" ? 0x72800000U : 0x52800000U);
        if (rd64) opc |= 0x80000000U;
        outInsn = opc | (hw << 21) | ((uint32_t)imm << 5) | (uint32_t)rd;
        return true;
    }
    if ((op == "ADD" || op == "SUB") && args.size() == 3) {
        bool rd64 = false, rn64 = false; int rd = 0, rn = 0;
        if (!parseA64Reg(args[0], rd64, rd, true) || !parseA64Reg(args[1], rn64, rn, true)) return false;
        if (rd64 != rn64) return false;
        int64_t imm = 0;
        if (parseImm64(args[2], imm)) {
            if (imm < 0 || imm > 0xFFF) return false;
            uint32_t base = (op == "ADD") ? (rd64 ? 0x91000000U : 0x11000000U) : (rd64 ? 0xD1000000U : 0x51000000U);
            outInsn = base | ((uint32_t)imm << 10) | ((uint32_t)rn << 5) | (uint32_t)rd;
            return true;
        }
        bool rm64 = false; int rm = 0;
        if (parseA64Reg(args[2], rm64, rm) && rm64 == rd64 && rn != 31 && rd != 31) {
            uint32_t base = (op == "ADD") ? (rd64 ? 0x8B000000U : 0x0B000000U) : (rd64 ? 0xCB000000U : 0x4B000000U);
            outInsn = base | ((uint32_t)rm << 16) | ((uint32_t)rn << 5) | (uint32_t)rd;
            return true;
        }
        return false;
    }
    if (op == "CMP" && args.size() == 2) {
        bool rn64 = false; int rn = 0;
        if (!parseA64Reg(args[0], rn64, rn, true)) return false;
        int64_t imm = 0;
        if (parseImm64(args[1], imm)) {
            if (imm < 0 || imm > 0xFFF) return false;
            uint32_t base = rn64 ? 0xF100001FU : 0x7100001FU;
            outInsn = base | ((uint32_t)imm << 10) | ((uint32_t)rn << 5);
            return true;
        }
        bool rm64 = false; int rm = 0;
        if (parseA64Reg(args[1], rm64, rm) && rm64 == rn64) {
            uint32_t base = rn64 ? 0xEB00001FU : 0x6B00001FU;
            outInsn = base | ((uint32_t)rm << 16) | ((uint32_t)rn << 5);
            return true;
        }
        return false;
    }
    if ((op == "LDR" || op == "STR") && args.size() == 2) {
        bool rt64 = false; int rt = 0;
        if (!parseA64Reg(args[0], rt64, rt)) return false;
        std::string mem = args[1];
        if (mem.size() < 4 || mem.front() != '[' || mem.back() != ']') return false;
        auto margs = splitAsmArgs(mem.substr(1, mem.size() - 2));
        if (margs.empty() || margs.size() > 2) return false;
        bool rn64 = false; int rn = 0;
        if (!parseA64Reg(margs[0], rn64, rn, true) || !rn64) return false;
        int64_t imm = 0;
        if (margs.size() == 2 && !parseImm64(margs[1], imm)) return false;
        int scale = rt64 ? 8 : 4;
        if (imm < 0 || (imm % scale) != 0) return false;
        int64_t imm12 = imm / scale;
        if (imm12 > 0xFFF) return false;
        uint32_t base = rt64 ? (op == "LDR" ? 0xF9400000U : 0xF9000000U)
                             : (op == "LDR" ? 0xB9400000U : 0xB9000000U);
        outInsn = base | ((uint32_t)imm12 << 10) | ((uint32_t)rn << 5) | (uint32_t)rt;
        return true;
    }
    return false;
}

static bool assembleArm32Native(const std::string& asmText, uint64_t vaddr, uint32_t& outInsn) {
    std::string u = trimUpperStr(asmText);
    if (u.empty()) return false;
    if (u == "NOP") { outInsn = 0xE320F000U; return true; }
    if (u == "RET" || u == "BX LR") { outInsn = 0xE12FFF1EU; return true; }
    if (u.rfind(".WORD ", 0) == 0) {
        int64_t v = 0;
        if (!parseImm64(u.substr(6), v)) return false;
        outInsn = (uint32_t)v;
        return true;
    }
    if (u.rfind("0X", 0) == 0) {
        int64_t v = 0;
        if (!parseImm64(u, v)) return false;
        outInsn = (uint32_t)v;
        return true;
    }

    size_t sp = u.find_first_of(" \t");
    std::string op = (sp == std::string::npos) ? u : u.substr(0, sp);
    std::string rest = (sp == std::string::npos) ? "" : trimUpperStr(u.substr(sp + 1));
    auto args = splitAsmArgs(rest);

    if (op == "BKPT" && args.size() == 1) {
        int64_t imm = 0;
        if (!parseImm64(args[0], imm) || imm < 0 || imm > 0xFFFF) return false;
        outInsn = 0xE1200070U | (((uint32_t)imm & 0xFFF0U) << 4) | ((uint32_t)imm & 0xFU);
        return true;
    }
    if (op == "BX" && args.size() == 1) {
        int rm = 0;
        if (!parseArm32Reg(args[0], rm)) return false;
        outInsn = 0xE12FFF10U | (uint32_t)rm;
        return true;
    }
    if ((op == "B" || op == "BL" || op == "BEQ" || op == "BNE" || op == "BLT" || op == "BLE" || op == "BGT" || op == "BGE") && args.size() == 1) {
        uint32_t cond = 0xEU;
        bool isLink = (op == "BL");
        if (op == "BEQ") cond = 0x0U; else if (op == "BNE") cond = 0x1U;
        else if (op == "BGE") cond = 0xAU; else if (op == "BLT") cond = 0xBU;
        else if (op == "BGT") cond = 0xCU; else if (op == "BLE") cond = 0xDU;
        int64_t target = 0;
        if (!parseImm64(args[0], target)) return false;
        int64_t delta = target - ((int64_t)vaddr + 8LL);
        if ((delta & 3LL) != 0) return false;
        int64_t imm24 = delta >> 2;
        if (imm24 < -(1LL << 23) || imm24 >= (1LL << 23)) return false;
        outInsn = (cond << 28) | (isLink ? 0x0B000000U : 0x0A000000U) | ((uint32_t)imm24 & 0x00FFFFFFU);
        return true;
    }
    if ((op == "MOV" || op == "MVN") && args.size() == 2) {
        int rd = 0, rm = 0;
        if (!parseArm32Reg(args[0], rd)) return false;
        if (parseArm32Reg(args[1], rm)) {
            uint32_t opc = (op == "MOV") ? 0xE1A00000U : 0xE1E00000U;
            outInsn = opc | ((uint32_t)rd << 12) | (uint32_t)rm;
            return true;
        }
        int64_t imm = 0; uint32_t imm12 = 0;
        if (!parseImm64(args[1], imm) || imm < 0 || !encodeArm32Imm((uint32_t)imm, imm12)) return false;
        uint32_t opc = (op == "MOV") ? 0xE3A00000U : 0xE3E00000U;
        outInsn = opc | ((uint32_t)rd << 12) | imm12;
        return true;
    }
    if ((op == "ADD" || op == "SUB") && args.size() == 3) {
        int rd = 0, rn = 0, rm = 0;
        if (!parseArm32Reg(args[0], rd) || !parseArm32Reg(args[1], rn)) return false;
        if (parseArm32Reg(args[2], rm)) {
            uint32_t opc = (op == "ADD") ? 0xE0800000U : 0xE0400000U;
            outInsn = opc | ((uint32_t)rn << 16) | ((uint32_t)rd << 12) | (uint32_t)rm;
            return true;
        }
        int64_t imm = 0; uint32_t imm12 = 0;
        if (!parseImm64(args[2], imm) || imm < 0 || !encodeArm32Imm((uint32_t)imm, imm12)) return false;
        uint32_t opc = (op == "ADD") ? 0xE2800000U : 0xE2400000U;
        outInsn = opc | ((uint32_t)rn << 16) | ((uint32_t)rd << 12) | imm12;
        return true;
    }
    if (op == "CMP" && args.size() == 2) {
        int rn = 0, rm = 0;
        if (!parseArm32Reg(args[0], rn)) return false;
        if (parseArm32Reg(args[1], rm)) {
            outInsn = 0xE1500000U | ((uint32_t)rn << 16) | (uint32_t)rm;
            return true;
        }
        int64_t imm = 0; uint32_t imm12 = 0;
        if (!parseImm64(args[1], imm) || imm < 0 || !encodeArm32Imm((uint32_t)imm, imm12)) return false;
        outInsn = 0xE3500000U | ((uint32_t)rn << 16) | imm12;
        return true;
    }
    if ((op == "LDR" || op == "STR") && args.size() == 2) {
        int rt = 0, rn = 0;
        if (!parseArm32Reg(args[0], rt)) return false;
        std::string mem = args[1];
        if (mem.size() < 4 || mem.front() != '[' || mem.back() != ']') return false;
        auto margs = splitAsmArgs(mem.substr(1, mem.size() - 2));
        if (margs.empty() || margs.size() > 2 || !parseArm32Reg(margs[0], rn)) return false;
        int64_t imm = 0;
        if (margs.size() == 2 && !parseImm64(margs[1], imm)) return false;
        if (imm < -4095 || imm > 4095) return false;
        uint32_t uBit = (imm >= 0) ? (1U << 23) : 0U;
        uint32_t absImm = (uint32_t)(imm >= 0 ? imm : -imm);
        uint32_t lBit = (op == "LDR") ? (1U << 20) : 0U;
        outInsn = 0xE5000000U | uBit | lBit | ((uint32_t)rn << 16) | ((uint32_t)rt << 12) | absImm;
        return true;
    }
    return false;
}

JNIEXPORT jlong JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeAssembleInstruction(
    JNIEnv* env, jobject, jboolean isArm64, jstring jasmText, jlong vaddr) {
    if (!jasmText) return -1LL;
    const char* casm = env->GetStringUTFChars(jasmText, nullptr);
    std::string asmText(casm ? casm : "");
    if (casm) env->ReleaseStringUTFChars(jasmText, casm);

    uint32_t insn = 0;
    bool ok = isArm64
        ? assembleAArch64Native(asmText, (uint64_t)vaddr, insn)
        : assembleArm32Native(asmText, (uint64_t)vaddr, insn);
    if (!ok) return -1LL;
    return (jlong)(uint64_t)insn;
}


// ============================================================================
// 模块八：SDNative v4.7 原生系统权限、SELinux 上下文与挂载表解析
// ============================================================================
JNIEXPORT jobjectArray JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeReadMounts(JNIEnv* env, jobject) {
    std::vector<std::string> rows;
    FILE* fp = fopen("/proc/mounts", "r");
    if (fp) {
        char line[1024];
        while (fgets(line, sizeof(line), fp) != nullptr) {
            std::string s(line);
            std::vector<std::string> toks;
            size_t i = 0;
            while (i < s.size() && toks.size() < 4) {
                while (i < s.size() && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) ++i;
                if (i >= s.size()) break;
                size_t j = i;
                while (j < s.size() && s[j] != ' ' && s[j] != '\t' && s[j] != '\n') ++j;
                toks.push_back(s.substr(i, j - i));
                i = j;
            }
            if (toks.size() >= 4) {
                const std::string& dev = toks[0];
                const std::string& mp = toks[1];
                const std::string& fs = toks[2];
                const std::string& opts = toks[3];
                if (mp == "/" || mp == "/system" || mp == "/system_root" || mp == "/vendor" ||
                    mp == "/product" || mp == "/system_ext" || mp == "/odm" || mp == "/data" ||
                    mp == "/storage/emulated") {
                    std::string rw = "ro";
                    if (opts == "rw" || opts.rfind("rw,", 0) == 0 || opts.find(",rw,") != std::string::npos ||
                        (opts.size() >= 3 && opts.compare(opts.size() - 3, 3, ",rw") == 0)) {
                        rw = "rw";
                    }
                    std::string row = mp + "\t" + fs + "\t" + rw + "\t" + dev;
                    if (isValidJniUtf8(row.c_str(), row.size())) {
                        rows.push_back(row);
                    }
                }
            }
        }
        fclose(fp);
    }
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray res = env->NewObjectArray((jsize)rows.size(), strCls, nullptr);
    for (size_t i = 0; i < rows.size(); ++i) {
        jstring js = env->NewStringUTF(rows[i].c_str());
        env->SetObjectArrayElement(res, (jsize)i, js);
        env->DeleteLocalRef(js);
    }
    return res;
}

JNIEXPORT jstring JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeStatPermissions(JNIEnv* env, jobject, jstring jpath) {
    if (!jpath) return nullptr;
    const char* cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
    if (path.empty()) return nullptr;

    struct stat st{};
    if (lstat(path.c_str(), &st) != 0) return nullptr;
    unsigned int modeBits = (unsigned int)(st.st_mode & 07777);

    char xbuf[256]{};
    ssize_t xlen = lgetxattr(path.c_str(), "security.selinux", xbuf, sizeof(xbuf) - 1);
    std::string seCtx = (xlen > 0) ? std::string(xbuf, (size_t)xlen) : "";
    while (!seCtx.empty() && seCtx.back() == '\0') seCtx.pop_back();

    char out[384];
    snprintf(out, sizeof(out), "%04o\t%u\t%u\t%s",
             modeBits, (unsigned int)st.st_uid, (unsigned int)st.st_gid, seCtx.c_str());
    if (!isValidJniUtf8(out, strlen(out))) return nullptr;
    return env->NewStringUTF(out);
}

JNIEXPORT jboolean JNICALL
Java_com_shadiao_manager_tools_SdNativeEngine_nativeChmod(JNIEnv* env, jobject, jstring jpath, jint modeInt) {
    if (!jpath) return JNI_FALSE;
    const char* cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath ? cpath : "");
    if (cpath) env->ReleaseStringUTFChars(jpath, cpath);
    if (path.empty()) return JNI_FALSE;
    return (::chmod(path.c_str(), (mode_t)modeInt) == 0) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"




