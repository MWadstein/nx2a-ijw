package com.nx.android.agent.env

import android.util.Log
import com.nx.android.BuildConfig
import com.nx.android.agent.AgentChat
import com.nx.android.agent.AgentEngineMissingException
import com.nx.android.agent.AgentEvent
import com.nx.android.agent.AgentFailure
import com.nx.android.agent.AgentHistory
import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentModelConfig
import com.nx.android.agent.AgentSubagentCallParser
import com.nx.android.agent.AgentTokenUsage
import com.nx.android.agent.AgentToolCard
import com.nx.android.agent.AgentToolState
import com.nx.android.agent.sessionUsageOf
import com.nx.android.agent.runtime.AgentEngineStore
import com.nx.android.agent.runtime.AgentExtensions
import com.nx.android.agent.runtime.AgentSessionStore
import com.nx.android.agent.runtime.AgentSettingsStore
import com.nx.android.agent.runtime.AgentWorkspace
import com.nx.android.agent.runtime.composeTurn
import com.nx.android.agent.runtime.deviceState
import com.nx.android.agent.tools.AgentTools
import com.nx.android.domain.environment.GuestProcessLauncher
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The assistant's strong tier: the panel's own [AgentChat] face on the pi process (ADR-009).
 *
 * pi lives in the guest as a long-lived `--mode rpc` subprocess speaking JSONL over stdio; this
 * class is only the adapter. The event stream maps straight onto the events the panel already
 * renders — text deltas stream, tool calls show as cards, `agent_settled` closes the turn — so
 * the UI treats the two tiers exactly alike.
 *
 * The session store is shared with the light tier: a conversation followed across engines keeps
 * one rendered history, though each engine only knows the turns it answered itself.
 */
