package com.nx.android.feature.onboarding

import com.nx.android.appstate.OnboardingState
import com.nx.android.domain.ObFacts
import com.nx.android.domain.ObStep

/**
 * Fake state for previews: a few variants for each onboarding step.
 *
 * There are no @Preview functions here — previews live in their own component files (the IDE convention: a preview next to the component it previews),
 * and this file holds only the data they share.
 */

/**
 * One fake state: [step] is which step it is at, and the rest is what that step sees.
 *
 * The facts ([OnboardingUiState.facts]) and the fields that step sees are two sides of the same thing, so they are given together here.
 */
internal fun previewState(
    step: ObStep,
    storageOk: Boolean = true,
    freeGB: Long = 42,
    batteryOk: Boolean = true,
    envReady: Boolean = false,
    unpacking: Boolean = false,
    unpackProgress: Int = 0,
    unpackError: String = "",
    keysPath: String = "",
    keysOk: Boolean = false,
    keysChecking: Boolean = false,
    keysDetail: String = "",
    keysSkipped: Boolean = false,
): OnboardingUiState = OnboardingUiState(
    active = true,
    step = step,
    facts = ObFacts(
        storageOk = storageOk,
        freeGB = freeGB,
        neededGB = OnboardingState.NEEDED_GB,
        envReady = envReady,
        keysPath = keysPath,
        keysOk = keysOk,
        keysSkipped = keysSkipped,
        batteryOk = batteryOk,
    ),
    envReady = envReady,
    unpacking = unpacking,
    unpackProgress = unpackProgress,
    unpackError = unpackError,
    keysOk = keysOk,
    keysChecking = keysChecking,
    keysPath = keysPath,
    keysDetail = keysDetail,
    keysSkipped = keysSkipped,
)

/** Actions in a preview: doing nothing when tapped */
internal fun previewActions() = OnboardingActions(
    onNext = {},
    onBack = {},
    onOpenLibrary = {},
    onAskStorage = {},
    onAskBattery = {},
    onUnpack = {},
    onChooseKeysFile = {},
    onKeysSkippedChange = {},
)
