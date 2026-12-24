package ai.rootforge.os.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionAuditTest {
    private val sample = """
        ##PKG com.example.chat
              android.permission.INTERNET: granted=true
              android.permission.CAMERA: granted=true, flags=[ USER_SET|USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED]
              android.permission.RECORD_AUDIO: granted=true, flags=[ USER_SET]
              android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[ USER_SET]
              android.permission.READ_CONTACTS: granted=false, flags=[ USER_SET]
              android.permission.CAMERA: granted=true, flags=[ USER_SET]
        ##PKG com.example.weather
              android.permission.ACCESS_COARSE_LOCATION: granted=true, flags=[ USER_SET]
              android.permission.ACCESS_BACKGROUND_LOCATION: granted=true, flags=[ USER_SET]
        ##PKG com.example.calc
        ##PKG not a package
              android.permission.CAMERA: granted=true
    """.trimIndent()

    @Test
    fun readsGrantedGuardedPermissionsOnly() {
        val r = PermissionAudit.parse(sample)
        assertEquals(listOf("com.example.chat", "com.example.weather", "com.example.calc"), r.apps.map { it.packageName })
        val chat = r.apps[0]
        // INTERNET is not guarded and READ_CONTACTS was denied, so neither counts; the repeated CAMERA line counts once.
        assertEquals(
            setOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.ACCESS_FINE_LOCATION"),
            chat.granted,
        )
        assertTrue(r.apps[2].granted.isEmpty())
    }

    @Test
    fun groupsAndWatchList() {
        val r = PermissionAudit.parse(sample)
        val groups = r.byGroup().toMap()
        assertEquals(listOf("com.example.chat", "com.example.weather"), groups[PermissionGroup.LOCATION])
        assertEquals(listOf("com.example.chat"), groups[PermissionGroup.CAMERA])
        assertTrue(PermissionGroup.CONTACTS !in groups)
        assertEquals(PermissionGroup.LOCATION, r.byGroup().first().first)
        assertEquals(listOf("com.example.chat"), r.watchList())
        assertEquals(listOf("com.example.weather"), r.backgroundLocation())
    }

    @Test
    fun commandListsUserAppsOnly() {
        assertTrue("pm list packages -3" in PermissionAudit.COMMAND)
        assertTrue(PermissionAudit.parse("").apps.isEmpty())
        assertEquals(PermissionGroup.SMS, PermissionGroup.of("android.permission.READ_SMS"))
        assertEquals(null, PermissionGroup.of("android.permission.INTERNET"))
    }
}
