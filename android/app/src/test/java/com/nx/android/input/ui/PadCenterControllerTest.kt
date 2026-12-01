package com.nx.android.input.ui

import com.nx.android.input.GamepadScan
import com.nx.android.input.PadCalibration
import com.nx.android.input.PadMapping
import com.nx.android.input.PadProfileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A controller connected to the phone (GameSir-X5 Lite). */
private fun device(id: Int = 7, key: String = "device:abc") = GamepadScan.Info(
    id = id,
    name = "GameSir-X5 Lite",
    vibration = true,
    descriptor = "GameSir-X5 Lite",
    vendorId = 48879,
    productId = 57005,
    axes = setOf(0, 1),
    profileKey = key,
    profilePersistent = true,
    capabilitySignature = "sig",
    modelTemplateKey = null,
    requiresProfileConfirmation = false,
)

/** The four answers a Switch-mode pad gives: top X 307, right A 304, bottom B 305, left Y 308. */
private val legendAnswers = listOf(307, 304, 305, 308)

/** The four answers a pad that reports by position gives. */
private val positionAnswers = listOf(307, 305, 304, 308)

/**
 * Controller-center state: the four-point answer, calibration, and profile storage.
 *
 * The face buttons are the only thing the question asks: it records the code each of the four positions sends, and the
 * game's X/A/B/Y follow those codes. There is no by-position/by-label switch and no reporting-mode probe.
 */
class PadCenterControllerTest {

    private class Fixture {
        val dir: File = Files.createTempDirectory("nx2a-pad-center").toFile()
        val store = PadProfileStore(File(dir, PadProfileStore.FILE_NAME))
        var devices = listOf(device())
        val controller: PadCenterController
        var changes = 0

        init {
            controller = PadCenterController(
                store = store,
                onChanged = { changes++ },
                devices = { devices },
            )
        }

        fun info() = devices.first()
    }

    @Test
    fun `without an answer the standard positional table applies`() {
        val f = Fixture()
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        assertEquals("a", f.controller.resolveTarget(7, PadMapping.Scan.EAST, 0))
        assertEquals("b", f.controller.resolveTarget(7, PadMapping.Scan.SOUTH, 0))
    }

    @Test
    fun `the four answers decide the diamond`() {
        val f = Fixture()
        f.controller.confirmLayout(f.info(), legendAnswers, emptyList())
        // Switch mode: the right-hand button (its printed A) reports 304 and is the game's A; the bottom (B) is B.
        assertEquals("a", f.controller.resolveTarget(7, PadMapping.Scan.SOUTH, 0))
        assertEquals("b", f.controller.resolveTarget(7, PadMapping.Scan.EAST, 0))
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        // the rest of the controller does not move
        assertEquals("l", f.controller.resolveTarget(7, PadMapping.Scan.L1, 0))
        assertEquals("plus", f.controller.resolveTarget(7, PadMapping.Scan.START, 0))
    }

