package com.nx.android.feature.faq

import android.content.Context
import com.nx.android.data.AppLocale
import org.json.JSONArray

/** One Q&A: both the question and answer are plain text (content is in an assets JSON, not in code or resources). */
data class FaqEntry(val question: String, val answer: String)

/** A group of Q&A entries: [key] is stable (tests use it to align the two files), while [title] and the Q&A are localized. */
data class FaqGroup(val key: String, val title: String, val entries: List<FaqEntry>)

/**
 * FAQ content.
 *
 * The content is data: `assets/nx2a/agent/workspace/knowledge/faq_zh.json` and
 * `faq_en.json`, with paired Q&A entries. Change content in JSON, not code; the page selects a file based on the app's UI language.
 *
 * These files live in the agent's asset tree because the assistant reads the same content: it answers players' how-to questions,
 * and a single source prevents the two sides from disagreeing (the help page changes while the assistant still has old information).
 */
object FaqContent {

    /** Content file: the player's selected language; when following the system, use the phone's own language. */
    fun fileFor(mode: AppLocale.Mode, deviceLanguage: String): String =
        when (mode) {
            AppLocale.Mode.ZH -> "nx2a/agent/workspace/knowledge/faq_zh.json"
            AppLocale.Mode.EN -> "nx2a/agent/workspace/knowledge/faq_en.json"
            AppLocale.Mode.SYSTEM ->
                if (deviceLanguage == "zh") "nx2a/agent/workspace/knowledge/faq_zh.json"
                else "nx2a/agent/workspace/knowledge/faq_en.json"
        }

    /**
     * Read and parse that content.
     *
     * If it cannot be read or is malformed, return an empty list: the page still opens normally
     * (the GitHub card is still shown) and does not crash because of a content-file problem.
     */
    fun load(context: Context, path: String): List<FaqGroup> = runCatching {
        context.assets.open(path).bufferedReader().use { parse(it.readText()) }
    }.getOrDefault(emptyList())

    /** Parse: text → groups. Empty text or invalid JSON returns an empty list without throwing. */
    fun parse(json: String): List<FaqGroup> = runCatching {
        val array = JSONArray(json)
        val groups = ArrayList<FaqGroup>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val items = obj.optJSONArray("items")
            val entries = ArrayList<FaqEntry>(items?.length() ?: 0)
            if (items != null) {
                for (j in 0 until items.length()) {
                    val item = items.optJSONObject(j) ?: continue
                    val q = item.optString("q").trim()
                    val a = item.optString("a").trim()
                    // An incomplete Q&A is not a Q&A: skip it rather than show the player half an entry.
                    if (q.isEmpty() || a.isEmpty()) continue
                    entries.add(FaqEntry(q, a))
                }
            }
            groups.add(FaqGroup(obj.optString("group"), obj.optString("title"), entries))
        }
        groups
    }.getOrDefault(emptyList())
}
