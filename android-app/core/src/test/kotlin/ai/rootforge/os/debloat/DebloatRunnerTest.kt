package ai.rootforge.os.debloat

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.OutputLog
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebloatRunnerTest {
    private val katana = DebloatRow(DebloatCatalog.byPackage.getValue("com.facebook.katana"), PackageState.INSTALLED)
    private val news = DebloatRow(DebloatCatalog.byPackage.getValue("com.google.android.apps.magazines"), PackageState.INSTALLED)

    private fun readyPlan(action: DebloatAction, vararg rows: DebloatRow) =
        Debloat.plan(action, rows.toList(), allowExpert = false) as DebloatPlan.Ready

    @Test
    fun scanReadsThreeListings() = runBlocking {
        val asked = mutableListOf<String>()
        val scan = DebloatRunner(OutputLog(), ApprovalCenter()).scan { cmd ->
            asked += cmd
            when (cmd) {
                "pm list packages -u" -> "package:com.facebook.katana\npackage:com.miui.analytics\n"
                "pm list packages" -> "package:com.facebook.katana\n"
                else -> ""
            }
        }
        assertEquals(listOf("pm list packages -u", "pm list packages", "pm list packages -d"), asked)
        val rows = scan.rows(showExpert = false).associate { it.entry.packageName to it.state }
        assertEquals(PackageState.INSTALLED, rows["com.facebook.katana"])
        assertEquals(PackageState.REMOVED, rows["com.miui.analytics"])
    }

    @Test
    fun dryRunSendsNothing() = runBlocking {
        var calls = 0
        val result = DebloatRunner(OutputLog(), ApprovalCenter()).apply(readyPlan(DebloatAction.REMOVE, katana), dryRun = true) { calls++; "Success" to 0 }
        assertEquals(0, calls)
        assertTrue(result.dryRun)
    }

    @Test
    fun declinedConfirmSendsNothing() = runBlocking {
        val approvals = ApprovalCenter()
        var calls = 0
        val job = async { DebloatRunner(OutputLog(), approvals).apply(readyPlan(DebloatAction.REMOVE, katana), dryRun = false) { calls++; "Success" to 0 } }
        val req = approvals.pending.first { it.isNotEmpty() }.single()
        assertEquals(Debloat.CONFIRM_PHRASE, req.phrase)
        approvals.answer(req.id, approve = false)
        val result = job.await()
        assertEquals(0, calls)
        assertFalse(result.confirmed)
    }

    @Test
    fun wrongPhraseDoesNotApprove() = runBlocking {
        val approvals = ApprovalCenter()
        val job = async { DebloatRunner(OutputLog(), approvals).apply(readyPlan(DebloatAction.REMOVE, katana), dryRun = false) { "Success" to 0 } }
        val req = approvals.pending.first { it.isNotEmpty() }.single()
        assertFalse(approvals.answer(req.id, approve = true, typed = "remove apps"))
        approvals.answer(req.id, approve = false)
        assertFalse(job.await().confirmed)
    }

    @Test
    fun confirmedRunReportsEachPackage() = runBlocking {
        val approvals = ApprovalCenter()
        val sent = mutableListOf<String>()
        val job = async {
            DebloatRunner(OutputLog(), approvals).apply(readyPlan(DebloatAction.REMOVE, katana, news), dryRun = false) { cmd ->
                sent += cmd
                if (cmd.endsWith("com.facebook.katana")) "Success" to 0 else "Failure [not installed for 0]" to 1
            }
        }
        val req = approvals.pending.first { it.isNotEmpty() }.single()
        approvals.answer(req.id, approve = true, typed = Debloat.CONFIRM_PHRASE)
        val result = job.await()
        assertEquals(2, sent.size)
        assertEquals(listOf("com.facebook.katana"), result.done)
        assertEquals(listOf("com.google.android.apps.magazines"), result.failed)
    }

    @Test
    fun restoreNeedsNoPhrase() = runBlocking {
        val removed = katana.copy(state = PackageState.REMOVED)
        val result = DebloatRunner(OutputLog(), ApprovalCenter()).apply(readyPlan(DebloatAction.RESTORE, removed), dryRun = false) {
            "Package com.facebook.katana installed for user: 0" to 0
        }
        assertEquals(listOf("com.facebook.katana"), result.done)
    }
}
