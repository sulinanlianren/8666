package com.shadiao.manager.tools

/**
 * Pure-Kotlin parser for Android `dumpsys activity` / `dumpsys window` top Activity output (#8).
 */
object ActivityRecordParser {

    data class TopActivityInfo(
        val packageName: String,
        val activityName: String,
        val timestampMs: Long = System.currentTimeMillis()
    ) {
        val fullComponent: String get() = "$packageName/$activityName"
    }

    private val componentRegex = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/([a-zA-Z0-9_.$]+)""")

    private val priorityLineMarkers = listOf(
        "topResumedActivity=",
        "mResumedActivity:",
        "ResumedActivity:",
        "mCurrentFocus=",
        "mFocusedApp="
    )

    fun parseTopActivity(dumpsysOutput: String, timestampMs: Long = System.currentTimeMillis()): TopActivityInfo? {
        if (dumpsysOutput.isBlank()) return null
        val lines = dumpsysOutput.lineSequence()
        for (marker in priorityLineMarkers) {
            for (rawLine in lines) {
                if (rawLine.contains(marker)) {
                    val parsed = extractComponent(rawLine, timestampMs)
                    if (parsed != null) return parsed
                }
            }
        }
        // Fallback: any line containing ActivityRecord{...}
        for (rawLine in dumpsysOutput.lineSequence()) {
            if (rawLine.contains("ActivityRecord{")) {
                val parsed = extractComponent(rawLine, timestampMs)
                if (parsed != null) return parsed
            }
        }
        return null
    }

    fun extractComponent(line: String, timestampMs: Long = System.currentTimeMillis()): TopActivityInfo? {
        val match = componentRegex.find(line) ?: return null
        val pkg = match.groupValues[1]
        val rawAct = match.groupValues[2]
        val fullAct = if (rawAct.startsWith(".")) "$pkg$rawAct" else rawAct
        return TopActivityInfo(packageName = pkg, activityName = fullAct, timestampMs = timestampMs)
    }
}