@Singleton
class PiAgentChat @Inject constructor(
    private val guest: GuestProcessLauncher,
    private val proxy: GuestProxy,
    private val settings: AgentSettingsStore,
    private val tools: AgentTools,
    private val workspace: AgentWorkspace,
    private val sessionStore: AgentSessionStore,
    private val catalog: PiSessionCatalog,
    private val engine: AgentEngineStore,
) : AgentChat {

    private companion object {
        const val TAG = "nx2a-agent-pi"
        const val DEVICE_STATE_CHARS = 600
        /** Cap on waiting for the engine to report idle after an abort: until it answers, tail events are still in flight. */
        const val ABORT_ACK_TIMEOUT_MS = 3_000L

        /** Wait for the triager to settle the leftovers on the bus: only when it is done does a new turn start. */
        const val BARRIER_TIMEOUT_MS = 2_000L

        /** Cap on how long one RPC command waits for its reply. */
        const val RPC_TIMEOUT_MS = 8_000L

        /** Title for a new session: the first few characters of the player's first message. */
        const val TITLE_CHARS = 16
    }

    @Volatile private var process: Process? = null
    @Volatile private var lineBus: Channel<BusItem>? = null
    @Volatile private var rpcBus: Channel<String>? = null
    @Volatile private var builtFor: String? = null

    /** Lock for writing commands to the engine: two commands must never interleave half a line. */
    private val writeLock = Any()

    /** Request id: the token that ties a command to its reply. */
    private var requestSeq: Long = 0L

    /** The last history read (the API needs it), plus the most recently confirmed session file (used to name new sessions). */
    private var loadedMessages: List<AgentMessage> = emptyList()
    private var lastSessionFile: String? = null

    /** An abort is in flight: before the next turn starts, wait for the engine to confirm it has gone idle. */
    @Volatile private var abortPending: Boolean = false

    /** The session's context occupancy and its model's window; live from the engine, zeroed on switch/new. */
    private var sessionTokens: Long = 0L
    private var sessionWindow: Long = 0L

    /** Cumulative usage for this session: the number from the engine's own ledger (fetched once when reading history, again when the panel opens). */
    @Volatile private var sessionUsage: AgentTokenUsage = AgentTokenUsage()

    /** pi's own session jsonl (from get_state) — the anchor the active pointer holds. */
    private var piSessionFile: String? = null

    /**
     * Out-of-turn events: subagent completion notices, prose the main agent writes outside a turn, context usage.
     *
     * The engine also speaks between turns (when a background subagent finishes it injects a notice into the
     * session, and the main agent then writes a summary) — these events arrive with no turn running, and the
     * app still has to see them.
     */
    private val background = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)

    /** The abort reply: whoever is waiting picks it up here. */
    @Volatile private var abortAck: CompletableDeferred<Unit>? = null

    /** Triage coroutine: the only consumer of the engine bus. */
    private var demuxer: Job? = null

    /** This turn: in-turn events go to its channel, out-of-turn ones to the background stream. */
    @Volatile private var activeTurn: TurnState? = null

    /**
     * Handshake lock between triage and asking.
     *
     * The engine runs one turn at a time; the app's turn is "the first engine turn after the prompt is written
     * out" — triage and the caller must agree on that, not each decide on its own.
     */
    private val routeLock = Any()

    /** The engine's current turn is running. */
    @Volatile private var engineTurnActive = false

    /** Engine turn counter: increments each time a turn finishes (turns count from 0). */
    @Volatile private var engineSettleCount = 0L

    /** Whether the turn the engine is running is the app's turn. */
    @Volatile private var engineTurnIsApp = false

    /** Which engine turn the app's turn is queued as (-1 = none pending). */
    @Volatile private var appTurnIndex = -1L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One item on the bus: a line from the engine, or a fence (wait for triage to drain the lines before it). */
    private sealed interface BusItem {
        data class Line(val text: String) : BusItem
        data class Barrier(val ack: CompletableDeferred<Unit>) : BusItem
    }

    /** Bus event: either something for the app or "this turn has finished". */
    private sealed interface EngineEvent {
        data class For(val event: AgentEvent) : EngineEvent
        data class Settled(val tokens: Long) : EngineEvent
    }

    /** Per-turn state: this turn's event channel, its answer and its accounting. */
    private class TurnState {
        val events = Channel<EngineEvent>(Channel.UNLIMITED)
        val ledger = TurnLedger()
        val answer = StringBuilder()
        @Volatile var settled = false
    }

    /** Triage accounting: how much context this turn used and how many tokens it generated. */
    private class TurnLedger {
        var context: Long = 0L
        var output: Long = 0L
        var endOutput: Long = 0L
        fun reset() { context = 0L; output = 0L; endOutput = 0L }
        val tokens: Long get() = if (output > 0L) output else endOutput
    }

    override val messages: List<AgentMessage> get() = loadedMessages

    override val backgroundEvents: Flow<AgentEvent> get() = background

    /** A hard reset is the new-session semantic: a fresh engine session, empty history, process stays. */
    override fun reset() {
        newSession()
    }

    /**
     * Abort the current turn: drop queued messages, then tell the engine to stop what it is doing.
     *
     * The engine process stays up — the next turn continues on the same context. The command is written from a
     * background thread so the UI is not blocked.
     */
    override fun abort() {
        abortPending = true   // Mark the abort as in flight first: the next turn must wait for the engine's reply before starting
        abortAck = CompletableDeferred()
        Thread({
            writeCommand(JSONObject().put("type", "clear_queue"))
            writeCommand(JSONObject().put("type", "abort"))
            Log.d(TAG, "abort sent")
        }, "pi-abort").apply { isDaemon = true }.start()
    }

    /** A fresh conversation: the engine's context resets; the file itself is created at the first prompt. */
    fun newSession(): String {
        if (process?.isAlive == true) {
            Thread({
                runCatching { writeCommand(JSONObject().put("id", "new-$$").put("type", "new_session")) }
            }, "pi-new-session").apply { isDaemon = true }.start()
        }
        sessionStore.clearActive()
        lastSessionFile = null
        piSessionFile = null
        loadedMessages = emptyList()
        sessionTokens = 0L
        sessionWindow = 0L
        sessionUsage = AgentTokenUsage()
        return ""
    }

    /**
     * Read history (shared by cold start, switching and dropdown selection): bring the engine up → switch to
     * the target session (the pointer's, or the one given) → fetch messages and state. On a fresh process,
     * skipping the switch makes the first turn open a new session file — so always switch before reading.
     */
    override suspend fun history(prefer: String?): Result<AgentHistory> = withContext(Dispatchers.IO) {
        val config = settings.config
        if (!config.configured) return@withContext Result.failure(IllegalStateException("模型还没有配置"))
        if (!engine.installed) return@withContext Result.failure(AgentEngineMissingException())

        val bus = try {
            ensureProcess(config)
        } catch (e: Exception) {
            return@withContext Result.failure(e)
        }
        // Target: explicit (dropdown selection) → the pointer's (only if still on disk) → the most recent one
        val target = prefer
            ?: sessionStore.activePath()?.takeIf { File(it).isFile }
            ?: catalog.list().firstOrNull()?.path
        if (target != null) {
            val switched = rpc(JSONObject().put("type", "switch_session").put("sessionPath", target))
            Log.d(TAG, "switch: ${switched?.optBoolean("success")}")
            if (switched == null) return@withContext Result.failure(IllegalStateException("切换会话没有回话"))
        }

        val state = rpc(JSONObject().put("type", "get_state"))
            ?: return@withContext Result.failure(IllegalStateException("引擎没有回话"))
        val file = state.optJSONObject("data")?.optString("sessionFile").orEmpty()
        val title = state.optJSONObject("data")?.optString("sessionName").orEmpty()

        val stats = rpc(JSONObject().put("type", "get_session_stats"))
        val data = stats?.optJSONObject("data")
        val usage = data?.optJSONObject("contextUsage")
        sessionTokens = usage?.optLong("tokens", 0L) ?: 0L
        sessionWindow = usage?.optLong("contextWindow", 0L) ?: 0L
        // How much this session has cost: the engine ledger's total (the app only displays it)
        sessionUsage = sessionUsageOf(data)
        if (sessionWindow <= 0) {
            state.optJSONObject("data")?.optJSONObject("model")?.optLong("contextWindow")?.takeIf { it > 0 }
                ?.let { sessionWindow = it }
        }

        val raw = rpc(JSONObject().put("type", "get_messages"))
            ?.optJSONObject("data")?.optJSONArray("messages")
            ?: return@withContext Result.failure(IllegalStateException("取不到会话内容"))
        val history = ArrayList<JSONObject>(raw.length())
        for (i in 0 until raw.length()) raw.optJSONObject(i)?.let { history.add(it) }
        loadedMessages = PiHistoryMapper.map(history)
        Log.d(TAG, "messages: ${raw.length()} mapped: ${loadedMessages.size}")

        if (file.isNotBlank()) {
            piSessionFile = file
            lastSessionFile = file
            sessionStore.setActive(file)   // The pointer follows wherever the read actually landed
        }

        Result.success(
            AgentHistory(
                messages = loadedMessages,
                sessionFile = file,
                title = title,
                contextTokens = sessionTokens,
                contextWindow = sessionWindow,
                usage = sessionUsage,
            ),
        )
    }

    /**
     * How much this session has cost so far: the engine ledger's total (pulled when the panel opens, so it is current).
     *
     * The app does not add up the events it received itself — that would undercount after an app restart
     * (the engine's ledger includes history that has already been compacted away).
     */
    override suspend fun usage(): AgentTokenUsage {
        val stats = rpc(JSONObject().put("type", "get_session_stats")) ?: return AgentTokenUsage()
        val usage = sessionUsageOf(stats.optJSONObject("data"))
        sessionUsage = usage
        return usage
    }

    /**
     * Request/response RPC: write the command with a request id and wait for that reply on the reply channel
     * (other lines are not its business). Replies and events travel on two separate channels, so reading
     * history and running a turn can happen at the same time.
     */
    private suspend fun rpc(cmd: JSONObject): JSONObject? {
        val id = "rpc-${++requestSeq}"
        cmd.put("id", id)
        withContext(Dispatchers.IO) { writeCommand(cmd) }
        val replies = rpcBus ?: return null
        return withTimeoutOrNull(RPC_TIMEOUT_MS) {
            for (line in replies) {
                val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (obj.optString("id") == id) return@withTimeoutOrNull obj
            }
            null
        }
    }

    override suspend fun send(userText: String): Flow<AgentEvent> = channelFlow {
        val config = settings.config
        if (!config.configured) { send(AgentEvent.Failed(AgentFailure.NO_KEY)); return@channelFlow }

        val bus = try {
            ensureProcess(config)
        } catch (e: Exception) {
            send(AgentEvent.Failed(classify(e))); return@channelFlow
        }
        // Abort in flight: wait for the engine to say it is idle, so this turn's tail is fully drained
        awaitIdle()
        // Settle the lines still queued on the bus first: they are out-of-turn work (the previous turn's afterword) and must not count as this turn's
        drain(bus)
        // the state ride-along: the model's context window + pi's own session file, for free
        withContext(Dispatchers.IO) {
            writeCommand(JSONObject().put("id", "state-$$").put("type", "get_state"))
        }

        val composed = composeTurn(
            userText,
            workspace.readMemory(),
            deviceState = deviceState(
                BuildConfig.VERSION_NAME,
                tools.libraryStatus(),
                DEVICE_STATE_CHARS,
            ),
        )

        val turn = TurnState()
        synchronized(routeLock) {
            // Which engine turn this one is queued as: behind the current one if the engine is busy, otherwise the next
            appTurnIndex = engineSettleCount + if (engineTurnActive) 1L else 0L
            activeTurn = turn
        }
        var died = false
        try {
            withContext(Dispatchers.IO) {
                writeCommand(
                    JSONObject()
                        .put("id", "req-${++requestSeq}")
                        .put("type", "prompt")
                        .put("message", composed),
                )
            }
            for (ev in turn.events) {
                when (ev) {
                    is EngineEvent.For -> send(ev.event)
                    is EngineEvent.Settled -> break
                }
            }
        } catch (e: CancellationException) {
            // The player pressed stop: the engine folds this turn (including what was already written) into its session itself; the app need not patch anything
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "turn failed: $e")
            if (!turn.settled && turn.answer.isEmpty()) {
                // the process died mid-turn: the next turn respawns it
                kill()
                send(AgentEvent.Failed(AgentFailure.LOOP_ERROR))
                died = true
            }
        } finally {
            synchronized(routeLock) {
                if (activeTurn === turn) activeTurn = null
            }
        }
        if (died) return@channelFlow

        sessionTokens = maxOf(sessionTokens, turn.ledger.context)
        // The turn has finished and the engine is idle: ask once which session file it is on now (the first prompt of a new session opens a new file).
        // Name and pointer are both set here: give a new session its name (the first 16 characters of the player's first message) and point at it.
        withContext(Dispatchers.IO) {
            val state = rpc(JSONObject().put("type", "get_state"))
            val file = state?.optJSONObject("data")?.optString("sessionFile").orEmpty()
            if (file.isNotBlank() && file != lastSessionFile) {
                lastSessionFile = file
                piSessionFile = file
                sessionStore.setActive(file)
                writeCommand(
                    JSONObject().put("type", "set_session_name").put("name", userText.take(TITLE_CHARS)),
                )
            }
        }
        send(AgentEvent.TurnDone(turn.answer.toString().trim(), turn.ledger.tokens))
    }

    /**
     * Wait for the engine to go idle.
     *
     * The abort command only replies once the engine confirms "this turn stopped, I am idle": before that
     * reply, this turn's tail events (the last few characters, the finish) are still in flight. Starting the
     * next turn without waiting would charge those tails to it.
     *
     * Triage recognises the reply (it alone reads the bus lines): once it does, whoever waits here wakes up.
     */
    private suspend fun awaitIdle() {
        if (!abortPending) return
        abortPending = false
        val ack = abortAck
        abortAck = null
        if (ack != null) withTimeoutOrNull(ABORT_ACK_TIMEOUT_MS) { ack.await() }
    }

    /**
     * Settle the lines still queued on the bus first: once triage has processed them (out-of-turn work),
     * this turn has really started.
     *
     * The fence is enqueued on the bus, so it always comes after those lines — triage reaches it only after them.
     */
    private suspend fun drain(bus: Channel<BusItem>) {
        val ack = CompletableDeferred<Unit>()
        if (!bus.trySend(BusItem.Barrier(ack)).isSuccess) return
        withTimeoutOrNull(BARRIER_TIMEOUT_MS) { ack.await() }
    }

    /**
     * Triager: the only consumer of the engine bus.
     *
     * The engine also speaks between turns: when a background subagent finishes it injects a notice into the
     * session, and the main agent then writes a summary. These lines used to go unread — and were cleared when
     * the next turn started, so the player only saw them after a restart.
     *
     * Now bus lines are read exactly once, here: in-turn ones go to this turn's channel, out-of-turn ones to
     * the background stream.
     */
    private fun startDemuxer(bus: Channel<BusItem>) {
        demuxer?.cancel()
        demuxer = scope.launch {
            val backgroundAnswer = StringBuilder()
            val backgroundLedger = TurnLedger()
            for (item in bus) {
                when (item) {
                    is BusItem.Line -> route(item.text, backgroundAnswer, backgroundLedger)
                    is BusItem.Barrier -> {
                        // Lines still queued on the bus: settle them before the turn starts (they are out-of-turn work)
                        while (true) {
                            val extra = bus.tryReceive().getOrNull() ?: break
                            if (extra is BusItem.Line) {
                                route(extra.text, backgroundAnswer, backgroundLedger)
                            }
                        }
                        item.ack.complete(Unit)
                    }
                }
            }
        }
    }

    /**
     * One line on the bus: parse it once, then split it by whether it is in-turn or out-of-turn.
     *
     * In-turn events go to this turn's channel (its answer and accounting are recorded there); out-of-turn
     * ones go to the background stream — the player was not asking at that moment, but the engine was
     * speaking (a subagent finished, the main agent continues), and that has to be visible too.
     *
     * Which is which: the engine runs one turn at a time, and the app's turn is "the first engine turn after
     * the prompt is written out". Triage counts engine turns (incrementing each time one finishes); the app
     * records at the moment it writes the prompt which turn it is queued as. When the two match, the turn is
     * the app's. When they don't, it is out-of-turn — the player's words are still visible.
     */
    private fun route(
        line: String,
        backgroundAnswer: StringBuilder,
        backgroundLedger: TurnLedger,
    ) {
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return
        // The abort reply: whoever waits for it picks it up there
        if (obj.optString("type") == "response" && obj.optString("command") == "abort") {
            abortAck?.complete(Unit)
            return
        }
        val parsed = parse(obj)
        synchronized(routeLock) {
            // An engine turn started: is it the app's turn?
            if (parsed.turnStart && !engineTurnActive) {
                engineTurnActive = true
                engineTurnIsApp = appTurnIndex == engineSettleCount
                if (engineTurnIsApp) appTurnIndex = -1L
            }
            val turn = activeTurn
            val appTurn = engineTurnIsApp && turn != null && !turn.settled
            if (appTurn) {
                if (parsed.seen > turn.ledger.context) {
                    turn.ledger.context = parsed.seen
                    parsed.events.add(
                        0, AgentEvent.UsageUpdated(occupancy(turn.ledger.context), sessionWindow),
                    )
                }
                if (parsed.output > 0L) turn.ledger.output += parsed.output
                if (parsed.endOutput > 0L) turn.ledger.endOutput = parsed.endOutput
                for (e in parsed.events) {
                    if (e is AgentEvent.TextDelta) turn.answer.append(e.text)
                    turn.events.trySend(EngineEvent.For(e))
                }
            } else {
                // Out-of-turn: prose the main agent wrote with no player question
                if (parsed.seen > backgroundLedger.context) {
                    backgroundLedger.context = parsed.seen
                    parsed.events.add(
                        0, AgentEvent.UsageUpdated(occupancy(backgroundLedger.context), sessionWindow),
                    )
                }
                if (parsed.output > 0L) backgroundLedger.output += parsed.output
                if (parsed.endOutput > 0L) backgroundLedger.endOutput = parsed.endOutput
                for (e in parsed.events) {
                    if (e is AgentEvent.TextDelta) backgroundAnswer.append(e.text)
                    background.tryEmit(e)
                }
            }
            // End of this turn: hand the app's turn to whoever waits for it; fold an out-of-turn one into a message
            if (parsed.settled || parsed.failed) {
                val wasAppTurn = engineTurnIsApp
                val claim = wasAppTurn || appTurnIndex == engineSettleCount
                if (claim) {
                    appTurnIndex = -1L
                    val t = activeTurn
                    if (t != null && !t.settled) {
                        t.settled = true
                        t.events.trySend(EngineEvent.Settled(t.ledger.tokens))
                    }
                }
                if (!wasAppTurn) {
                    // The out-of-turn response finished writing: it is a message of its own
                    background.tryEmit(
                        AgentEvent.FollowUp(backgroundAnswer.toString().trim(), backgroundLedger.tokens),
                    )
                    backgroundAnswer.setLength(0)
                    backgroundLedger.reset()
                }
                engineSettleCount++
                engineTurnActive = false
                engineTurnIsApp = false
            }
        }
    }

    /** What one bus line parsed into. */
    private class Parsed {
        val events = ArrayList<AgentEvent>(2)
        /** This turn ends here. */
        var settled = false
        /** The engine reported this command as failed: this turn should finish too (otherwise it never gets its finish). */
        var failed = false
        /** This line belongs to an engine turn (it is not a command reply). */
        var turnStart = false
        /** Context usage seen on this message (0 = the engine did not report it). */
        var seen = 0L
        /** Tokens generated by this message. */
        var output = 0L
        /** Tokens generated by the whole-turn message. */
        var endOutput = 0L
    }

    /**
     * How much context the session occupies: two readings of the same measure; take the larger.
     *
     * [sessionTokens] is the usage the engine reported when history was read, and the [seen] value from this
     * turn (input + cacheRead + output) already counts the whole conversation — adding the two counts the
     * session twice (read history, then ask, and the panel header shows twice the real usage). Take the larger:
     * usage only grows (it dips when the engine compacts old turns, but that is not worth a jump in the panel).
     */
    private fun occupancy(seen: Long): Long = maxOf(sessionTokens, seen)

    /** Bus line -> something the app understands. Parsed only once: in-turn and out-of-turn share this result. */
    private fun parse(obj: JSONObject): Parsed {
        val p = Parsed()
        when (obj.optString("type")) {
            "response" -> if (obj.optString("command") == "get_state") {
                val data = obj.optJSONObject("data")
                data?.optJSONObject("model")?.optLong("contextWindow")?.takeIf { it > 0 }?.let {
                    sessionWindow = it
                }
                data?.optString("sessionFile")?.takeIf { it.isNotBlank() }?.let {
                    piSessionFile = it
                }
            } else if (!obj.optBoolean("success", true)) {
                Log.d(TAG, "command failed: ${obj.optString("error").take(200)}")
                p.failed = true
                p.events.add(AgentEvent.Failed(classify(RuntimeException(obj.optString("error")))))
            }

            "message_update" -> {
                p.turnStart = true
                obj.optJSONObject("usage")?.let { usage ->
                    // the latest call saw the whole conversation: its input + produced output
                    // IS the current context occupancy — monotonic, never a zero snapshot
                    p.seen = usage.optLong("input") + usage.optLong("cacheRead") +
                        usage.optLong("output")
                }
                val ev = obj.optJSONObject("assistantMessageEvent") ?: return p
                when (ev.optString("type")) {
                    "text_delta" -> {
                        val delta = ev.optString("delta", "")
                        if (delta.isNotEmpty()) p.events.add(AgentEvent.TextDelta(delta))
                    }
                    // Reasoning: the part the model thinks to itself (not the answer). It still streams out,
                    // and the panel folds it away — the player can look if they want, and it takes no space otherwise.
                    "thinking_delta" -> {
                        val delta = ev.optString("delta", "")
                        if (delta.isNotEmpty()) p.events.add(AgentEvent.ThinkingDelta(delta))
                    }
                }
            }

            "tool_execution_start" -> {
                p.turnStart = true
                val name = obj.optString("toolName")
                val args = obj.optJSONObject("args")
                val toolCallId = obj.optString("toolCallId")
                val call = AgentSubagentCallParser.of(name, args, toolCallId)
                p.events.add(
                    AgentEvent.ToolStarted(
                        AgentToolCard(
                            id = toolCallId,
                            name = name,
                            argsSummary = if (call != null) {
                                call.description.ifBlank { call.type }
                            } else {
                                args?.toString()?.take(60) ?: ""
                            },
                            state = AgentToolState.RUNNING,
                            subagent = call,
                        ),
                    ),
                )
            }

            "tool_execution_end" -> {
                p.turnStart = true
                val resultText = obj.optJSONObject("result")
                    ?.optJSONArray("content")?.optJSONObject(0)?.optString("text") ?: ""
                p.events.add(
                    AgentEvent.ToolFinished(
                        obj.optString("toolCallId"),
                        if (obj.optBoolean("isError")) AgentToolState.FAILED else AgentToolState.DONE,
                        resultText.take(80),
                    ),
                )
            }

            "message_end" -> {
                p.turnStart = true
                val message = obj.optJSONObject("message")
                // Subagent finished: the engine sends a message of its own whose body is that notice
                if (message != null &&
                    message.optString("role") == "custom" &&
                    message.optString("customType") == SubagentNotifications.MESSAGE_TYPE
                ) {
                    SubagentNotifications.parse(SubagentTranscripts.textOf(message))
                        ?.let { p.events.add(AgentEvent.Notification(it)) }
                }
                message?.optJSONObject("usage")?.let { usage ->
                    p.seen = usage.optLong("input") + usage.optLong("cacheRead") +
                        usage.optLong("output")
                    // How much this message generated: this turn's answer reports its own usage
                    p.output = usage.optLong("output")
                }
            }

            "turn_end" -> {
                p.turnStart = true
                obj.optJSONObject("message")?.optJSONObject("usage")?.let { usage ->
                    p.seen = usage.optLong("input") + usage.optLong("cacheRead") +
                        usage.optLong("output")
                    p.endOutput = usage.optLong("output")
                }
            }

            "agent_settled" -> p.settled = true
        }
        return p
    }

    /** The long-lived rpc process; a config change respawns it on the next turn. */
    @Synchronized
    private fun ensureProcess(config: AgentModelConfig): Channel<BusItem> {
        val fingerprint = "${config.baseUrl}|${config.modelName}|${config.apiKey.hashCode()}"
        if (process?.isAlive == true && builtFor == fingerprint) return checkNotNull(lineBus)
        kill()

        val base = guest.guestEnv()
        val nx2a = File(requireNotNull(base["NX2A_HOME"]) { "NX2A_HOME is not set in the guest env" })
        val binary = engine.binary
        check(binary.isFile) { "pi 没有安装（nx2a/agent/runtime/pi 不存在）" }

        val port = proxy.ensure()

        // the providers pi does not know by itself (glm through bigmodel.cn, doubao, an endpoint
        // of the player's own) are declared in the engine's models.json
        PiCatalog.modelsJson(config)?.let { json ->
            val piHome = File(engine.home, ".pi/agent")
            piHome.mkdirs()
            File(piHome, "models.json").writeText(json)
        }

        // the extensions the installed package carries are pointed at before the engine starts:
        // it reads its settings when it comes up, not later
        AgentExtensions.enable(engine.home, engine.runtimeDir, engine.installedExtensions())
        // the material is planted before the engine starts too: it reads its agreement, its skills
        // and its agent definitions when it comes up
        workspace.ensure()

        val pb = ProcessBuilder(
            listOf(
                binary.absolutePath, "--mode", "rpc",
                "--model", PiCatalog.fullModelId(config),
            ),
        ).directory(nx2a)
        // stdout is the protocol, stderr is diagnostics; blending them would corrupt the stream
        pb.redirectErrorStream(false)
        pb.environment().putAll(base)
        // the engine's home is the assistant's own folder: its models.json, its sessions and its
        // state stay there, and the environment's reset does not touch them
        pb.environment()["HOME"] = engine.home.absolutePath
        pb.environment()["http_proxy"] = "http://127.0.0.1:$port"
        pb.environment()["https_proxy"] = pb.environment()["http_proxy"] ?: ""
        pb.environment()["TERM"] = "dumb"
        val (keyName, keyValue) = PiCatalog.keyEnv(config.providerId, config.apiKey)
        pb.environment()[keyName] = keyValue

        val p = pb.start()
        val bus = Channel<BusItem>(capacity = Channel.UNLIMITED)
        // Replies take their own channel (used when reading history) and other events take the event bus: kept apart so the two never
        // steal each other's lines (reading history and running a turn can happen at once).
        val replies = Channel<String>(capacity = Channel.UNLIMITED)
        rpcBus = replies
        // The two threads reading engine output: when the pipe is torn down (process killed or rebuilt) a read throws an IOException.
        // That is a normal ending, not an error — letting it escape would kill the app process.
        Thread({
            try {
                p.inputStream.use { stream ->
                    stream.reader(Charsets.UTF_8).buffered().useLines { lines ->
                        lines.forEach { line ->
                            if (isRpcReply(line)) replies.trySend(line) else bus.trySend(BusItem.Line(line))
                        }
                    }
                }
            } catch (e: IOException) {
                Log.d(TAG, "rpc stdout closed: ${e.message}")
            } finally {
                bus.close()
                replies.close()
            }
        }, "pi-rpc-reader").apply { isDaemon = true }.start()
        Thread({
            try {
                p.errorStream.use { stream ->
                    stream.reader(Charsets.UTF_8).forEachLine { Log.d(TAG, it.take(200)) }
                }
            } catch (e: IOException) {
                Log.d(TAG, "rpc stderr closed: ${e.message}")
            }
        }, "pi-rpc-stderr").apply { isDaemon = true }.start()

        process = p
        lineBus = bus
        builtFor = fingerprint
        // It alone reads the bus lines: in-turn ones go to this turn's channel, out-of-turn ones to the background stream
        startDemuxer(bus)
        return bus
    }

    /** Is this line the reply to a command we sent (request ids start with rpc-)? */
    private fun isRpcReply(line: String): Boolean =
        runCatching { JSONObject(line).optString("id").startsWith("rpc-") }.getOrDefault(false)

    /**
     * Write a command to the engine.
     *
     * Write lock: two commands must never interleave half a line. Writing to a process that is gone throws
     * an IOException — log it, but do not treat it as an error.
     */
    private fun writeCommand(cmd: JSONObject) {
        val line = cmd.toString() + "\n"
        synchronized(writeLock) {
            val proc = process ?: return
            runCatching {
                proc.outputStream.write(line.toByteArray(Charsets.UTF_8))
                proc.outputStream.flush()
            }.onFailure { Log.d(TAG, "write failed: ${it.message}") }
        }
    }

    /** Stops the engine and the local proxy: the master switch is off, or the app is going away. */
    override fun stop() {
        kill()
        proxy.stop()
    }

    @Synchronized
    private fun kill() {
        process?.let { p ->
            runCatching { p.outputStream.close() }   // the orderly shutdown request
            runCatching { p.destroy() }
        }
        demuxer?.cancel()
        demuxer = null
        lineBus?.close()
        rpcBus?.close()
        process = null
        lineBus = null
        rpcBus = null
        builtFor = null
        abortPending = false   // The process is gone, so there is no abort to wait for
        abortAck?.cancel()
        abortAck = null
        synchronized(routeLock) {
            activeTurn = null
            appTurnIndex = -1L
            engineTurnActive = false
            engineTurnIsApp = false
        }
    }

    private fun classify(error: Exception): AgentFailure = when {
        error.message?.contains("401") == true || error.message?.contains("403") == true -> AgentFailure.BAD_KEY
        error is java.io.IOException -> AgentFailure.NETWORK
        else -> AgentFailure.LOOP_ERROR
    }
}

