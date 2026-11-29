package com.nx.android.data

import org.json.JSONObject
import java.io.File

/**
 * Per-game case profile: `gamespec/<title ID>/` in the player's nx2android folder (left untouched by environment rebuilds).
 *
 * Each file in the profile has its own writer: the App only writes the runtime incident log (events.jsonl, appending one line when an incident occurs),
 * the case subagent writes the case document (spec.md) and patched files (files/ + fix.md). No two writers compete for the same file.
 *
 * Games the player has not requested troubleshooting for have no such directory: the case profile is a product of troubleshooting, not a default component of every game.
 */
object Gamespec {

    /** Three event types: abnormal process exit, runtime rebuild, and startup failure. */
    const val EXIT = "process_exit"
    const val REBUILD = "runtime_rebuild"
    const val LAUNCH_FAILED = "launch_failed"

    /** Log file name. */
    const val EVENTS_FILE = "events.jsonl"

    /** Case document file name (written by the subagent; read-only to the app). */
    const val SPEC_FILE = "spec.md"

    /**
     * Marker for a plan awaiting approval.
     *
     * The subagent writes it after diagnosis (along with the suggested fix); after the player taps "Apply fix", it changes the status to fixed/not fixed.
     * The app reads this marker to decide whether to show the player that button—the app does not write the case profile, only read it.
     *
     * The marker is in English: the entire case profile is in English (it is intended for upstream review).
     */
    const val PLAN_PENDING = "(status: pending approval)"

    /** The plan awaiting approval in that game's case profile: problem, root cause, and suggested fix. */
    data class Plan(
        /** The entry title (the title portion of `### 2026-11-23 cross-chunk copy dropped (status: pending approval)`). */
        val headline: String,
        /** Root cause. */
        val cause: String,
        /** Suggested fix. */
        val fix: String,
    )

    /** Case-profile folder for that game; do not use the returned folder when [titleId] is empty (the game cannot be identified). */
    fun dir(nxHome: File, titleId: String): File = File(File(nxHome, "gamespec"), titleId)

    /**
     * Append one incident (time, type, details). Append only: existing lines remain unchanged and later entries follow them.
     * If writing fails, leave it be—recording an incident should not itself cause a failure.
     */
    fun appendEvent(
        nxHome: File,
        titleId: String,
        kind: String,
        detail: String = "",
        at: Long = System.currentTimeMillis(),
    ) {
        if (titleId.isBlank()) return
        val line = JSONObject().apply {
            put("ts", at)
            put("kind", kind)
            if (detail.isNotBlank()) put("detail", detail.take(300))
        }.toString()
        runCatching {
            val dir = dir(nxHome, titleId)
            dir.mkdirs()
            File(dir, EVENTS_FILE).appendText(line + "\n")
        }
    }

    /** Incident log for a game (one event per line, in chronological order); empty if it cannot be read (no case exists). */
    fun events(nxHome: File, titleId: String): List<JSONObject> {
        val file = File(dir(nxHome, titleId), EVENTS_FILE)
        if (!file.isFile) return emptyList()
        val out = mutableListOf<JSONObject>()
        runCatching {
            file.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                runCatching { JSONObject(line) }.getOrNull()?.let { out.add(it) }
            }
        }
        return out
    }

    /**
     * The plan awaiting approval in that game's case profile: the entry written by the subagent after diagnosis.
     *
     * None if there is none (no case exists, or its fix has already been applied). The app only reads the case profile and never writes it.
     */
    fun pendingPlan(caseDir: File): Plan? {
        val spec = File(caseDir, SPEC_FILE)
        if (!spec.isFile) return null
        val text = runCatching { spec.readText() }.getOrNull() ?: return null
        return parsePlan(text)
    }

    /**
     * The most recently modified game case profile: the one behind "Fixed—try it now" on the panel.
     *
     * The most recently written case profile is the game just troubleshot (it only counts once the subagent finishes spec.md).
     */
    fun recentCaseDir(nxHome: File): File? {
        val root = File(nxHome, "gamespec")
        val dirs = runCatching { root.listFiles()?.filter { it.isDirectory } }.getOrNull() ?: return null
        return dirs
            .filter { File(it, SPEC_FILE).isFile }
            .maxByOrNull { runCatching { File(it, SPEC_FILE).lastModified() }.getOrDefault(0L) }
    }

    /** The last plan awaiting approval in the case profile (parsed from the body of spec.md). */
    fun parsePlan(text: String): Plan? {
        var plan: Plan? = null
        var headline = ""
        var cause = ""
        var fix = ""
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("### ")) {
                // An entry has ended: if it carries the pending-approval marker, it is a plan (a later entry overrides an earlier one).
                if (headline.contains(PLAN_PENDING)) {
                    plan = Plan(headline.substringBefore(PLAN_PENDING).trim(), cause, fix)
                }
                headline = line.removePrefix("### ").trim()
                cause = ""
                fix = ""
                continue
            }
            if (headline.isBlank()) continue
            when {
                line.startsWith("Cause:") -> cause = line.removePrefix("Cause:").trim()
                line.startsWith("Proposed fix:") -> fix = line.removePrefix("Proposed fix:").trim()
                line.startsWith("Fix:") && fix.isBlank() -> fix = line.removePrefix("Fix:").trim()
            }
        }
        if (headline.contains(PLAN_PENDING)) {
            plan = Plan(headline.substringBefore(PLAN_PENDING).trim(), cause, fix)
        }
        return plan?.takeIf { it.headline.isNotBlank() }
    }

    /**
     * The latest entry in the case-profile timeline: progress recorded by the case subagent itself.
     *
     * It is the player-visible progress channel—the subagent appends a line to the timeline while working, and this reads it out,
     * so the player does not have to ask "How is it going?".
     */
    fun latestTimeline(caseDir: File): String? {
        val spec = File(caseDir, SPEC_FILE)
        if (!spec.isFile) return null
        val text = runCatching { spec.readText() }.getOrNull() ?: return null
        return latestTimelineOf(text)
    }

    /** The last line in the body timeline (none if absent). */
    fun latestTimelineOf(text: String): String? {
        var inTimeline = false
        var latest: String? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("## ")) {
                inTimeline = line.equals("## Timeline", ignoreCase = true)
                continue
            }
            if (inTimeline && line.startsWith("- ")) latest = line.removePrefix("- ").trim()
        }
        return latest
    }

}
