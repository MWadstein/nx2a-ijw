package com.nx.android.data.drivers

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The probe, across a process boundary: [DriverProbeService] loads the driver in `:probe` and answers through
 * a [ResultReceiver]. A driver that crashes that process never answers; a driver that hangs never answers
 * either, so the timeout is a refusal like any other - the app must not wait on a driver it cannot trust.
 */
@Singleton
class DeviceDriverProbe @Inject constructor(
    @ApplicationContext private val context: Context,
) : DriverProbe {

    override suspend fun probe(library: File): DriverProbe.Outcome {
        val outcome = probeBlocking(library)
        Log.i("DriverProbe", "${library.name}: $outcome")
        return outcome
    }

    private suspend fun probeBlocking(library: File): DriverProbe.Outcome =
        withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                // The handler is built per probe, not at construction: a Handler needs a Looper, and tests
                // (and Hilt's construction on a plain JVM) have none.
                val answer = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                        if (continuation.isActive) {
                            continuation.resume(
                                DriverProbe.Outcome.entries.getOrElse(resultCode) { DriverProbe.Outcome.NO_ANSWER },
                            )
                        }
                    }
                }
                val intent = Intent(context, DriverProbeService::class.java)
                    .putExtra(DriverProbeService.EXTRA_LIBRARY, library.absolutePath)
                    // Android requires the loader's hooks to be loaded from the app's native library folder
                    .putExtra(DriverProbeService.EXTRA_HOOKS, context.applicationInfo.nativeLibraryDir)
                    .putExtra(DriverProbeService.EXTRA_RESULT, answer)
                context.startService(intent)
            }
        } ?: DriverProbe.Outcome.NO_ANSWER

    private companion object {
        /** A driver still not loaded after this long is one the player would only see as a frozen app. */
        const val TIMEOUT_MS = 20_000L
    }
}
