package com.nx.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.nx.android.agent.env.GuestProxy
import com.nx.android.appstate.LibraryOperationCoordinator
import com.nx.android.appstate.PortState
import com.nx.android.appstate.porting.PortCompletionCoordinator
import com.nx.android.core.storage.AppPaths
import com.nx.android.data.AppLocale
import com.nx.android.data.AppLog
import com.nx.android.data.PortRunner
import com.nx.android.domain.ALIAS_AUTO
import com.nx.android.domain.GameConfig
import com.nx.android.domain.GameIdentity
import com.nx.android.domain.environment.EnvironmentSetup
import com.nx.android.domain.environment.GuestProcessLauncher
import com.nx.android.domain.porting.PortPhase
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject

/**
 * The foreground service that keeps the port alive while the app is in the background or the screen is off: the
 * porter runs in the app's own process, and Android kills idle background processes — the service's notification
 * says a port is on, so the process stays. It carries no state: PortState is the one source; the service keeps
 * the process alive and mirrors the progress into the notification. Not sticky: the porter cannot resume, so a
 * killed service is an interrupted port, not one to restart half-made.
 *
 * Foreground service: keeps the port alive while the app is in the background or the screen is off — the porter
 * runs in the app's own process, and Android kills idle background processes; this service's ongoing notification
 * says "a port is running", so the process stays. It holds no state: PortState is the single source of truth; the
 * service only keeps the process alive and mirrors progress into the notification. It is not sticky: the porter
 * cannot resume, so a killed service counts as an interrupted port, not a half-made one to start over.
 */
@AndroidEntryPoint
class PortService : Service() {

    companion object {
        const val CHANNEL = "nx2a_port"
        const val ACTION_START = "com.nx.android.port.START"
        const val ACTION_CANCEL = "com.nx.android.port.CANCEL"
        const val GAME = "game";
        const val KEYS = "keys"
        const val TOUCH = "touch";
        const val FPS60 = "fps60";
        const val EXP = "exp"
        const val ALIAS = "alias";
        const val FONT = "font";
        const val FIRMWARE = "firmware";
        const val MT = "mt";
        const val LOW_MEM = "lowmem"
        const val ALLOW_DAMAGED = "allowdamaged"
        const val PACK_DIR = "packDir"
        // The Intent's extras: the port's parameters, handed over from the UI to the service
        // An Intent extra: the port's parameters, handed from the UI to the service

        /**
         * Starts a port: the state goes up first (the UI turns at once), the service keeps it alive
         * Starts a port: the state comes up first (the UI switches immediately), and the service keeps it alive
         */
        fun start(
            ctx: Context, game: String, keys: String,
            touch: Boolean, fps60: Boolean, exp: Boolean, aliasHeadroom: Int,
            sharedFont: String = "", firmware: String = "", mtReplay: Boolean = false,
            packDir: String? = null,
            lowMem: Boolean = false,
            allowDamaged: Boolean = false,
        ) {
            val i = Intent(ctx, PortService::class.java)
                .setAction(ACTION_START)
                .putExtra(GAME, game).putExtra(KEYS, keys)
                .putExtra(TOUCH, touch).putExtra(FPS60, fps60).putExtra(EXP, exp)
                .putExtra(ALIAS, aliasHeadroom)
            if (sharedFont.isNotBlank()) i.putExtra(FONT, sharedFont)
            if (firmware.isNotBlank()) i.putExtra(FIRMWARE, firmware)
            if (mtReplay) i.putExtra(MT, true)
            if (lowMem) i.putExtra(LOW_MEM, true)
            if (allowDamaged) i.putExtra(ALLOW_DAMAGED, true)
            if (!packDir.isNullOrBlank()) i.putExtra(PACK_DIR, packDir)
            ContextCompat.startForegroundService(ctx, i)
        }

        /**
         * The stop from the UI: the porter and its tools die, the state marks the cancel
         * Stop from the UI: the porter and the tool processes it spawned die together, and the state is marked as cancelled
         */
        fun cancel(ctx: Context) {
            ctx.startService(Intent(ctx, PortService::class.java).setAction(ACTION_CANCEL))
        }
    }

    @Inject lateinit var operations: LibraryOperationCoordinator

    private var runner: PortRunner? = null
    private lateinit var nm: NotificationManager
    @Inject
    lateinit var port: PortState
    @Inject
    lateinit var locale: AppLocale
    @Inject
    lateinit var environmentSetup: EnvironmentSetup
    @Inject
    lateinit var guestLauncher: GuestProcessLauncher
    @Inject
    lateinit var guestProxy: GuestProxy
    @Inject
    lateinit var completionCoordinator: PortCompletionCoordinator
    @Inject
    lateinit var paths: AppPaths