/** The provider facts both pi entry points share: the catalog's model id and the key's env var. */
internal object PiCatalog {

    /**
     * The context windows pi's own catalog reports for the models our presets offer — seeded from
     * `pi --list-models`. The runtime corrects them with pi's get_state once a process is up;
     * before that, the static value is what the head and the ring need to show a percent on
     * first open.
     */
    private val CONTEXT_WINDOWS: Map<String, Long> = mapOf(
        "minimax-cn/MiniMax-M3.1-Flash" to 1_048_576L,
        "minimax-cn/MiniMax-M3" to 1_048_576L,
        "minimax-cn/MiniMax-M2.7" to 204_800L,
        "minimax-cn/MiniMax-M2.1" to 204_800L,
        "minimax-cn/MiniMax-M2" to 204_800L,
        "deepseek/deepseek-chat" to 131_072L,
        "deepseek/deepseek-reasoner" to 131_072L,
        "moonshotai-cn/kimi-latest" to 262_144L,
        "zhipu/glm-4.6" to 204_800L,
        "zhipu/glm-4.5" to 131_072L,
    )

    fun contextWindowFor(fullModelId: String): Long = CONTEXT_WINDOWS[fullModelId] ?: 0L

    /**
     * The name the provider carries in the models.json and in the model id.
     *
     * These are the names pi's own catalog uses: a model is looked up by the pair (provider, id),
     * so a name of our own would not be found. Kimi's name is `moonshotai-cn`, not `moonshot`.
     */
    fun providerKey(providerId: String): String = when (providerId) {
        "glm" -> "zhipu"
        "minimax" -> "minimax-cn"
        "kimi" -> "moonshotai-cn"
        else -> providerId
    }

