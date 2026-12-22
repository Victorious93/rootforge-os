package ai.rootforge.os.apps

import org.junit.Assert.assertEquals
import org.junit.Test

class UserAppsTest {
    @Test
    fun parsesSortsAndSearches() {
        val out = "package:org.mozilla.firefox\npackage:com.whatsapp\npackage:/data/app/x/base.apk=com.spotify.music\nnot a line\npackage:bad name\n"
        val apps = UserApps.parse(out)
        assertEquals(listOf("com.spotify.music", "com.whatsapp", "org.mozilla.firefox"), apps)
        assertEquals(listOf("org.mozilla.firefox"), UserApps.search(apps, "MOZILLA fire"))
        assertEquals(apps, UserApps.search(apps, " "))
        assertEquals(emptyList<String>(), UserApps.search(apps, "chrome"))
    }
}
