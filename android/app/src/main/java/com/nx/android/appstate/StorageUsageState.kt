package com.nx.android.appstate

import android.os.Process
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nx.android.core.storage.AppPaths
import com.nx.android.domain.StorageUsage
import com.nx.android.domain.StorageUsageController
import com.nx.android.domain.library.GameLibraryRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * State behind the Storage section: how much each game in the library takes (workspace + pack), and the total.
 *
 * The measurement is **deliberately** a file walk, so this layer bounds its cost:
 *
 * - The gate sits in the UI (visible for less than [GATE_MS] means no walk at all);
 * - The walk runs on a background low-priority single thread ([background]) and does not compete with UI rendering;
 * - Each segment has a budget (file count / time); hitting it is presented as a "lower bound" (see `domain/StorageUsage`);
 * - Cancellation goes through coroutines: leaving the section / switching sections / closing the page / going to the background ⇒ the walk stops at the next cancellation point, and the part already measured stays as the lower bound;
 * - The result is persisted (`files/usage.json`) and reused directly for the rest of the day, without walking again.
 */
@Singleton
class StorageUsageState @Inject constructor(
    private val paths: AppPaths,
    private val library: LibraryState,
    private val libraryRepository: GameLibraryRepository,
) : StorageUsageController {

    /** State the panel sees */
    override var snapshot by mutableStateOf(StorageUsage.Snapshot()); private set

    /**
     * Dedicated low-priority thread for the walk: it does not compete with UI rendering or the game for cores.
     *
     * `Process.setThreadPriority` only affects the thread that **calls it**, so it must be the first line of
     * the thread body, not inside the thread factory (the factory runs on the thread creating the thread).
     */
    private val background: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({
            runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            }
            r.run()
        }, "storage-usage-scan").apply { priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()

    /**
     * Read back the persisted snapshot (no walk if it was measured today).
     *
     * The snapshot is the proof that "it was measured once today, so don't measure again": the panel reads it
     * on entry and uses it directly if it is fresh enough.
     */
    override fun load() {
        if (snapshot.items.isNotEmpty() || snapshot.scannedAt > 0L) return
        val loaded = StorageUsage.read(snapshotFile()) ?: return
        snapshot = loaded
    }

    /**
     * Skeleton of the list: one entry per game in the library (workspace + its pack), with a catch-all entry at the end.
     *
     * It walks no directories — it only lays out what is to be measured (the numbers from the previous run are
     * carried over as-is). Building it reads each volume's port directory (to recognise packs), so it runs on a
     * background thread.
     */
    override suspend fun prepare() {
        val gameSnapshot = library.visible()        // Read on the main thread: the library list
        val items = withContext(background) { libraryRepository.usageItems(gameSnapshot) }
        val previous = snapshot.items.associateBy { it.id }
        snapshot = snapshot.copy(
            items = items.map { item ->
                val old = previous[item.id]
                // Segment by segment: a match requires the same path and role
                val oldParts = old?.parts?.associateBy { it.role to it.path } ?: emptyMap()
                val sameShape = old != null && old.parts.size == item.parts.size &&
                    item.parts.all { oldParts.containsKey(it.role to it.path) }
                item.copy(
                    parts = item.parts.map { p ->
                        val o = oldParts[p.role to p.path]
                        // Bring over the previous run's **numbers** only, with the current state: unreachable is unreachable.
                        // Overlaying the previous run's "measured" state onto "the card is gone" ⇒ the panel would say "pack 0 B",
                        // which is making a number up (the segment is not reachable at all).
                        if (o != null && p.state == StorageUsage.State.PENDING &&
                            (o.state == StorageUsage.State.DONE || o.state == StorageUsage.State.PARTIAL))
                            p.copy(bytes = o.bytes, files = o.files, state = o.state)
                        else p
                    },
                    // Every segment is still the same ⇒ the fingerprint is still valid (no re-measure needed today)
                    fingerprint = if (sameShape) old!!.fingerprint else "",
                )
            },
        )
    }

    /**
     * Measure once (not if it was measured today and that measurement covers the current content), then persist.
     *
     * The measurement advances on the caller's context (the panel calls it from `LaunchedEffect`); only the
     * walk itself is on a background thread. Closing the panel / switching sections ⇒ the coroutine is
     * cancelled ⇒ the walk stops at the next cancellation point; the segment already measured stays on its
     * entry as a lower bound, marked as partial. **Nothing is persisted unless the measurement finished**: half
     * a set of numbers is not "measured today".
     */
    override suspend fun scan(force: Boolean) {
        val result = StorageUsage.scanAndSave(
            snapshot = snapshot,
            target = snapshotFile(),
            force = force,
            publish = { snapshot = it },
            fingerprintOf = { dir -> withContext(background) { StorageUsage.fingerprintOf(dir) } },
        ) { dir, acc ->
            withContext(background) { StorageUsage.measure(dir, acc) }
        }
        snapshot = result
    }

    private fun snapshotFile(): File = File(paths.files, "usage.json")

    companion object {
        /**
         * Mis-tap guard gate: if the panel is visible for less than this, do not measure.
         *
         * Players often "tap in and immediately back out"; the gate makes that visit **zero walks**.
         */
        const val GATE_MS = StorageUsage.SCAN_GATE_MS
    }
}
