package com.nx.android.agent

import org.json.JSONObject

/**
 * One usage record: the four token components and what it cost.
 *
 * All numbers come from the engine—it records a `usage` entry for each response; the App only adds
 * them up and never estimates them itself.
 */
data class AgentTokenUsage(
    /** Sent in (the portion not served from cache). */
    val input: Long = 0L,
    /** Generated. */
    val output: Long = 0L,
    /** Read back from cache. */
    val cacheRead: Long = 0L,
    /** Written to cache. */
    val cacheWrite: Long = 0L,
    /** Cost in US dollars. Models without pricing report 0. */
    val cost: Double = 0.0,
) {
    /** Sum of the four components: total tokens. */
    val total: Long get() = input + output + cacheRead + cacheWrite

    /** Nothing was spent. */
    val empty: Boolean get() = total == 0L && cost == 0.0

    /** Add two records—the only arithmetic the App does. */
    operator fun plus(other: AgentTokenUsage) = AgentTokenUsage(
        input = input + other.input,
        output = output + other.output,
        cacheRead = cacheRead + other.cacheRead,
        cacheWrite = cacheWrite + other.cacheWrite,
        cost = cost + other.cost,
    )
}

/**
 * Usage recorded by the engine for one response: the four components and cost.
 *
 * Cost is in `cost.total` (calculated by the engine using each provider's pricing); models without
 * pricing report 0.
 */
fun tokenUsageOf(usage: JSONObject?): AgentTokenUsage {
    if (usage == null) return AgentTokenUsage()
    return AgentTokenUsage(
        input = usage.optLong("input", 0L),
        output = usage.optLong("output", 0L),
        cacheRead = usage.optLong("cacheRead", 0L),
        cacheWrite = usage.optLong("cacheWrite", 0L),
        cost = usage.optJSONObject("cost")?.optDouble("total", 0.0) ?: 0.0,
    )
}

/**
 * The engine's ledger (`get_session_stats`'s `data`): aggregate usage and cost for the whole session.
 *
 * This is the engine's own accounting and includes history that has already been compacted—restarting
 * the App does not lose any of it.
 */
fun sessionUsageOf(data: JSONObject?): AgentTokenUsage {
    if (data == null) return AgentTokenUsage()
    val tokens = data.optJSONObject("tokens")
    return AgentTokenUsage(
        input = tokens?.optLong("input", 0L) ?: 0L,
        output = tokens?.optLong("output", 0L) ?: 0L,
        cacheRead = tokens?.optLong("cacheRead", 0L) ?: 0L,
        cacheWrite = tokens?.optLong("cacheWrite", 0L) ?: 0L,
        cost = data.optDouble("cost", 0.0),
    )
}

/**
 * Usage for one run's own responses: the sum of each response's `usage`.
 *
 * Only responses carry usage—tool results and user messages do not.
 */
fun usageOfMessages(messages: List<JSONObject>): AgentTokenUsage =
    messages.fold(AgentTokenUsage()) { acc, message ->
        if (message.optString("role") != "assistant") acc
        else acc + tokenUsageOf(message.optJSONObject("usage"))
    }

/**
 * Usage so far for the active run: the responses in the tail after the last user message.
 *
 * The tail contains only the last segment (last 200 entries / 128 KB), so this is the amount recorded
 * so far—read it again after the run finishes to get the complete total.
 */
fun usageOfRunning(messages: List<JSONObject>): AgentTokenUsage {
    var start = 0
    for (index in messages.indices) {
        if (messages[index].optString("role") == "user") start = index + 1
    }
    return usageOfMessages(messages.drop(start))
}
