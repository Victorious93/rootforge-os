package ai.rootforge.os.debloat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebloatTest {
    private fun row(pkg: String, state: PackageState = PackageState.INSTALLED) =
        DebloatRow(DebloatCatalog.byPackage.getValue(pkg), state)

    @Test
    fun catalogIsWellFormed() {
        val pkgs = DebloatCatalog.entries.map { it.packageName }
        assertEquals("duplicate package", pkgs.size, pkgs.toSet().size)
        DebloatCatalog.entries.forEach {
            assertTrue(it.packageName, Debloat.isValidPackageName(it.packageName))
            assertTrue(it.label.isNotBlank() && it.note.isNotBlank() && it.maker.isNotBlank())
            if (it.packageName in Debloat.NEVER) assertEquals(it.packageName, RemovalLevel.UNSAFE, it.level)
        }
    }

    @Test
    fun parsesPmListOutput() {
        val out = "WARNING: linker: something\npackage:com.facebook.katana\npackage:/system/app/X/X.apk=com.miui.analytics\n\npackage:bad name\n"
        assertEquals(setOf("com.facebook.katana", "com.miui.analytics"), Debloat.parsePackageList(out))
    }

    @Test
    fun stateJoinsTheThreeListings() {
        val all = setOf("a.b", "c.d", "e.f")
        val installed = setOf("a.b", "e.f")
        val disabled = setOf("e.f")
        assertEquals(PackageState.INSTALLED, Debloat.state("a.b", all, installed, disabled))
        assertEquals(PackageState.REMOVED, Debloat.state("c.d", all, installed, disabled))
        assertEquals(PackageState.DISABLED, Debloat.state("e.f", all, installed, disabled))
        assertEquals(PackageState.ABSENT, Debloat.state("g.h", all, installed, disabled))
    }

    @Test
    fun rowsHideExpertAndAbsentUnlessAsked() {
        val all = setOf("com.facebook.katana", "com.android.vending", "com.android.systemui")
        val normal = Debloat.rows(DebloatCatalog.entries, all, all, emptySet(), showExpert = false)
        assertEquals(listOf("com.facebook.katana"), normal.map { it.entry.packageName })
        val expert = Debloat.rows(DebloatCatalog.entries, all, all, emptySet(), showExpert = true)
        assertEquals(listOf("com.facebook.katana", "com.android.vending", "com.android.systemui"), expert.map { it.entry.packageName })
    }

    @Test
    fun commandsKeepTheApkAndActOnUserZero() {
        assertEquals("pm uninstall -k --user 0 com.facebook.katana", Debloat.command(DebloatAction.REMOVE, "com.facebook.katana"))
        assertEquals("pm disable-user --user 0 com.facebook.katana", Debloat.command(DebloatAction.DISABLE, "com.facebook.katana"))
        assertEquals(
            "cmd package install-existing --user 0 com.facebook.katana; pm enable --user 0 com.facebook.katana",
            Debloat.command(DebloatAction.RESTORE, "com.facebook.katana"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun commandRefusesShellText() {
        Debloat.command(DebloatAction.REMOVE, "com.x; reboot")
    }

    @Test
    fun planRefusesUnsafeNeverAndExpertWithoutOptIn() {
        val unsafe = Debloat.plan(DebloatAction.REMOVE, listOf(row("com.android.systemui")), allowExpert = true)
        assertTrue(unsafe is DebloatPlan.Refused)
        val expert = Debloat.plan(DebloatAction.REMOVE, listOf(row("com.android.vending")), allowExpert = false)
        assertTrue(expert is DebloatPlan.Refused)
        val expertOk = Debloat.plan(DebloatAction.REMOVE, listOf(row("com.android.vending")), allowExpert = true)
        assertTrue(expertOk is DebloatPlan.Ready)
    }

    @Test
    fun onePlanProblemRefusesTheWholePlan() {
        val plan = Debloat.plan(
            DebloatAction.REMOVE,
            listOf(row("com.facebook.katana"), row("com.google.android.gms")),
            allowExpert = true,
        )
        assertTrue(plan is DebloatPlan.Refused)
    }

    @Test
    fun planRefusesPackagesNotOnTheList() {
        val stranger = DebloatRow(DebloatEntry("com.example.thing", "Thing", "?", RemovalLevel.RECOMMENDED, "n"), PackageState.INSTALLED)
        assertTrue(Debloat.plan(DebloatAction.REMOVE, listOf(stranger), allowExpert = true) is DebloatPlan.Refused)
    }

    @Test
    fun planChecksStateForEachAction() {
        assertTrue(Debloat.plan(DebloatAction.REMOVE, listOf(row("com.facebook.katana", PackageState.REMOVED)), false) is DebloatPlan.Refused)
        assertTrue(Debloat.plan(DebloatAction.DISABLE, listOf(row("com.facebook.katana", PackageState.DISABLED)), false) is DebloatPlan.Refused)
        assertTrue(Debloat.plan(DebloatAction.RESTORE, listOf(row("com.facebook.katana", PackageState.INSTALLED)), false) is DebloatPlan.Refused)
        val restore = Debloat.plan(DebloatAction.RESTORE, listOf(row("com.facebook.katana", PackageState.REMOVED)), false)
        assertTrue(restore is DebloatPlan.Ready)
        assertEquals(1, (restore as DebloatPlan.Ready).steps.size)
    }

    @Test
    fun restoreWorksEvenForUnsafeRowsSoThingsCanComeBack() {
        val plan = Debloat.plan(DebloatAction.RESTORE, listOf(row("com.android.vending", PackageState.REMOVED)), allowExpert = false)
        assertTrue(plan is DebloatPlan.Ready)
    }

    @Test
    fun confirmPhraseOnlyForRemoveAndDisable() {
        assertTrue(Debloat.needsConfirm(DebloatAction.REMOVE))
        assertTrue(Debloat.needsConfirm(DebloatAction.DISABLE))
        assertFalse(Debloat.needsConfirm(DebloatAction.RESTORE))
    }

    @Test
    fun readsPmResults() {
        assertTrue(Debloat.succeeded("Success"))
        assertTrue(Debloat.succeeded("Package com.x new state: disabled-user"))
        assertFalse(Debloat.succeeded("Failure [not installed for 0]"))
        assertFalse(Debloat.succeeded("java.lang.SecurityException: Shell cannot change component state"))
        assertFalse(Debloat.succeeded("Error: unknown package"))
    }
}
