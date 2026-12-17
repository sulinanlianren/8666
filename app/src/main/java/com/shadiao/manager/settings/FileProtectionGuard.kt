package com.shadiao.manager.settings

object FileProtectionGuard {

    val CRITICAL_SYSTEM_PATHS: Set<String> = setOf(
        "/",
        "/storage",
        "/storage/emulated",
        "/storage/emulated/0",
        "/sdcard",
        "/system",
        "/data",
        "/vendor",
        "/product",
        "/etc"
    )

    fun normalizePath(path: String): String {
        val trimmed = path.trim()
        if (trimmed == "/") return "/"
        return trimmed.trimEnd('/')
    }

    fun isProtected(
        path: String,
        userProtectedPaths: Set<String>,
        protectionEnabled: Boolean = true
    ): Boolean {
        if (!protectionEnabled) return false
        val norm = normalizePath(path)
        if (norm.isEmpty()) return false
        if (norm in CRITICAL_SYSTEM_PATHS) return true

        val normalizedProtected = userProtectedPaths.asSequence()
            .map { normalizePath(it) }
            .filter { it.isNotEmpty() }
            .toList()

        for (p in normalizedProtected) {
            if (norm == p) return true
            // Block deleting an ancestor directory that contains a protected item
            if (norm == "/" || p.startsWith("$norm/")) return true
        }
        return false
    }

    fun findBlockedPaths(
        paths: List<String>,
        userProtectedPaths: Set<String>,
        protectionEnabled: Boolean = true
    ): List<String> {
        if (!protectionEnabled) return emptyList()
        return paths.filter { isProtected(it, userProtectedPaths, protectionEnabled = true) }
    }

    fun isValidPin(pin: String): Boolean {
        return pin.length in 4..8 && pin.all { it.isDigit() }
    }
}