    /** Nothing binds to it: the service is started with Intents only. Nobody binds to it: the service is only ever started with Intents */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        // The channel has to exist before the first notification: its name follows the UI language, low importance
        // The notification channel must exist before the first notification: the name follows the UI language, importance low
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                locale.str(R.string.port_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The cancel comes as a plain Intent: kill the porter first, then mark the state, then end the service
        // Cancel is an ordinary Intent: kill the porter first, then mark the state, then stop the service
        if (intent?.action == ACTION_CANCEL) {
            val cancelled = runner
            val cancelledId = port.buildId
            runner = null
            port.cancel()
            cancelled?.cancel()
            port.history.firstOrNull { it.id == cancelledId }?.let(completionCoordinator::complete)
            // The notification has to follow the state too: before stopping it is "in progress" (not dismissible); after stopping a fake "in progress" one would linger
            nm.notify(1, notification())
            stopShown()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val game = intent?.getStringExtra(GAME) ?: return stop()
        if (port.running) return START_NOT_STICKY
        val keys = intent.getStringExtra(KEYS) ?: return stop()
        // The state goes up before the foreground notification: the UI turns at once
        // Bring the state up first, then attach the foreground notification: the UI switches immediately
        val cfg = GameConfig(
            touch = intent.getBooleanExtra(TOUCH, false),
            fps60 = intent.getBooleanExtra(FPS60, false),
            experimental = intent.getBooleanExtra(EXP, false),
            aliasHeadroom = intent.getIntExtra(ALIAS, ALIAS_AUTO),
            sharedFont = intent.getStringExtra(FONT) ?: "",
            mtReplay = intent.getBooleanExtra(MT, false),
            lowMem = intent.getBooleanExtra(LOW_MEM, false),
            allowDamaged = intent.getBooleanExtra(ALLOW_DAMAGED, false),
        )
        val began = try { operations.beginBuild(game, cfg) } catch (e: Exception) {
            AppLog.line("[RED] Build history could not be saved: ${e.message}")
            Toast.makeText(this, locale.str(R.string.build_history_unavailable), Toast.LENGTH_LONG).show()
            return stop()
        }
        if (!began) {
            startForeground(1, notification())
            stopShown()
            nm.cancel(1)   // no build began: nothing to report, and the detached notification would never go by itself
            return stop()
        }
        val taskId = port.buildId
        startForeground(1, notification())
        val handler = Handler(mainLooper)
        lateinit var taskRunner: PortRunner
        taskRunner = PortRunner(environmentSetup, guestLauncher, locale::str, File(paths.files, "nx2a/port_exit.txt")) { line ->
            handler.post {
                if (runner === taskRunner && port.running && port.buildId == taskId) {
                    port.onLine(line)
                    nm.notify(1, notification())
                }
            }
        }   // the log bundle takes the exit status: a port the system killed says so
        runner = taskRunner
        try {
            // The 60 fps stage fetches the community config from GitHub. The guest has no DNS, so the
            // porter needs the app's CONNECT proxy for that run; other ports stay offline.
            val proxyPort = if (intent.getBooleanExtra(FPS60, false)) guestProxy.ensure() else null
            taskRunner.port(
                game, keys, intent.getBooleanExtra(TOUCH, false),
                intent.getBooleanExtra(FPS60, false), intent.getBooleanExtra(EXP, false),
                intent.getIntExtra(ALIAS, ALIAS_AUTO),
                intent.getStringExtra(FONT) ?: "", intent.getStringExtra(FIRMWARE) ?: "",
                intent.getBooleanExtra(MT, false), intent.getStringExtra(PACK_DIR),
                intent.getBooleanExtra(LOW_MEM, false), intent.getBooleanExtra(ALLOW_DAMAGED, false),
                proxyPort = proxyPort,            ) {
                handler.post {
                    if (runner === taskRunner) {
                        port.finish()
                        port.history.firstOrNull { it.id == taskId }?.let(completionCoordinator::complete)
                        nm.notify(1, notification())
                        stopShown()
                        stopSelf()
                    }
                }
            }
        } catch (error: Exception) {
            runner = null
            taskRunner.cancel()
            port.onLine("[RED] Build executor could not start: ${error.message}")
            port.finish()
            port.history.firstOrNull { it.id == taskId }?.let(completionCoordinator::complete)
            Toast.makeText(this, locale.str(R.string.build_executor_unavailable), Toast.LENGTH_LONG).show()
            stopShown()
            nm.cancel(1)   // the build is over before it began: the detached notification would stay as it was
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** The extras are missing: there is nothing to start, so the service ends at once. The parameters are missing: there is nothing to start, so the service ends immediately */
    private fun stop(): Int {
        stopSelf(); return START_NOT_STICKY
    }

    private fun stopShown() {
        try {
            stopForeground(STOP_FOREGROUND_DETACH)
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        super.onDestroy()
    }


    /**
     * The notification: the game's name, where the port is now, and (once it ended) the result
     */
    private fun notification(): Notification {
        // Tapping it goes back to the app, on the tab where the port is shown
        // Tapping it returns to the app, landing on the page that shows the port
        val tap = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1)
                .putExtra(MainActivity.EXTRA_BUILD_ID, port.buildId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val what = when {
            port.running ->
                if (port.stageName.isEmpty()) locale.str(R.string.port_notification_running) else {
                    val stage = if (port.stageTitle != port.stageName) port.stageTitle
                                else listOfNotNull(port.stageName, port.stageStep.takeIf { it.isNotEmpty() }).joinToString(" · ")
                    locale.str(
                        R.string.port_stage_of,
                        port.stageOf,
                        port.stages,
                        stage
                    ) + (port.stageCount?.let { " · $it" } ?: "")
                }

            port.phase == PortPhase.DONE -> locale.str(
                R.string.port_done_path,
                File(port.outPath).name
            )

            port.phase == PortPhase.CANCELLED -> locale.str(R.string.common_cancelled)
            port.phase == PortPhase.INTERRUPTED -> locale.str(R.string.port_interrupted_short)
            else -> locale.str(R.string.port_failed_no_pack)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)   // the mark's shapes: the notification tints the silhouette
            // Use the marked graphic: the notification tints silhouettes to a single colour
            .setContentTitle(
                if (port.gameFile.isEmpty()) locale.str(R.string.app_name) else GameIdentity.displayName(
                    File(port.gameFile)
                )
            )
            .setContentText(what)
            .setProgress(100, (port.progress * 100).toInt(), port.running && port.progress <= 0f)
            .setOngoing(port.running)
            .setOnlyAlertOnce(true)
            .setContentIntent(tap)
            .build()
    }
}
