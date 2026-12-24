package ai.rootforge.os.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageByAppTest {
    private val sample = """
        Latency: 3ms [512B Data Write]
        Recent Disk Write Speed (kB/s) = 92004
        Data-Free: 41943040K / 115343360K total = 36% free
        Cache-Free: 41943040K / 115343360K total = 36% free
        System-Free: 0K / 6291456K total = 0% free
        File-based Encryption: true
        App Size: 9000000000
        App Data Size: 12000000000
        App Cache Size: 3000000000
        Photos Size: 5000000000
        Videos Size: 0
        Audio Size: 100000
        Downloads Size: 2000000
        System Size: 14000000000
        Other Size: 1000000
        Package Names: ["com.example.chat","com.example.maps","com.example.tiny"]
        App Sizes: [150000000,400000000,1000]
        App Data Sizes: [2000000000,300000000,2000]
        Cache Sizes: [500000000,90000000,0]
    """.trimIndent()

    @Test
    fun readsFreeSpaceCategoriesAndApps() {
        val r = StorageByApp.parse(sample)
        assertEquals(41943040L * 1024, r.dataFreeBytes)
        assertEquals(115343360L * 1024, r.dataTotalBytes)
        assertEquals(3, r.apps.size)
        assertEquals(listOf("com.example.chat", "com.example.maps", "com.example.tiny"), r.biggest().map { it.packageName })
        assertEquals(2_650_000_000L, r.apps[0].totalBytes)
        assertEquals(590_000_000L, r.totalCacheBytes)
        assertTrue(r.categories.contains("Photos" to 5_000_000_000L))
        // A zero category is not shown.
        assertTrue(r.rows().none { it.first == "Videos" })
        assertTrue(r.rows().any { it.first == "App caches (all apps)" })
    }

    @Test
    fun mismatchedOrMissingListsGiveNoApps() {
        val bad = sample.replace("Cache Sizes: [500000000,90000000,0]", "Cache Sizes: [500000000]")
        assertTrue(StorageByApp.parse(bad).apps.isEmpty())
        val none = StorageByApp.parse("Data-Free: 10K / 20K total = 50% free")
        assertTrue(none.apps.isEmpty())
        assertEquals(10L * 1024, none.dataFreeBytes)
    }

    @Test
    fun emptyOutputGivesEmptyReport() {
        val r = StorageByApp.parse("")
        assertNull(r.dataFreeBytes)
        assertTrue(r.apps.isEmpty())
        assertTrue(r.rows().isEmpty())
    }
}
