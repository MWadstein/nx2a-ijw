package com.nx.android.appstate

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.R
import com.nx.android.data.AppLocale
import com.nx.android.data.AppLog
import com.nx.android.data.PrefsStore
import com.nx.android.data.PrefsStore.Companion.PORT_RUNNING
import com.nx.android.data.PrefsStore.Companion.PORT_STARTED_AT
import com.nx.android.domain.PortEvents
import com.nx.android.domain.porting.PortPhase
import com.nx.android.domain.porting.PortPhaseTransitions
import com.nx.android.domain.porting.PortProgress
import com.nx.android.domain.GameConfig
import com.nx.android.domain.porting.BuildSession
import com.nx.android.data.porting.BuildSessionRepository
import java.text.NumberFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The port that runs now and the ones that ran before: the one source the activity bar, the notification, the
 * builds page and the library's cards all read, so the places cannot disagree. The writes come from the runner's
 * thread; Compose's snapshot state takes writes from any thread. One application-scoped instance lives in Hilt — the
 * service and the UI share it.
 */
@Singleton
class PortState @Inject constructor(
    private val prefs: PrefsStore,
    private val locale: AppLocale,
    private val sessions: BuildSessionRepository,
) {

    /** A finished (or interrupted) port, for the builds page's history */
    data class Record(
        val game: String,      // the source file's name
        val phase: PortPhase,  // DONE / FAILED / CANCELLED / INTERRUPTED
        val out: String,       // the artifact the port made (the data pack; '' when none)
        val startedAt: Long,   // wall clock of the start
        val seconds: Long,     // how long it took
        val id: String = "",
        val config: GameConfig? = null,
        val legacy: Boolean = false,
        val logAvailable: Boolean = true,
    )

    var phase by mutableStateOf(PortPhase.IDLE); private set
    var gameFile by mutableStateOf(""); private set
    var stageOf by mutableStateOf(0); private set
    var stages by mutableStateOf(0); private set
    var stageName by mutableStateOf(""); private set
    var stageStep by mutableStateOf(""); private set
    var stageNote by mutableStateOf(""); private set
    var stageDone by mutableStateOf<Long?>(null); private set
    var stageTotal by mutableStateOf<Long?>(null); private set
    var stageUnit by mutableStateOf(""); private set
    var progress by mutableStateOf(0f); private set
    var apkPath by mutableStateOf(""); private set   // the PC flow's APK ('' in the app's mode: the pack is the only artifact)
    var dataPath by mutableStateOf(""); private set  // the data pack, both modes' artifact
    var startedAt by mutableStateOf(0L); private set
    var log by mutableStateOf(listOf<String>()); private set
    var history by mutableStateOf(listOf<Record>()); private set
    var buildId by mutableStateOf(""); private set

    /** Current stage's own progress (the porting tool's frac describes only this stage); reset to zero whenever the stage changes */
    private var stageFrac = 0f

    val running: Boolean get() = phase == PortPhase.RUNNING

    /** The port's artifact (the pack in the app's mode, the APK on the PC flow); '' while it runs */
    val outPath: String get() = apkPath.ifEmpty { dataPath }

    /** The current step's count, e.g. "12,000 / 73,512 shaders"; null when the step has none */
    val stageCount: String?
        get() {
            val done = stageDone ?: return null
            val total = stageTotal ?: return null
            if (stageUnit != "shaders" || done < 0 || total <= 0) return null
            val n = NumberFormat.getIntegerInstance(locale.locale ?: Locale.getDefault())
            val unit = locale.str(R.string.port_unit_shaders)
            return locale.str(R.string.port_stage_count, n.format(done), n.format(total), unit)
        }

    /** The step and stage as one title, e.g. "Translating Vulkan shaders"; the bare stage otherwise */
    val stageTitle: String
        get() {
            // The porter names a step and, for a pass that knows its total, the total in the same words
            // ("translating 73,512 shaders", "finish vertex", "finishing bundle"): match the word.
            val label = when {
                stageStep.startsWith("translating") -> locale.str(R.string.port_step_translating)
                stageStep.startsWith("finishing") || stageStep.startsWith("finish ") -> locale.str(R.string.port_step_finishing)
                stageStep.startsWith("compressing") -> locale.str(R.string.port_step_compressing)
                stageStep.startsWith("verifying") -> locale.str(R.string.port_step_verifying)
                else -> ""
            }
            return when {
                label.isEmpty() -> stageName
                stageName.isEmpty() -> label
                else -> "$label $stageName"
            }
        }

    /** Loads the history and answers the question "was a port interrupted?": the marker is still set */
    fun attach() {
        history = sessions.load().map(::toRecord)
        if (phase != PortPhase.RUNNING &&
            (prefs.str(PORT_RUNNING).isNotEmpty() || sessions.sessions.value.any { !it.terminal })) markInterrupted()
    }

    /** The port begins: fresh state, and the marker that survives the process (the interrupted case reads it) */
    fun begin(game: String, config: GameConfig = GameConfig()) {
        val session = sessions.create(game, config)
        history = sessions.load().map(::toRecord)
        phase = PortPhase.RUNNING
        buildId = session.id
        gameFile = game
        stageOf = 0; stages = 0; stageName = ""; stageStep = ""; stageNote = ""
        stageDone = null; stageTotal = null; stageUnit = ""
        stageFrac = 0f
        progress = 0f
        apkPath = ""
        dataPath = ""
        log = listOf()
        startedAt = session.startedAt
        prefs.put(PORT_RUNNING, game)
        // When the process is killed, this records when the build started (the workspace is what that build left behind)
        prefs.put(PORT_STARTED_AT, startedAt.toString())
        say(locale.str(R.string.port_begin, game))
    }

    /** One line of the porter's output: an event moves the state, plain text goes into the log */
    fun onLine(line: String) {
        val ev = PortEvents.parse(line)
        if (ev == null) { say(line); return }
        when (ev.kind) {
            "say" -> say(ev.message)
            "stage" -> {
                stageOf = ev.stage; stages = ev.stages
                stageName = ev.name; stageStep = ""; stageNote = ""
                stageDone = null; stageTotal = null; stageUnit = ""
                stageFrac = 0f
                progress = PortProgress.overall(stageOf, stages, 0f)
                sessions.update(buildId) { it.copy(stage = stageName) }
                say(locale.str(R.string.port_log_stage, ev.stage, ev.stages, ev.name))
            }
            // Finishing a stage also counts as progress: stages without counters (translation, packaging) advance one step this way
            "stage_end" -> {
                stageFrac = 1f
                progress = PortProgress.overall(stageOf, stages, 1f)
            }
            "progress" -> {
                val beforeDone = stageDone
                val beforeTotal = stageTotal
                if (ev.frac >= 0) {
                    // Progress does not go backward within a stage: when a counting step ends, the porting tool resets the fraction and starts counting the next step, so the bar must not jump backward
                    stageFrac = maxOf(stageFrac, ev.frac)
                    progress = PortProgress.overall(stageOf, stages, stageFrac)
                }
                if (ev.done >= 0 && ev.total > 0) {
                    stageDone = ev.done
                    stageTotal = ev.total
                    stageUnit = ev.unit
                }
                if (ev.name.isNotEmpty()) stageName = ev.name
                if (ev.step.isNotEmpty() && ev.step != stageStep) {
                    stageStep = ev.step
                    if (ev.done < 0 && ev.total <= 0) {
                        stageDone = null; stageTotal = null; stageUnit = ""
                    }
                    say("  · $stageName $stageStep")
                }
                // The count belongs in the log too: a long translation is not silent there while the bar moves.
                stageCount?.let { count ->
                    if (stageDone != beforeDone || stageTotal != beforeTotal) say("  · $stageName $count")
                }
                // the stage's own work (the rewriter's progress): a long stage is not a silence
                if (ev.note.isNotEmpty() && ev.note != stageNote) {
                    stageNote = ev.note
                    say("  · $stageName $stageNote")
                }
            }
            "result" -> {
                apkPath = ev.apk
                dataPath = ev.data
                progress = 1f
                sessions.update(buildId) { it.copy(output = outPath, progress = 1f) }
            }
        }
    }

    /** The porter ended on its own: an APK means done, none means failed */
    fun finish() {
        val terminal = PortPhaseTransitions.finish(phase, outPath.isNotEmpty())
        if (terminal == phase) return   // a cancel already marked it
        end(terminal)
    }

    /** The player stopped it: the porter and the tools it started are already dying */
    fun cancel() {
        val terminal = PortPhaseTransitions.cancel(phase)
        if (terminal == phase) return
        end(terminal)
    }

    /** The system killed the port (the marker is set, nothing runs): shown as interrupted, restartable */
    fun markInterrupted() {
        val active = sessions.sessions.value.firstOrNull { !it.terminal }
        val game = prefs.str(PORT_RUNNING).ifEmpty { active?.game.orEmpty() }
        if (game.isEmpty()) return
        if (PortPhaseTransitions.interrupted(phase, markerPresent = true) == phase && phase != PortPhase.IDLE) return
        active?.let { active ->
            buildId = active.id
            gameFile = active.game
            dataPath = active.output
            startedAt = active.startedAt
        }
        // The build start time is still in prefs: restore it so history and the workspace line up
        prefs.str(PORT_STARTED_AT).toLongOrNull()?.let { startedAt = it }
        if (buildId.isEmpty()) {
            val legacy = sessions.recoverLegacyInterrupted(game, startedAt)
            buildId = legacy.id
            gameFile = game
        }
        end(PortPhase.INTERRUPTED, gameOverride = game)
    }

    private fun end(p: PortPhase, gameOverride: String = "") {
        val secs = if (startedAt > 0) (System.currentTimeMillis() - startedAt) / 1000 else 0
        val game = gameOverride.ifEmpty { gameFile }
        phase = p
        startedAt = 0
        prefs.put(PORT_RUNNING, null)
        prefs.put(PORT_STARTED_AT, null)
        say(
            when (p) {
                PortPhase.DONE -> locale.str(R.string.port_done_path, outPath)
                PortPhase.FAILED -> locale.str(R.string.port_failed_no_artifact)
                PortPhase.CANCELLED -> locale.str(R.string.common_cancelled)
                PortPhase.INTERRUPTED -> locale.str(R.string.port_interrupted, game)
                else -> return
            }
        )
        if (buildId.isNotEmpty()) {
            sessions.update(buildId) { it.copy(phase = p, output = outPath, seconds = secs) }
            history = sessions.load().map(::toRecord)
        }
        if (game.isNotEmpty()) {
            if (history.none { it.id == buildId }) {
                history = (listOf(Record(game, p, outPath, System.currentTimeMillis() - secs * 1000, secs, buildId)) + history).take(20)
            }
        }
        buildId = ""
    }

    /**
     * One line of the port's output: with a task record it belongs to that task's log, without one it is
     * the app's own line - the app's log keeps the app's own things, and a line said before the record
     * existed is one of them.
     */
    fun say(s: String) {
        log = (log + s).takeLast(400)
        if (buildId.isNotEmpty()) sessions.append(buildId, s) else AppLog.line(s)
    }

    /** The player cleared the log: the tail goes too, so the page shows what the file has (nothing) */
    fun clearLog() {
        log = listOf()
    }

    private fun toRecord(s: BuildSession) = Record(s.game, s.phase, s.output, s.startedAt, s.seconds,
        s.id, s.config, s.legacy, s.logAvailable)
}