    /**
     * The providers pi knows by itself: the endpoint and the list of models are its business, and
     * the player only brings the key.
     *
     * This is the one place that knows it — the dialog hides the endpoint for these, and the
     * models.json is not written for them.
     */
    fun engineManaged(providerId: String): Boolean = providerId in ENGINE_MANAGED

    /** The providers pi's own catalog carries. */
    private val ENGINE_MANAGED = setOf("minimax", "deepseek", "kimi")

    fun fullModelId(config: AgentModelConfig): String =
        if (config.modelName.contains('/')) config.modelName
        else "${providerKey(config.providerId)}/${config.modelName}"

    fun keyEnv(providerId: String, key: String): Pair<String, String> = when (providerId) {
        "minimax" -> "MINIMAX_CN_API_KEY" to key
        "glm" -> "ZHIPU_API_KEY" to key
        "deepseek" -> "DEEPSEEK_API_KEY" to key
        "kimi" -> "MOONSHOT_API_KEY" to key
        "doubao" -> "ARK_API_KEY" to key
        else -> "OPENAI_API_KEY" to key
    }

    /**
     * The models.json a provider of ours needs: pi knows some providers by itself, the others
     * (glm through bigmodel.cn, doubao, an endpoint of the player's own) are declared here — the
     * endpoint, the key's env var and the model the player picked.
     *
     * The model that goes in is the one this profile names, not a list of our own: a model pi does
     * not know is a model pi cannot run.
     *
     * Null when pi knows the provider by itself.
     */
    fun modelsJson(config: AgentModelConfig): String? {
        if (engineManaged(config.providerId)) return null
        val key = providerKey(config.providerId)
        val (envName, _) = keyEnv(config.providerId, config.apiKey)
        val window = contextWindowFor("$key/${config.modelName}")
        val model = if (window > 0) """{ "id": "${config.modelName}", "contextWindow": $window }"""
        else """{ "id": "${config.modelName}" }"""
        return """
            {
              "providers": {
                "$key": {
                  "baseUrl": "${config.baseUrl.trimEnd('/')}",
                  "api": "openai-completions",
                  "apiKey": "${'$'}${envName}",
                  "compat": { "maxTokensField": "max_tokens" },
                  "models": [ $model ]
                }
              }
            }
        """.trimIndent()
    }
}
