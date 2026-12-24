package ai.rootforge.os.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppInventoryTest {
    private val sample = """
        ##ALL
        package:/data/app/~~Qx1Ab==/com.example.chat-9hXk2==/base.apk=com.example.chat versionCode:4120 installer=com.android.vending uid:10231
        package:/system/app/Bluetooth/Bluetooth.apk=com.android.bluetooth versionCode:34 installer=null uid:1002
        package:/product/priv-app/Bloat/Bloat.apk=com.maker.bloat versionCode:7 installer=null uid:10111
        package:/data/app/~~Zz==/com.example.side-1==/base.apk=com.example.side versionCode:1 uid:10240
        not a package line
        ##USER
        package:com.example.chat
        package:com.example.side
        ##DISABLED
        package:com.maker.bloat
    """.trimIndent()

    @Test
    fun readsEveryPackageWithUserAndDisabledMarks() {
        val apps = AppInventory.parse(sample)
        assertEquals(listOf("com.example.chat", "com.example.side", "com.android.bluetooth", "com.maker.bloat"), apps.map { it.packageName })
        val chat = apps[0]
        assertTrue(chat.userInstalled)
        assertEquals(4120L, chat.versionCode)
        assertEquals("com.android.vending", chat.installer)
        assertEquals(10231, chat.uid)
        assertEquals("/data/app/~~Qx1Ab==/com.example.chat-9hXk2==/base.apk", chat.apkPath)
        assertNull(apps[2].installer)
        assertEquals(false, apps[3].enabled)
        assertNull(apps[1].installer)
        assertEquals("4 packages: 2 installed by you, 2 from the phone maker, 1 disabled.", AppInventory.summary(apps))
    }

    @Test
    fun csvQuotesAndDefusesFormulas() {
        val apps = listOf(InstalledApp("com.a.b", true, true, 3, "=HYPERLINK(\"x\")", 10001, "/data/app/a,b/base.apk"))
        val lines = AppInventory.csv(apps).split("\r\n")
        assertEquals(AppInventory.HEADER, lines[0])
        assertEquals("com.a.b,yes,yes,3,\"'=HYPERLINK(\"\"x\"\")\",10001,\"/data/app/a,b/base.apk\"", lines[1])
    }

    @Test
    fun fileNameIsUtcStamped() {
        assertEquals("rf-apps-20261224-130000.csv", AppInventory.fileName(1_798_117_200_000L))
        assertTrue(AppInventory.parse("").isEmpty())
    }
}
