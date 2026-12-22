package ai.rootforge.os.apps

import ai.rootforge.os.core.ApprovalCenter
import ai.rootforge.os.core.OutputLog
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppManagerTest {
    // Shaped like `dumpsys package` on Android 14: install times and runtime permissions sit under "User 0:", and an
    // updated system app has a second block for its factory copy under "Hidden system packages:".
    private val dumpsys = """
        Activity Resolver Table:
          Non-Data Actions:
              android.intent.action.MAIN:
                1a2b com.example.notes/.Main filter 3c4d

        Key Set Manager:
          [com.example.notes]
              Signing KeySets: 51

        Packages:
          Package [com.example.notes] (5e6f7a):
            userId=10234
            versionCode=4021 minSdk=26 targetSdk=34
            versionName=4.2.1 beta
            splits=[base]
            timeStamp=2026-11-30 10:00:00
            lastUpdateTime=2026-12-01 09:15:42
            installerPackageName=com.android.vending
            pkgFlags=[ HAS_CODE ALLOW_CLEAR_USER_DATA ]
            declared permissions:
              com.example.notes.permission.SYNC: prot=signature
            requested permissions:
              android.permission.INTERNET
              android.permission.CAMERA
              android.permission.POST_NOTIFICATIONS
              android.permission.READ_EXTERNAL_STORAGE, maxSdkVersion=32
            install permissions:
              android.permission.INTERNET: granted=true
            User 0: ceDataInode=1234 installed=true hidden=false suspended=false distractionFlags=0 stopped=true notLaunched=false enabled=3 instant=false virtual=false
              firstInstallTime=2025-06-01 12:00:00
              runtime permissions:
                android.permission.POST_NOTIFICATIONS: granted=true, flags=[ USER_SET ]
                android.permission.CAMERA: granted=false, flags=[ USER_SENSITIVE_WHEN_GRANTED ]
            User 10: ceDataInode=0 installed=true hidden=false suspended=false stopped=false notLaunched=false enabled=0 instant=false virtual=false
              firstInstallTime=2026-01-01 00:00:00
              runtime permissions:
                android.permission.CAMERA: granted=true, flags=[ ]

        Hidden system packages:
          Package [com.example.notes] (0abc):
            versionCode=1 minSdk=26 targetSdk=33
            versionName=1.0
    """.trimIndent()

    @Test
    fun parseReadsUserZeroOnly() {
        val d = AppManager.parse(dumpsys, "com.example.notes")!!
        assertEquals("4.2.1 beta", d.versionName)
        assertEquals("4021", d.versionCode)
        assertEquals("26", d.minSdk)
        assertEquals("34", d.targetSdk)
        assertEquals("2025-06-01 12:00:00", d.firstInstall)
        assertEquals("2026-12-01 09:15:42", d.lastUpdate)
        assertEquals("com.android.vending", d.installer)
        assertEquals("disabled by the user", d.enabledState)
        assertEquals(true, d.stopped)
        val byName = d.permissions.associateBy { it.name }
        assertEquals(AppPermission("android.permission.CAMERA", false, runtime = true), byName["android.permission.CAMERA"])
        assertEquals(AppPermission("android.permission.POST_NOTIFICATIONS", true, runtime = true), byName["android.permission.POST_NOTIFICATIONS"])
        assertEquals(AppPermission("android.permission.INTERNET", true, runtime = false), byName["android.permission.INTERNET"])
        assertEquals(AppPermission("android.permission.READ_EXTERNAL_STORAGE", null, runtime = false), byName["android.permission.READ_EXTERNAL_STORAGE"])
        // The app's own declared permission is not one it asked for.
        assertNull(byName["com.example.notes.permission.SYNC"])
        assertEquals(listOf(true, true, false, false), d.permissions.map { it.runtime })
        assertTrue(d.rows().any { it == ("Permissions" to "4 asked for, 1 of 2 runtime granted") })
    }

    @Test
    fun notInstalledOrOtherPackageGivesNull() {
        assertNull(AppManager.parse("Unable to find package: com.nope\n", "com.nope"))
        assertNull(AppManager.parse(dumpsys, "com.example"))
    }

    @Test
    fun commandsRefuseNamesThatAreNotPlain() {
        assertEquals("pm clear com.example.notes", AppAction.ClearData("com.example.notes").command())
        assertEquals("monkey -p com.example.notes -c android.intent.category.LAUNCHER 1", AppAction.Launch("com.example.notes").command())
        assertEquals("pm revoke com.example.notes android.permission.CAMERA", AppAction.Revoke("com.example.notes", "android.permission.CAMERA").command())
        assertNull(AppAction.ForceStop("com.example;reboot").command())
        assertNull(AppAction.Grant("com.example.notes", "android.permission.CAMERA; reboot").command())
        assertNull(AppAction.Grant("com.example.notes", "CAMERA").command())
        assertNull(AppManager.detailsCommand("x \$(id)"))
    }

    @Test
    fun successIsReadFromEachToolsOwnWords() {
        val pkg = "com.example.notes"
        assertTrue(AppManager.succeeded(AppAction.ClearData(pkg), "Success\n", 0))
        assertFalse(AppManager.succeeded(AppAction.ClearData(pkg), "Failed\n", 0))
        assertTrue(AppManager.succeeded(AppAction.Launch(pkg), "Events injected: 1\n## Network stats", 0))
        assertFalse(AppManager.succeeded(AppAction.Launch(pkg), "** No activities found to run, monkey aborted.", 0))
        assertTrue(AppManager.succeeded(AppAction.Grant(pkg, "android.permission.CAMERA"), "", null))
        assertFalse(AppManager.succeeded(AppAction.Grant(pkg, "android.permission.CAMERA"), "Exception occurred while executing 'grant'", 255))
    }

    @Test
    fun clearDataNeedsThePhraseAndSendsNothingWithoutIt() = runBlocking {
        val approvals = ApprovalCenter()
        var calls = 0
        val job = async { AppManagerRunner(OutputLog(), approvals).act(AppAction.ClearData("com.example.notes")) { calls++; "Success" to 0 } }
        val req = approvals.pending.first { it.isNotEmpty() }.single()
        assertEquals(AppManager.CLEAR_PHRASE, req.phrase)
        assertFalse(approvals.answer(req.id, approve = true, typed = "clear data"))
        approvals.answer(req.id, approve = false)
        assertFalse(job.await())
        assertEquals(0, calls)
    }

    @Test
    fun revokeAsksThenSendsOneCommand() = runBlocking {
        val approvals = ApprovalCenter()
        val sent = mutableListOf<String>()
        val job = async {
            AppManagerRunner(OutputLog(), approvals).act(AppAction.Revoke("com.example.notes", "android.permission.CAMERA")) { sent += it; "" to 0 }
        }
        val req = approvals.pending.first { it.isNotEmpty() }.single()
        assertNull(req.phrase)
        approvals.answer(req.id, approve = true)
        assertTrue(job.await())
        assertEquals(listOf("pm revoke com.example.notes android.permission.CAMERA"), sent)
    }

    @Test
    fun forceStopRunsWithoutAPrompt() = runBlocking {
        val approvals = ApprovalCenter()
        val sent = mutableListOf<String>()
        assertTrue(AppManagerRunner(OutputLog(), approvals).act(AppAction.ForceStop("com.example.notes")) { sent += it; "" to 0 })
        assertEquals(listOf("am force-stop com.example.notes"), sent)
        assertTrue(approvals.pending.value.isEmpty())
    }
}
