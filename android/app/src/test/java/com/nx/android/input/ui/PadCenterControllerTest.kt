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

/**
 * Controller-center state: layout selection, calibration, and profile storage.
 *
 * Layout is the only choice for how controller buttons are identified: by position (the four NS positions) or by labels
 * (the A/B/X/Y printed on the controller), the same model as upstream (a single `labels` bit there), stored per controller here.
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
    fun `by position the face buttons are the switch's four places`() {
        val f = Fixture()
        // Top is X, left is Y, right is A, bottom is B (by position)
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        assertEquals("a", f.controller.resolveTarget(7, PadMapping.Scan.EAST, 0))
        assertEquals("b", f.controller.resolveTarget(7, PadMapping.Scan.SOUTH, 0))
    }

    @Test
    fun `by label the face buttons are the ones the pad prints`() {
        val f = Fixture()
        f.controller.setLayout(f.info(), byLabel = true)
        // By label: top labeled Y is Y, left labeled X is X, bottom labeled A is A, right labeled B is B
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        assertEquals("a", f.controller.resolveTarget(7, PadMapping.Scan.SOUTH, 0))
        assertEquals("b", f.controller.resolveTarget(7, PadMapping.Scan.EAST, 0))
    }

    @Test
    fun `a controller that reports by its print is recognised`() {
        val f = Fixture()
        f.controller.select(7)
        // This controller encodes which letter is printed into the code: the Y-labeled one reports 308 (the left button's position)
        f.controller.startProbe()
        assertTrue(f.controller.probing)
        assertTrue(f.controller.probeKey(7, PadMapping.Scan.WEST, 0))
        assertFalse(f.controller.probing)
        assertTrue(f.controller.profile(f.info()).printCoded)

        // By position: the Y-labeled one (308) is on top → NS's X; the X-labeled one (307) is on the left → NS's Y
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
        // By label: Y-labeled is Y, X-labeled is X
        f.controller.setLayout(f.info(), byLabel = true)
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0))
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
    }

    @Test
    fun `a controller that reports by its position stays that way`() {
        val f = Fixture()
        f.controller.select(7)
        f.controller.startProbe()
        // The Y-labeled one is on top and reports 307
        assertTrue(f.controller.probeKey(7, PadMapping.Scan.NORTH, 0))
        assertFalse(f.controller.profile(f.info()).printCoded)
        // By position: the top button is NS's X
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0))
    }

    @Test
    fun `the probe only listens to the selected controller`() {
        val f = Fixture()
        f.controller.select(7)
        f.controller.startProbe()
        assertFalse(f.controller.probeKey(99, PadMapping.Scan.WEST, 0))
        assertTrue(f.controller.probing)
        // Other keys (not face buttons) are not recognized
        assertFalse(f.controller.probeKey(7, PadMapping.Scan.L1, 0))
        assertTrue(f.controller.probing)
        // After switching to another controller it is no longer recognized
        f.controller.select(99)
        assertFalse(f.controller.probing)
    }

    @Test
    fun `report mode detection recognizes the two Y positions without saving`() {
        val f = Fixture()
        assertEquals(true, f.controller.detectPrintCoded(PadMapping.Scan.WEST, 0))
        assertEquals(false, f.controller.detectPrintCoded(PadMapping.Scan.NORTH, 0))
        assertEquals(true, f.controller.detectPrintCoded(0, PadMapping.Key.BUTTON_Y))
        assertEquals(false, f.controller.detectPrintCoded(0, PadMapping.Key.BUTTON_X))
        assertFalse(f.controller.profile(f.info()).printCoded)
        assertTrue(f.controller.needsLayoutConfirmation(f.info()))
    }

    @Test
    fun `first play saves detection and layout together only on confirmation`() {
        val f = Fixture()
        assertTrue(f.controller.confirmLayout(f.info(), byLabel = true, printCoded = true))
        val saved = f.controller.profile(f.info())
        assertTrue(saved.labels)
        assertTrue(saved.printCoded)
        assertTrue(saved.layoutConfirmed)
        assertFalse(f.controller.needsLayoutConfirmation(f.info()))

        val reloaded = PadCenterController(f.store, devices = { f.devices })
        assertTrue(reloaded.profile(f.info()).labels)
        assertTrue(reloaded.profile(f.info()).printCoded)
    }

    @Test
    fun `the prompt test can resolve with its unsaved layout and detection`() {
        val f = Fixture()
        assertEquals("y", f.controller.resolveTarget(7, PadMapping.Scan.NORTH, 0, labels = true, printCoded = false))
        assertEquals("x", f.controller.resolveTarget(7, PadMapping.Scan.WEST, 0, labels = false, printCoded = true))
        assertFalse(f.controller.profile(f.info()).labels)
        assertFalse(f.controller.profile(f.info()).printCoded)
    }

    @Test
    fun `a new controller asks for its layout once`() {
        val f = Fixture()
        assertTrue(f.controller.needsLayoutConfirmation(f.info()))
        f.controller.setLayout(f.info(), byLabel = false)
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
        assertTrue(f.controller.setLayout(first, byLabel = false))
        assertFalse(f.controller.needsLayoutConfirmation(first))
        assertTrue(f.controller.needsLayoutConfirmation(second))
        assertTrue(f.controller.setLayout(second, byLabel = true))
        assertFalse(f.controller.needsLayoutConfirmation(second))
        assertFalse(f.controller.profile(first).labels)
        assertTrue(f.controller.profile(second).labels)
    }

    @Test
    fun `a temporary answer is handed to the game process but not reused after restart`() {
        val f = Fixture()
        val temporary = device(key = "temporary:7").copy(profilePersistent = false)
        f.devices = listOf(temporary)

        assertTrue(f.controller.setLayout(temporary, byLabel = true))
        assertFalse(f.controller.needsLayoutConfirmation(temporary))
        assertFalse(f.store.load().profiles.containsKey(temporary.profileKey))
        f.controller.reload()   // another game in this app session keeps the in-memory answer
        assertFalse(f.controller.needsLayoutConfirmation(temporary))

        val restarted = PadCenterController(f.store, devices = { f.devices })
        assertTrue(restarted.needsLayoutConfirmation(temporary))
        restarted.restoreSessionProfiles(f.controller.sessionProfiles())
        assertFalse(restarted.needsLayoutConfirmation(temporary))
        assertTrue(restarted.profile(temporary).labels)

        // A peer disappearing can turn an ambiguous id into a durable fingerprint before :play scans.
        val durableNow = temporary.copy(profileKey = "device:new", profilePersistent = true)
        val game = PadCenterController(f.store, devices = { listOf(durableNow) })
        game.restoreSessionProfiles(f.controller.sessionProfiles(), listOf(durableNow))
        assertTrue(game.profile(durableNow).labels)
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
            labels = true,
            layoutConfirmed = true,
        )))

        val reloaded = PadCenterController(f.store, devices = { listOf(temporary) })
        assertTrue(reloaded.needsLayoutConfirmation(temporary))
        assertFalse(reloaded.profile(temporary).labels)
    }

    @Test
    fun `a legacy temporary profile marked persistent is still ignored after restart`() {
        val f = Fixture()
        val temporary = device(key = "temporary:7").copy(profilePersistent = false)
        f.store.save(mapOf(temporary.profileKey to PadProfileStore.Profile(
            key = temporary.profileKey,
            persistent = true,
            labels = true,
            layoutConfirmed = true,
        )))

        val reloaded = PadCenterController(f.store, devices = { listOf(temporary) })
        assertTrue(reloaded.needsLayoutConfirmation(temporary))
        assertFalse(reloaded.profile(temporary).labels)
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
            labels = false,
            layoutConfirmed = true,
        )))
        f.controller.reload()

        // The peer disconnects while the old prompt is open; the player's answer must win.
        f.devices = listOf(durableNow)
        assertTrue(f.controller.setLayout(temporary, byLabel = true))
        assertFalse(f.controller.needsLayoutConfirmation(temporary))
        assertTrue(f.controller.profile(durableNow).labels)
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
            assertFalse(controller.setLayout(info, byLabel = true))
            assertTrue(controller.needsLayoutConfirmation(info))
            assertFalse(controller.profile(info).labels)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the layout belongs to the controller and is stored`() {
        val f = Fixture()
        f.controller.setLayout(f.info(), byLabel = true)
        assertEquals(1, f.changes)

        val reloaded = PadProfileStore(File(f.dir, PadProfileStore.FILE_NAME)).load().profiles
        val profile = reloaded[f.info().profileKey]
        assertNotNull(profile)
        assertTrue(profile!!.labels)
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
        // With nothing selected on the panel it shows the first device: the state must follow it too (otherwise "recognize key" comes up empty)
        f.controller.devicesChanged(f.devices)
        assertEquals(7, f.controller.selectedId)
        // Key recognition must target the current controller
        f.controller.startProbe()
        assertTrue(f.controller.probeKey(7, PadMapping.Scan.WEST, 0))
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
