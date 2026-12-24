package ai.rootforge.os.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportsTest {
    private val buffer = """
        --------- beginning of crash
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: FATAL EXCEPTION: main
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: Process: com.example.notes, PID: 4321
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: java.lang.NullPointerException: Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at com.example.notes.EditActivity.onCreate(EditActivity.kt:42)
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at android.app.Activity.performCreate(Activity.java:8595)
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at android.app.Activity.performCreate(Activity.java:8573)
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at android.app.Instrumentation.callActivityOnCreate(Instrumentation.java:1456)
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at android.app.ActivityThread.performLaunchActivity(ActivityThread.java:3764)
        12-24 09:01:10.441  4321  4321 E AndroidRuntime: 	at android.app.ActivityThread.handleLaunchActivity(ActivityThread.java:3922)
        12-24 10:22:05.002  5555  5602 F libc    : Fatal signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0 in tid 5602 (RenderThread), pid 5555 (com.example.game)
        12-24 11:40:00.100  6001  6001 E AndroidRuntime: FATAL EXCEPTION: main
        12-24 11:40:00.100  6001  6001 E AndroidRuntime: Process: com.example.notes, PID: 6001
        12-24 11:40:00.100  6001  6001 E AndroidRuntime: java.lang.IllegalStateException: Fragment not attached
        12-24 11:40:00.100  6001  6001 E AndroidRuntime: 	at androidx.fragment.app.Fragment.requireContext(Fragment.java:967)
    """.trimIndent()

    @Test
    fun readsJavaAndNativeCrashes() {
        val crashes = CrashReports.parse(buffer)
        assertEquals(3, crashes.size)
        val first = crashes[0]
        assertEquals("12-24 09:01:10", first.time)
        assertEquals("com.example.notes", first.process)
        assertEquals(AppCrash.Kind.JAVA, first.kind)
        assertTrue(first.summary.startsWith("java.lang.NullPointerException"))
        assertEquals(CrashReports.FRAMES, first.frames.size)
        assertEquals("at com.example.notes.EditActivity.onCreate(EditActivity.kt:42)", first.frames[0])
        val native = crashes[1]
        assertEquals("com.example.game", native.process)
        assertEquals(AppCrash.Kind.NATIVE, native.kind)
        assertEquals("Signal 11 (SIGSEGV)", native.summary)
    }

    @Test
    fun groupsNewestProcessFirst() {
        val groups = CrashReports.group(CrashReports.parse(buffer))
        assertEquals(listOf("com.example.notes", "com.example.game"), groups.map { it.process })
        val notes = groups[0]
        assertEquals(2, notes.count)
        assertEquals("java.lang.IllegalStateException: Fragment not attached", notes.latest.summary)
        assertEquals(
            "com.example.notes: 2 crashes, last 12-24 11:40:00 (App crash): java.lang.IllegalStateException: Fragment not attached",
            CrashReports.describe(notes),
        )
    }

    @Test
    fun emptyOrNoiseGivesNothing() {
        assertTrue(CrashReports.parse("").isEmpty())
        assertTrue(CrashReports.parse("--------- beginning of crash\n").isEmpty())
        assertTrue(CrashReports.parse("logcat: Unable to open log device '/dev/log/crash': No such file or directory").isEmpty())
        // A FATAL EXCEPTION header with nothing after it still counts as a crash with an unnamed process.
        val bare = CrashReports.parse("12-24 09:00:00.000  1  1 E AndroidRuntime: FATAL EXCEPTION: main")
        assertEquals(1, bare.size)
        assertEquals("unknown", CrashReports.group(bare).single().process)
    }
}
