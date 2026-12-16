package ai.rootforge.os.desktopmode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopModeTest {
    private val vs = CompanionPackage(
        packageName = VictorSuite.PACKAGE,
        certSha256 = "aa".repeat(32),
        exportsRunCommand = true,
        exportsDesktopAction = false,
    )

    @Test
    fun packageIsVictorSuitesTermuxId() {
        assertEquals("com.termux", VictorSuite.PACKAGE)
        assertTrue(VictorSuite.CANDIDATE_PACKAGES.contains("com.termux"))
        assertTrue(VictorSuite.CANDIDATE_PACKAGES.contains("ai.victorsuite.app"))
    }

    @Test
    fun missingCompanionIsAHintNotACrash() {
        val view = DesktopMode.probe(emptyList(), pinned = null)
        assertEquals(DesktopModeStatus.NOT_INSTALLED, view.status)
        assertFalse(view.canLaunch)
        assertFalse(view.needsPin)
        assertTrue(view.body.contains("will not crash"))
        assertNull(DesktopMode.intentFor(view, DesktopModeOp.START))
    }

    @Test
    fun installedWithoutEntrypointIsNotSupportedYet() {
        val found = vs.copy(exportsRunCommand = false, exportsDesktopAction = false)
        val view = DesktopMode.probe(listOf(found), pinned = null)
        assertEquals(DesktopModeStatus.INSTALLED_NO_ENTRYPOINT, view.status)
        assertFalse(view.canLaunch)
        assertTrue(view.body.contains("docs/DESKTOP_MODE.md"))
        assertTrue(view.body.contains(VictorSuite.ACTION_DESKTOP_MODE))
    }

    @Test
    fun firstSightNeedsAPinBeforeAnyIntent() {
        val view = DesktopMode.probe(listOf(vs), pinned = null)
        assertEquals(DesktopModeStatus.NEEDS_PIN, view.status)
        assertTrue(view.needsPin)
        assertFalse(view.canLaunch)
        assertEquals(VictorSuite.PACKAGE, view.packageName)
        assertNull(DesktopMode.intentFor(view, DesktopModeOp.START))
    }

    @Test
    fun certChangeRefusesTheOldPin() {
        val pin = PinnedCompanion(VictorSuite.PACKAGE, "bb".repeat(32))
        val view = DesktopMode.probe(listOf(vs), pin)
        assertEquals(DesktopModeStatus.CERT_CHANGED, view.status)
        assertTrue(view.needsPin)
        assertFalse(view.canLaunch)
        assertNull(DesktopMode.intentFor(view, DesktopModeOp.SETUP))
    }

    @Test
    fun matchingPinWithRunCommandBuildsAConstrainedIntent() {
        val pin = PinnedCompanion(vs.packageName, vs.certSha256)
        val view = DesktopMode.probe(listOf(vs), pin)
        assertEquals(DesktopModeStatus.READY_RUN_COMMAND, view.status)
        assertTrue(view.canLaunch)
        assertEquals("RUN_COMMAND", view.transportLabel)
        val spec = DesktopMode.intentFor(view, DesktopModeOp.START)!!
        assertEquals(VictorSuite.RUN_COMMAND_ACTION, spec.action)
        assertEquals(VictorSuite.RUN_COMMAND_SERVICE, spec.className)
        assertEquals(VictorSuite.RUN_COMMAND_PERMISSION, spec.permission)
        assertTrue(spec.isService)
        assertEquals(VictorSuite.BASH_PATH, spec.stringExtras[VictorSuite.EXTRA_COMMAND_PATH])
        val args = spec.stringArrayExtras[VictorSuite.EXTRA_ARGUMENTS]!!
        assertEquals(listOf("-lc", DesktopMode.runCommandLine(DesktopModeOp.START)), args)
        assertTrue(args[1].contains("rootforge-desktop-mode start"))
        assertFalse(args[1].contains("; rm"))
        assertEquals(false, spec.booleanExtras[VictorSuite.EXTRA_BACKGROUND])
        for (op in DesktopModeOp.entries) {
            val line = DesktopMode.runCommandLine(op)
            assertTrue(line.contains(op.wire))
            assertTrue("operation must be a token, not interpolated UI text", op.wire.matches(Regex("[a-z]+")))
        }
    }

    @Test
    fun dedicatedActionPreferredOverRunCommand() {
        val found = vs.copy(exportsDesktopAction = true)
        val pin = PinnedCompanion(found.packageName, found.certSha256)
        val view = DesktopMode.probe(listOf(found), pin)
        assertEquals(DesktopModeStatus.READY_DEDICATED, view.status)
        val spec = DesktopMode.intentFor(view, DesktopModeOp.SETUP)!!
        assertEquals(VictorSuite.ACTION_DESKTOP_MODE, spec.action)
        assertEquals(VictorSuite.PERMISSION_DESKTOP_MODE, spec.permission)
        assertEquals("setup", spec.stringExtras[VictorSuite.EXTRA_OPERATION])
        assertEquals(VictorSuite.DEFAULT_DISPLAY, spec.stringExtras[VictorSuite.EXTRA_DISPLAY])
        assertFalse(spec.stringArrayExtras.containsKey(VictorSuite.EXTRA_ARGUMENTS))
    }

    @Test
    fun candidateOrderPrefersTermuxPackage() {
        val other = CompanionPackage("ai.victorsuite.app", "cc".repeat(32), exportsRunCommand = true, exportsDesktopAction = true)
        val picked = DesktopMode.pick(listOf(other, vs))
        assertEquals(VictorSuite.PACKAGE, picked!!.packageName)
    }

    @Test
    fun unknownPackagesAreIgnored() {
        val stranger = CompanionPackage("com.malware", "dd".repeat(32), true, true)
        assertNull(DesktopMode.pick(listOf(stranger)))
        val view = DesktopMode.probe(listOf(stranger), pinned = null)
        assertEquals(DesktopModeStatus.NOT_INSTALLED, view.status)
    }

    @Test
    fun pinWireRoundTrip() {
        val pin = PinnedCompanion("com.termux", "ab".repeat(32))
        assertEquals("com.termux:" + "ab".repeat(32), pin.wire())
        assertEquals(pin, PinnedCompanion.parse(pin.wire()))
        assertNull(PinnedCompanion.parse(""))
        assertNull(PinnedCompanion.parse("com.termux"))
        assertNull(PinnedCompanion.parse(":abcd"))
        assertNull(PinnedCompanion.parse("com.termux:"))
    }

    @Test
    fun opFromWireRejectsJunk() {
        assertEquals(DesktopModeOp.START, DesktopModeOp.fromWire("start"))
        assertEquals(DesktopModeOp.STATUS, DesktopModeOp.fromWire("status"))
        assertNull(DesktopModeOp.fromWire("rm -rf /"))
        assertNull(DesktopModeOp.fromWire("START"))
        assertNull(DesktopModeOp.fromWire(""))
    }

    @Test
    fun runCommandLineNeverTakesCallerText() {
        val line = DesktopMode.runCommandLine(DesktopModeOp.STOP)
        assertTrue(line.startsWith("command -v rootforge-desktop-mode"))
        assertTrue(line.contains("exec rootforge-desktop-mode stop"))
        assertNotNull(DesktopMode.dedicatedIntent(VictorSuite.PACKAGE, DesktopModeOp.STOP))
    }

    @Test
    fun notInstalledNamesAnyTermuxBuild() {
        val view = DesktopMode.probe(emptyList(), null)
        assertEquals("Termux is not installed", view.headline)
        assertTrue(view.body.contains("any Termux build"))
        assertTrue(view.body.contains("VictorSuite"))
    }

    @Test
    fun plainTermuxIsLabelledTermuxAndVictorSuiteOnlyWhenProven() {
        val termux = CompanionPackage("com.termux", "cd".repeat(32), exportsRunCommand = true, exportsDesktopAction = false)
        val victor = CompanionPackage("com.termux", "cd".repeat(32), exportsRunCommand = true, exportsDesktopAction = true)
        val victorId = CompanionPackage("ai.victorsuite.app", "cd".repeat(32), exportsRunCommand = true, exportsDesktopAction = false)
        assertEquals("Termux", DesktopMode.companionLabel(termux))
        assertEquals("VictorSuite", DesktopMode.companionLabel(victor))
        assertEquals("VictorSuite", DesktopMode.companionLabel(victorId))
        assertEquals("Confirm this is your Termux", DesktopMode.probe(listOf(termux), null).headline)
    }

    @Test
    fun anyTermuxCertificateWorksOncePinned() {
        // F-Droid, GitHub and VictorSuite builds are signed with different keys; the pin is trust-on-first-use.
        for (cert in listOf("01".repeat(32), "fe".repeat(32), "7a".repeat(32))) {
            val pkg = CompanionPackage("com.termux", cert, exportsRunCommand = true, exportsDesktopAction = false)
            val view = DesktopMode.probe(listOf(pkg), PinnedCompanion("com.termux", cert))
            assertEquals(DesktopModeStatus.READY_RUN_COMMAND, view.status)
            assertTrue(view.canLaunch)
            assertNotNull(DesktopMode.intentFor(view, DesktopModeOp.START))
        }
    }

    @Test
    fun switchingTermuxBuildsAsksForANewPin() {
        val pkg = CompanionPackage("com.termux", "01".repeat(32), exportsRunCommand = true, exportsDesktopAction = false)
        val view = DesktopMode.probe(listOf(pkg), PinnedCompanion("com.termux", "fe".repeat(32)))
        assertEquals(DesktopModeStatus.CERT_CHANGED, view.status)
        assertTrue(view.body.contains("Moving between Termux builds"))
        assertFalse(view.canLaunch)
    }

    @Test
    fun x11HintFollowsTermuxX11() {
        val pkg = CompanionPackage("com.termux", "01".repeat(32), exportsRunCommand = true, exportsDesktopAction = false)
        val pin = PinnedCompanion("com.termux", "01".repeat(32))
        val without = DesktopMode.probe(listOf(pkg), pin, x11Installed = false)
        val with = DesktopMode.probe(listOf(pkg), pin, x11Installed = true)
        assertTrue(without.body.contains(VictorSuite.TERMUX_X11_PACKAGE))
        assertTrue(without.body.contains("falls back to VNC"))
        assertFalse(with.body.contains("falls back to VNC"))
        assertTrue(with.x11Installed)
    }

    @Test
    fun oldTermuxWithoutRunCommandIsToldToUpdate() {
        val pkg = CompanionPackage("com.termux", "01".repeat(32), exportsRunCommand = false, exportsDesktopAction = false)
        val view = DesktopMode.probe(listOf(pkg), null)
        assertEquals(DesktopModeStatus.INSTALLED_NO_ENTRYPOINT, view.status)
        assertTrue(view.body.contains("update Termux"))
    }

    @Test
    fun editionGoesOnlyWithSetup() {
        val pkg = CompanionPackage("com.termux", "01".repeat(32), exportsRunCommand = true, exportsDesktopAction = false)
        val view = DesktopMode.probe(listOf(pkg), PinnedCompanion("com.termux", "01".repeat(32)))
        val setup = DesktopMode.intentFor(view, DesktopModeOp.SETUP, edition = DesktopEdition.LXQT)!!
        assertTrue(setup.stringArrayExtras[VictorSuite.EXTRA_ARGUMENTS]!![1].contains("rootforge-desktop-mode setup lxqt "))
        val start = DesktopMode.intentFor(view, DesktopModeOp.START, edition = DesktopEdition.LXQT)!!
        val line = start.stringArrayExtras[VictorSuite.EXTRA_ARGUMENTS]!![1]
        assertTrue(line.contains("rootforge-desktop-mode start "))
        assertFalse(line.contains("lxqt"))
    }

    @Test
    fun dedicatedSetupCarriesTheEdition() {
        val spec = DesktopMode.dedicatedIntent("com.termux", DesktopModeOp.SETUP, edition = DesktopEdition.MATE)
        assertEquals("mate", spec.stringExtras[VictorSuite.EXTRA_EDITION])
        val stop = DesktopMode.dedicatedIntent("com.termux", DesktopModeOp.STOP, edition = DesktopEdition.MATE)
        assertFalse(stop.stringExtras.containsKey(VictorSuite.EXTRA_EDITION))
    }

    @Test
    fun editionTokensAreFixedWords() {
        DesktopEdition.entries.forEach { assertTrue(it.wire.matches(Regex("[a-z]+"))) }
        assertEquals(DesktopEdition.XFCE, DesktopEdition.fromWire("xfce"))
        assertNull(DesktopEdition.fromWire("kde"))
        assertEquals(listOf("xfce", "lxqt", "mate"), DesktopEdition.entries.map { it.wire })
    }
}
