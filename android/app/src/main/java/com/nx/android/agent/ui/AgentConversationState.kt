package com.nx.android.agent.ui

import com.nx.android.agent.AgentChat
import com.nx.android.agent.AgentConversation
import com.nx.android.agent.AgentEngineMissingException
import com.nx.android.agent.AgentEvent
import com.nx.android.agent.AgentFailure
import com.nx.android.agent.AgentMessage
import com.nx.android.agent.AgentModelConfig
import com.nx.android.agent.AgentSubagent
import com.nx.android.agent.AgentSubagentCall
import com.nx.android.agent.AgentTextBatch
import com.nx.android.agent.AgentTokenUsage
import com.nx.android.agent.needsConfirmBeforeSwitch
import com.nx.android.data.Gamespec
import com.nx.android.agent.env.PiHistoryMapper
import com.nx.android.agent.env.PiRunner
import com.nx.android.agent.env.PiSessionCatalog
import com.nx.android.agent.env.SubagentStore
import com.nx.android.agent.runtime.AgentModelProfile
import com.nx.android.agent.runtime.AgentModelStore
import com.nx.android.agent.runtime.AgentGate
import com.nx.android.agent.runtime.AgentSessionStore
import com.nx.android.agent.runtime.AgentSettingsStore
import com.nx.android.core.di.ApplicationCoroutineScope
import com.nx.android.core.storage.AppPaths
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the chat surfaces render: the conversation, the running turn, the strip's failure, the model choice. */
data class AgentUiState(
    val messages: List<AgentMessage> = emptyList(),
    val running: Boolean = false,
    val error: AgentFailure? = null,
    val config: AgentModelConfig = AgentModelConfig("", "", "", ""),

    /** The capsule and the setup gate both read this: a blank key or endpoint means the assistant cannot run. */
    val configured: Boolean = false,

    /** The env agent's smoke test (ADR-009): its button's state and the turn's text. */
    val piRunning: Boolean = false,
    val piResult: String? = null,

    /** The words half-typed: the drawer closes and opens, the draft stays (it lives here, not in composition). */
    val draft: String = "",

    /** The session dropdown's list (the engine's own sessions), and which one answers now. */
    val sessions: List<PiSessionCatalog.Entry> = emptyList(),
    val activePath: String? = null,

    /** Name of the current session (the one the engine reports); without a name, fall back to that list entry's title. */
    val activeTitle: String = "",

    /** History is being read from the engine: the conversation area shows a loading state and the usage area shows no fake numbers. */
    val loading: Boolean = false,
    /** The engine is not installed yet: the drawer offers installation instead of showing empty history. */
    val engineMissing: Boolean = false,

    /** The session's context occupancy and its model's window (the tool column's usage row). */
    val usageTokens: Long = 0L,
    val usageWindow: Long = 0L,

    /** Cumulative usage of the main session: the number from the engine ledger (that column on the panel). */
    val sessionUsage: AgentTokenUsage = AgentTokenUsage(),

    /** What the subagents spawned in this session cost in total (each run's own usage added up). */
    val subagentUsage: AgentTokenUsage = AgentTokenUsage(),

    /** The models the player configured: the chip's menu lists them. */
    val profiles: List<AgentModelProfile> = emptyList(),
    val activeProfileId: String = "",

    /** The message the running turn writes into: it shows as plain text until the turn ends. */
    val streamingId: Long? = null,

    /** The sub-agents this chat spawned: the runs that finished and the ones still going. */
    val subagents: List<AgentSubagent> = emptyList(),

    /** Which run each sub-agent call started: the card in the conversation looks itself up here. */
    val subagentRuns: Map<String, AgentSubagent> = emptyMap(),

    /**
     * The latest entry on the case file's timeline: progress the subagent recorded itself (shown on the running card).
     *
     * It is a line of text, not a status badge — the case status comes from the assistant (the nx-case block
     * in its answer), and the app does not guess it from the file.
     */
    val caseProgress: String? = null,

    /**
     * Pending session switch: the current session has running subtasks and the player asked to switch sessions.
     *
     * `target` is the session file to switch to; `null` means "a new session".
     */
    val switchAsk: AgentSwitchAsk? = null,
)