    @Test
    fun `the key codes carry the answer when the pad sends no scan codes`() {
        val f = Fixture()
        val info = device()
        f.devices = listOf(info)
        f.controller.confirmLayout(
            info,
            emptyList(),
            listOf(PadMapping.Key.BUTTON_X, PadMapping.Key.BUTTON_A, PadMapping.Key.BUTTON_B, PadMapping.Key.BUTTON_Y),
        )
        assertEquals("x", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_X))
        assertEquals("a", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_A))
        assertEquals("b", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_B))
        assertEquals("y", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_Y))
    }

    @Test
    fun `first play saves the four answers only on confirmation`() {
        val f = Fixture()
        assertTrue(f.controller.needsLayoutConfirmation(f.info()))
        assertTrue(f.controller.confirmLayout(f.info(), legendAnswers, emptyList()))
        val saved = f.controller.profile(f.info())
        assertEquals(legendAnswers, saved.face)
        assertTrue(saved.layoutConfirmed)
        assertFalse(f.controller.needsLayoutConfirmation(f.info()))

        val reloaded = PadCenterController(f.store, devices = { f.devices })
        assertEquals(legendAnswers, reloaded.profile(f.info()).face)
        assertFalse(reloaded.needsLayoutConfirmation(f.info()))
    }

    @Test
    fun `a new controller asks for its answers once`() {
        val f = Fixture()
        assertTrue(f.controller.needsLayoutConfirmation(f.info()))
        f.controller.confirmLayout(f.info(), positionAnswers, emptyList())
        assertFalse(f.controller.needsLayoutConfirmation(f.info()))
        val reloaded = PadCenterController(PadProfileStore(File(f.dir, PadProfileStore.FILE_NAME)), devices = { f.devices })
        assertFalse(reloaded.needsLayoutConfirmation(f.info()))
    }

    @Test
    fun `two connected controllers answer independently`() {
        val f = Fixture()
        val first = device(id = 7, key = "device:first")
        val second = device(id = 8, key = "device:second")
        f.devices = listOf(first, second)

        assertTrue(f.controller.needsLayoutConfirmation(first))
        assertTrue(f.controller.needsLayoutConfirmation(second))
        assertTrue(f.controller.confirmLayout(first, positionAnswers, emptyList()))
        assertFalse(f.controller.needsLayoutConfirmation(first))
        assertTrue(f.controller.needsLayoutConfirmation(second))
        assertTrue(f.controller.confirmLayout(second, legendAnswers, emptyList()))
        assertFalse(f.controller.needsLayoutConfirmation(second))
        assertEquals(positionAnswers, f.controller.profile(first).face)
        assertEquals(legendAnswers, f.controller.profile(second).face)
        // and each one's answers apply to its own codes
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("a", f.controller.resolveTarget(8, PadMapping.Scan.SOUTH, 0))
    }

    @Test
    fun `a temporary answer is handed to the game process but not reused after restart`() {
        val f = Fixture()
        val temporary = device(key = "temporary:7").copy(profilePersistent = false)
        f.devices = listOf(temporary)

        assertTrue(f.controller.confirmLayout(temporary, legendAnswers, emptyList()))
        assertFalse(f.controller.needsLayoutConfirmation(temporary))
        assertFalse(f.store.load().profiles.containsKey(temporary.profileKey))
        f.controller.reload()   // another game in this app session keeps the in-memory answer
        assertFalse(f.controller.needsLayoutConfirmation(temporary))

        val restarted = PadCenterController(f.store, devices = { f.devices })
        assertTrue(restarted.needsLayoutConfirmation(temporary))
        restarted.restoreSessionProfiles(f.controller.sessionProfiles())
        assertFalse(restarted.needsLayoutConfirmation(temporary))
        assertEquals(legendAnswers, restarted.profile(temporary).face)

        // A peer disappearing can turn an ambiguous id into a durable fingerprint before :play scans.
        val durableNow = temporary.copy(profileKey = "device:new", profilePersistent = true)
        val game = PadCenterController(f.store, devices = { listOf(durableNow) })
        game.restoreSessionProfiles(f.controller.sessionProfiles(), listOf(durableNow))
        assertEquals(legendAnswers, game.profile(durableNow).face)
        assertEquals(durableNow.profileKey, game.profile(durableNow).key)
        assertFalse(game.profile(durableNow).persistent)
    }

    @Test
    fun `an old temporary profile on disk is not another controller's answer`() {
        val f = Fixture()
        val temporary = device(key = "temporary:7").copy(profilePersistent = false)
        f.store.save(mapOf(temporary.profileKey to PadProfileStore.Profile(
            key = temporary.profileKey,
            persistent = false,
            face = legendAnswers,
        )))

        val reloaded = PadCenterController(f.store, devices = { listOf(temporary) })
        assertTrue(reloaded.needsLayoutConfirmation(temporary))
        assertTrue(reloaded.profile(temporary).face.isEmpty())
    }

    @Test
    fun `a legacy temporary profile marked persistent is still ignored after restart`() {
        val f = Fixture()
        val temporary = device(key = "temporary:7").copy(profilePersistent = false)
        f.store.save(mapOf(temporary.profileKey to PadProfileStore.Profile(
            key = temporary.profileKey,
            persistent = true,
            face = legendAnswers,
        )))

        val reloaded = PadCenterController(f.store, devices = { listOf(temporary) })
        assertTrue(reloaded.needsLayoutConfirmation(temporary))
        assertTrue(reloaded.profile(temporary).face.isEmpty())
    }

    @Test
    fun `a prompt confirmation follows the same device when its identity changes`() {
        val f = Fixture()
        val temporary = device(id = 7, key = "temporary:7").copy(profilePersistent = false)
        val peer = device(id = 8, key = "temporary:8").copy(profilePersistent = false)
        f.devices = listOf(temporary, peer)
        val durableNow = temporary.copy(profileKey = "device:new", profilePersistent = true)
        f.store.save(mapOf(durableNow.profileKey to PadProfileStore.Profile(
            key = durableNow.profileKey,
            face = positionAnswers,
        )))
        f.controller.reload()

        // The peer disconnects while the old prompt is open; the player's answer must win.
        f.devices = listOf(durableNow)
        assertTrue(f.controller.confirmLayout(temporary, legendAnswers, emptyList()))
        assertFalse(f.controller.needsLayoutConfirmation(temporary))
        assertEquals(legendAnswers, f.controller.profile(durableNow).face)
        assertTrue(f.controller.profile(durableNow).layoutConfirmed)
        assertEquals(durableNow.profileKey, f.controller.profile(durableNow).key)
    }

    @Test
    fun `a failed durable save does not confirm the layout`() {
        val dir = Files.createTempDirectory("nx2a-pad-center").toFile()
        try {
            val blocked = File(dir, PadProfileStore.FILE_NAME)
            assertTrue(blocked.mkdirs())
            val info = device()
            val controller = PadCenterController(PadProfileStore(blocked), devices = { listOf(info) })
            assertFalse(controller.confirmLayout(info, legendAnswers, emptyList()))
            assertTrue(controller.needsLayoutConfirmation(info))
            assertTrue(controller.profile(info).face.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the answers belong to the controller and are stored`() {
        val f = Fixture()
        f.controller.confirmLayout(f.info(), legendAnswers, emptyList())
        assertEquals(1, f.changes)

        val reloaded = PadProfileStore(File(f.dir, PadProfileStore.FILE_NAME)).load().profiles
        val profile = reloaded[f.info().profileKey]
        assertNotNull(profile)
        assertEquals(legendAnswers, profile!!.face)
    }

    @Test
    fun `the calibration belongs to the controller`() {
        val f = Fixture()
        f.controller.setCalibration(f.info(), PadCalibration(deadzone = 0.25f, trigger = 0.6f))

        val profile = f.controller.profile(f.info())
        assertEquals(0.25f, profile.calibration.deadzone, 0.0001f)
        assertEquals(0.6f, profile.calibration.trigger, 0.0001f)
    }

    @Test
    fun `the resolved target is the game key the player sees`() {
        val f = Fixture()
        // The factory mapping is positional: the bottom button is the game's B, and the right button is the game's A
        assertEquals("b", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_A))
        assertEquals("a", f.controller.resolveTarget(7, 0, PadMapping.Key.BUTTON_B))
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
    }

    @Test
    fun `the position wins over the key code's name`() {
        val f = Fixture()
        // Nintendo controllers call the top button BUTTON_Y (keyCode 100) and the left one BUTTON_X:
        // Android names differ between vendors' controllers; position is what decides
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, PadMapping.Key.BUTTON_Y))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, PadMapping.Key.BUTTON_X))
        // A controller with a generic key layout: name and position already line up
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, PadMapping.Key.BUTTON_X))
        assertEquals("b", f.controller.resolveTarget(7, PadMapping.Scan.SOUTH, PadMapping.Key.BUTTON_A))
    }

    @Test
    fun `the panel picks the first controller when nothing is selected`() {
        val f = Fixture()
        // With nothing selected on the panel it shows the first device: the state must follow it too
        f.controller.devicesChanged(f.devices)
        assertEquals(7, f.controller.selectedId)
    }

    @Test
    fun `a controller that goes away leaves the panel`() {
        val f = Fixture()
        f.controller.select(7)
        f.devices = emptyList()
        f.controller.devicesChanged(f.devices)
        assertEquals(null, f.controller.selectedId)
    }
}