/**
 * One pending session switch: the current session has running subtasks and the player asked to switch or start a new session.
 *
 * Subagents live with their session — switching away kills the running ones. Whether to do that is the
 * player's decision; the app only states the cost plainly (how many tasks are running, and that switching interrupts them).
 */
data class AgentSwitchAsk(val target: String?, val running: Int)

/**
 * The assistant's conversation, app-wide: one copy of the messages, of the turn that runs and of
 * the words half-typed.
 *
 * The truth of the conversation lives in the engine: the messages here are a copy for rendering, and cold
 * start does not fetch them eagerly — they are read when the drawer first opens (the engine process takes
 * only a fraction of a second to cold start, and a loading state covers the read). History exists only once
 * in the whole process: the home drawer, the portrait chat page and the in-game drawer all read it.
 */
@Singleton
class AgentConversationState @Inject constructor(
    private val chat: AgentChat,
    private val settings: AgentSettingsStore,
    private val sessionStore: AgentSessionStore,
    private val catalog: PiSessionCatalog,
    private val piRunner: PiRunner,
    private val models: AgentModelStore,
    private val subagentStore: SubagentStore,
    private val paths: AppPaths,
    private val gate: AgentGate,
    @ApplicationCoroutineScope private val scope: CoroutineScope,
) {

    private val conversation = AgentConversation()
    private val _uiState = MutableStateFlow(AgentUiState())
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    /** Pre-parsed markdown cache: entries get their height right the first time they come on screen, so scrolling no longer waits for parsing */
    val markdownCache = AgentMarkdownCache(scope)

    /** Where that turn runs: on the main thread (as before), and it keeps running with the window closed */
    private val turnScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // These numbers and lists are changed by the background turn and read by the UI: make them volatile so changes are visible across threads
    @Volatile private var config = AgentModelConfig("", "", "", "")
    @Volatile private var profiles: List<AgentModelProfile> = emptyList()
    @Volatile private var activeProfileId = ""
    @Volatile private var sessions: List<PiSessionCatalog.Entry> = emptyList()
    @Volatile private var activePath: String? = null
    @Volatile private var activeTitle = ""
    @Volatile private var loading = false
    @Volatile private var engineMissing = false
    @Volatile private var usageTokens = 0L
    @Volatile private var usageWindow = 0L

    /** Cumulative usage of the main session: the number from the engine ledger. */
    @Volatile private var sessionUsage = AgentTokenUsage()
    @Volatile private var draft = ""
    @Volatile private var piRunning = false
    @Volatile private var piResult: String? = null
    @Volatile private var subagents: List<AgentSubagent> = emptyList()

    /** Which call spawned which run (the cards and the list both rely on this to match up) */
    @Volatile private var subagentRuns: Map<String, AgentSubagent> = emptyMap()

    /** Latest entry on the case timeline: progress recorded by the subagent */
    @Volatile private var caseProgress: String? = null

    /** Pending session switch: subtasks are running and the player asked to switch */
    @Volatile private var switchAsk: AgentSwitchAsk? = null

    /** While a subagent runs the panel has to show what it is doing: read its transcript every two seconds */
    private var subagentWatch: Job? = null

    private var turn: Job? = null

    /** Whether history has been read: the drawer asks every time it opens, and once read it does not bother again. */
    @Volatile private var historyLoaded = false

    init {
        publish()
        watchBackground()
        // the models are read off the main thread, and not at all while the assistant is off: the
        // settings page reads them itself when it is opened
        if (gate.enabled) {
            scope.launch(Dispatchers.IO) {
                val content = models.current()
                config = content.profiles.firstOrNull { it.id == content.activeId }?.toConfig()
                    ?: AgentModelConfig("", "", "", "")
                profiles = content.profiles
                activeProfileId = content.activeId
                publish()
            }
        }
    }

    /**
     * The out-of-turn passage: the engine speaking between turns (a background subagent finished and the main agent continues).
     *
     * It arrives when the player is not asking — yet it is exactly what the player is waiting to see (the
     * subagent's conclusion, whether the plan is written), so it is a message of its own, growing in real time.
     */
    private fun watchBackground() {
        scope.launch {
            val batch = AgentTextBatch()
            chat.backgroundEvents.collect { event ->
                when (event) {
                    is AgentEvent.TextDelta -> {
                        // Buffered like the answer: re-laying out on every character is too slow
                        batch.add(event.text)
                        if (batch.due()) flushBackground(batch)
                    }
                    is AgentEvent.UsageUpdated -> {
                        usageTokens = event.contextTokens
                        usageWindow = event.contextWindow
                        publish()
                    }
                    is AgentEvent.Notification -> {
                        flushBackground(batch)
                        conversation.followUp(event)
                        // A subagent just finished: update the list; the progress in the case file may have just changed
                        refreshSubagents()
                        refreshCaseProgress()
                        publish()
                    }
                    is AgentEvent.Failed -> {
                        flushBackground(batch)
                        conversation.apply(event)
                        publish()
                    }
                    else -> {
                        flushBackground(batch)
                        conversation.followUp(event)
                        publish()
                    }
                }
            }
        }
    }

    /** The out-of-turn buffer flushed too: it lands in that message. */
    private fun flushBackground(batch: AgentTextBatch) {
        val text = batch.take()
        if (text.isEmpty()) return
        conversation.followUp(AgentEvent.TextDelta(text))
        publish()
    }

    /**
     * The assistant message the running turn's events land in; the turn's first event makes it.
     */
    private fun publish() {
        _uiState.value = AgentUiState(
            messages = conversation.messages,
            running = conversation.running,
            error = conversation.failure,
            config = config,
            configured = config.configured,
            piRunning = piRunning,
            piResult = piResult,
            draft = draft,
            sessions = sessions,
            activePath = activePath,
            activeTitle = activeTitle,
            loading = loading,
            engineMissing = engineMissing,
            usageTokens = usageTokens,
            usageWindow = usageWindow,
            sessionUsage = sessionUsage,
            // The subagent half is each run's own usage added up: the engine writes the numbers, the app only adds them
            subagentUsage = subagents.fold(AgentTokenUsage()) { acc, run -> acc + run.usage },
            profiles = profiles,
            activeProfileId = activeProfileId,
            streamingId = conversation.streamingId,
            subagents = subagents,
            subagentRuns = subagentRuns,
            caseProgress = caseProgress,
            switchAsk = switchAsk,
        )
        // The markdown AST is prepared here: parsing starts as soon as the fetched history lands, so the first drawer open already has final heights.
        markdownCache.ensureAll(conversation.messages, conversation.streamingId)
    }

    /**
     * Asks when the drawer opens: is history there?
     *
     * First time: read from the engine (the session on the pointer, or the latest one if there is none), with
     * a loading state covering the fraction of a second the engine process takes to start. If the engine is not
     * installed, show the setup prompt; that is not a failure.
     */
    fun ensureHistory() {
        if (!gate.enabled) return
        if (historyLoaded || loading || conversation.running) return
        if (!config.configured) return   // No model configured: the chip takes the player to settings, so do not bother the engine yet
        load(prefer = null)
    }

    /**
     * The assistant is off, or uninstalled.
     *
     * A turn in flight is cancelled and the engine is stopped. With [clear], the rendered conversation
     * goes too: uninstalling takes the messages the files held, so the screen must not keep them.
     */
    fun shutdown(clear: Boolean = false) {
        turn?.cancel()
        turn = null
        piRunning = false
        loading = false
        historyLoaded = false
        if (clear) {
            conversation.load(emptyList())
            activePath = null
            activeTitle = ""
            sessions = emptyList()
            sessionUsage = AgentTokenUsage()
            usageTokens = 0L
            usageWindow = 0L
            draft = ""
        }
        chat.stop()
        publish()
    }

    /** Another conversation answers from here on: the engine loads its own session, the panel re-renders. */
    fun switchSession(path: String) {
        if (conversation.running || path == activePath) return
        historyLoaded = false
        load(prefer = path)
    }

    /**
     * Switch session (a new session counts too): when the current one has running subtasks, ask the player first.
     *
     * Subagents live with their session — switching away kills the running ones, and the engine leaves no
     * record of them. So this step holds the player back: whether to trade that work for a new conversation
     * is their decision, and the app only states the cost plainly. With no subtasks running there is no
     * interruption; it switches straight away.
     *
     * @param target the session file to switch to; `null` means "a new session"
     */
    fun requestSwitch(target: String?) {
        if (conversation.running) return   // The engine is busy: cannot switch now (switching would leave a mess)
        if (switchAsk != null) return     // Already asked: waiting for the player's answer
        val path = activePath
        val calls = subagentCalls()
        scope.launch {
            // Read it live instead of using the UI's copy: the subagent just dispatched may not be in that list yet
            val runs = withContext(Dispatchers.IO) { subagentStore.list(path, calls).runs }
            if (!needsConfirmBeforeSwitch(runs)) {
                doSwitch(target)
            } else {
                switchAsk = AgentSwitchAsk(target, runs.count { it.running })
                publish()
            }
        }
    }

    /** The player confirmed: switch. */
    fun confirmSwitch() {
        val ask = switchAsk ?: return
        switchAsk = null
        publish()
        doSwitch(ask.target)
    }

    /** The player stayed: no switch, those subtasks keep running. */
    fun dismissSwitch() {
        if (switchAsk == null) return
        switchAsk = null
        publish()
    }

    /** Do the switch: a new session is an empty conversation; switching over is swapping conversations. */
    private fun doSwitch(target: String?) {
        if (target == null) newSession() else switchSession(target)
    }

    /** The menu's new-chat entry: the engine's context resets; the file itself appears at the first prompt. */
    fun newSession() {
        if (conversation.running) return
        chat.reset()
        conversation.load(emptyList())
        // Message ids restart from the beginning: drop every AST laid out for the old conversation (otherwise a new answer renders as an old one)
        markdownCache.clear()
        activePath = null
        activeTitle = ""
        subagents = emptyList()
        subagentRuns = emptyMap()
        conversation.dismissFailure()
        usageTokens = 0L
        usageWindow = 0L
        historyLoaded = true   // Blank is what is needed; the engine opens a new file when the first prompt goes out
        refreshSessions()
        publish()
    }

    /** Read a history: a given `prefer` means switch to it and read; empty means the pointer's (or the latest). */
    private fun load(prefer: String?) {
        loading = true
        engineMissing = false
        publish()
        scope.launch {
            val result = chat.history(prefer)
            loading = false
            result.onSuccess { history ->
                conversation.load(history.messages)
                // A different conversation: message ids restart from the beginning, so drop every old AST (otherwise a new answer renders as an old one)
                markdownCache.clear()
                usageTokens = history.contextTokens
                usageWindow = history.contextWindow
                sessionUsage = history.usage
                activePath = history.sessionFile.ifBlank { null }
                activeTitle = history.title
                historyLoaded = true
                conversation.dismissFailure()
            }.onFailure { e ->
                if (e is AgentEngineMissingException) engineMissing = true
                historyLoaded = true   // If it cannot be read back, do not retry in a loop: guide the player to deal with it
            }
            refreshSessions()
            refreshSubagents()
            publish()
        }
    }

    /** The session list is a directory on disk: read it in the background and refresh the dropdown when it comes back. */
    private fun refreshSessions() {
        scope.launch {
            val listed = withContext(Dispatchers.IO) { catalog.list() }
            sessions = listed
            if (activePath == null) activePath = sessionStore.activePath()
            publish()
        }
    }

    /**
     * Pull the main session's cumulative usage once: done when the panel opens, so the number is current.
     *
     * The engine's ledger (`get_session_stats`) — the app does not add things up itself, so a restart does not undercount.
     */
    fun refreshUsage() {
        scope.launch {
            val usage = withContext(Dispatchers.IO) { chat.usage() }
            sessionUsage = usage
            publish()
        }
    }

    /**
     * The subagent list: records in the session file (finished ones) plus transcripts still being written (running ones).
     *
     * The tool call that spawns a subagent carries that subagent's prompt — it is the only exact link between
     * a tool call and a transcript, and the type and task are matched through it.
     */
    fun refreshSubagents() {
        val calls = subagentCalls()
        scope.launch {
            // the path is read on disk: it must not be read on the main thread
            val listed = withContext(Dispatchers.IO) {
                subagentStore.list(currentSessionPath(), calls)
            }
            subagents = listed.runs
            subagentRuns = listed.byCall
            // While a subagent runs, the progress in the case file changes too: read every two seconds so the player can see how far it has got
            readCaseProgress()
            publish()
        }
    }

    /**
     * The session file of the game the engine is answering right now.
     *
     * The pointer (`activePath`) is the path the engine reports at the **end of a turn**: while the subagent
     * spawned by the first turn runs, it still points at the previous turn, so the panel cannot find this
     * turn's subagent transcript (it is empty). So while running, read "the player session file the engine is
     * writing right now" — subagent session files are being written at the same time, but they are not the
     * player's session. When idle it is the other way round: the pointer decides which game the player is
     * looking at (right after switching conversations the engine has not written to the new file yet, so the
     * newest file is still the previous one).
     */
    private fun currentSessionPath(): String? {
        val pointed = activePath?.takeIf { File(it).isFile }
        return if (conversation.running) catalog.current()?.path ?: pointed
        else pointed ?: catalog.current()?.path
    }

    /**
     * While a subagent runs the panel has to show what it is doing: read its transcript every two seconds.
     *
     * When the turn ends with nothing running, stop — no idle spinning.
     */
    private fun watchSubagents() {
        if (subagentWatch?.isActive == true) return
        subagentWatch = scope.launch {
            while (true) {
                delay(2000)
                val listed = withContext(Dispatchers.IO) {
                    subagentStore.list(currentSessionPath(), subagentCalls())
                }
                subagents = listed.runs
                subagentRuns = listed.byCall
                readCaseProgress()
                publish()
                if (listed.runs.none { it.running } && !conversation.running) break
            }
        }
    }

    /** Subagent calls spawned in this turn (via the exact link the tool call carries) */
    private fun subagentCalls(): List<AgentSubagentCall> = conversation.messages.flatMap { message ->
        message.tools.mapNotNull { it.subagent }
    }

    /**
     * Latest entry on the case timeline: progress the subagent recorded itself (the line on the running card).
     *
     * Read-only — the subagent writes the case file and the app does not touch it. Only progress here, no
     * status: the case status comes from the assistant (the nx-case block in its answer), and the app does
     * not guess it from the file.
     */
    private suspend fun readCaseProgress() {
        val dir = withContext(Dispatchers.IO) { Gamespec.recentCaseDir(paths.nxHome) }
        caseProgress = dir?.let { Gamespec.latestTimeline(it) }
    }

    /** Read the case progress once: updated at the end of a turn. */
    private fun refreshCaseProgress() {
        scope.launch {
            readCaseProgress()
            publish()
        }
    }

    /** A subagent's full conversation: its own session file (while running, that is its transcript). */
    suspend fun subagentConversation(subagent: AgentSubagent): List<AgentMessage> =
        withContext(Dispatchers.IO) {
            val messages = subagentStore.conversation(subagent, currentSessionPath())
            PiHistoryMapper.map(messages)
        }

    /**
     * The model chip's menu: the profile the player picks answers from now on. The key stays with
     * the profile — the chip never shows it.
     */
    fun selectProfile(id: String) {
        if (conversation.running) return
        models.setActive(id)
        refreshModels()
    }

    /** Reads the models again: the settings page may have changed them while the panel was closed. */
    fun refreshModels() {
        val content = models.current()
        profiles = content.profiles
        activeProfileId = content.activeId
        config = content.profiles.firstOrNull { it.id == content.activeId }?.toConfig()
            ?: AgentModelConfig("", "", "", "")
        publish()
    }

    /** The input box is controlled: closing the drawer must not eat the player's half-typed words. */
    fun updateDraft(text: String) {
        draft = text
        publish()
    }

    /** The env agent's smoke test: one headless pi turn through the app's own proxy (ADR-009). */
    fun runPiTest() {
        if (piRunning) return
        piRunning = true
        piResult = null
        publish()
        scope.launch {
            piResult = piRunner.run("用一句话回答：你是什么模型").fold(
                onSuccess = { it.ifBlank { "（空回复）" } },
                onFailure = { "失败：${it.message}" },
            )
            piRunning = false
            publish()
        }
    }

    /** One turn: the words land at once, the answer streams in as the events arrive. */
    fun send(text: String) {
        val words = text.trim()
        if (words.isEmpty() || conversation.running) return
        conversation.dismissFailure()
        draft = ""
        conversation.say(words)
        conversation.begin()
        publish()
        // A subagent may start running in this very turn: watch it
        watchSubagents()
        turn = turnScope.launch {
            val batch = AgentTextBatch()
            val thoughts = AgentTextBatch()
            try {
                chat.send(words).collect { event ->
                    when (event) {
                        is AgentEvent.TextDelta -> {
                            // the deltas wait in the buffer: the answer is re-laid ten times a
                            // second, not once per token
                            batch.add(event.text)
                            if (batch.due()) flush(batch)
                        }
                        is AgentEvent.ThinkingDelta -> {
                            // Reasoning is buffered the same way: it grows even faster than the answer, and re-laying out per character is slower still
                            thoughts.add(event.text)
                            if (thoughts.due()) flushThoughts(thoughts)
                        }
                        is AgentEvent.UsageUpdated -> {
                            usageTokens = event.contextTokens
                            usageWindow = event.contextWindow
                            publish()
                        }
                        else -> {
                            flush(batch)
                            flushThoughts(thoughts)
                            apply(event)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e   // the stop button: the cancel stays visible to the scope
            } catch (e: Exception) {
                // First merge the buffered text into the message being written: it has already streamed out of the model anyway.
                // The other order (failed first, flush after) creates a "ghost answer" — after the empty shell is deleted,
                // the flush creates a new one again.
                flush(batch)
                flushThoughts(thoughts)
                apply(AgentEvent.Failed(AgentFailure.LOOP_ERROR))   // nothing the failure codes cover
            } finally {
                flush(batch)
                flushThoughts(thoughts)
                conversation.end()
                publish()
            }
        }
    }

    /**
     * Stop: this turn ends here.
     *
     * The UI unlocks immediately (without waiting for the engine); once the engine gets the abort it stops
     * what it is doing — it does not finish the turn, and the process stays for the next one. The text already
     * written stays in this turn's answer.
     */
    fun stop() {
        turn?.cancel()
        turn = null
        chat.abort()
    }

    /** The strip's way out (the next turn replaces the words anyway). */
    fun dismissError() {
        conversation.dismissFailure()
        publish()
    }

    /** The setup sheet's save: the choice lands where the data layer keeps it (the key never shows up here). */
    fun updateConfig(providerId: String, baseUrl: String, apiKey: String, modelName: String) {
        settings.update(AgentModelConfig(providerId, baseUrl, apiKey, modelName))
        config = settings.config
        conversation.dismissFailure()
        publish()
    }

    /** One event of the running turn lands in the rendered list. */
    private fun apply(event: AgentEvent) {
        conversation.apply(event)
        if (event is AgentEvent.TurnDone) {
            // This turn may have opened a new session file (the first prompt of a new session): update both the list and the pointer
            activePath = sessionStore.activePath()
            refreshSessions()
        }
        // A subagent may have just finished: update the list too
        if (event is AgentEvent.Notification || event is AgentEvent.TurnDone) {
            refreshSubagents()
            // The progress in the case file may have just changed: read it
            refreshCaseProgress()
        }
        publish()
    }

    /** The buffer leaves: its words join the answer being written. */
    private fun flush(batch: AgentTextBatch) {
        val text = batch.take()
        if (text.isEmpty()) return
        conversation.appendText(text)
        publish()
    }

    /** The reasoning buffer flushed too: it lands in this turn's answer (the folded-away part). */
    private fun flushThoughts(batch: AgentTextBatch) {
        val text = batch.take()
        if (text.isEmpty()) return
        conversation.appendThinking(text)
        publish()
    }
}
