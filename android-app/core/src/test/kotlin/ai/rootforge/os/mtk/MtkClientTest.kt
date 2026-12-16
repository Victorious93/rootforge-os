package ai.rootforge.os.mtk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MtkClientTest {
    @Test
    fun argsAreFixed() {
        assertEquals(listOf("printgpt"), MtkClient.printGptArgs())
        assertEquals(listOf("r", "boot_a", "/tmp/x.img"), MtkClient.readPartitionArgs("boot_a", "/tmp/x.img"))
    }

    @Test
    fun partitionNamesAreChecked() {
        assertTrue(MtkClient.isValidPartition("vbmeta_b"))
        assertTrue(MtkClient.isValidPartition("md1img"))
        assertFalse(MtkClient.isValidPartition("boot;reboot"))
        assertFalse(MtkClient.isValidPartition("../boot"))
        assertFalse(MtkClient.isValidPartition(".."))
        assertFalse(MtkClient.isValidPartition(""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun readRefusesBadNames() {
        MtkClient.readPartitionArgs("boot a", "/tmp/x")
    }

    @Test
    fun backupNamesAreUnique() {
        assertEquals("mtk-boot-5.img", MtkClient.backupName("boot", 5))
    }

    @Test
    fun parsesPrintGpt() {
        val out = """
            Preloader - Status: Waiting for PreLoader VCOM, please connect mobile
            boot_a:              Offset 0x0000000008000000, Length 0x0000000002000000, Flags 0x00000000
            vbmeta_a:            Offset 0x000000000a000000, Length 0x0000000000800000, Flags 0x00000000
            Total disk size:0x0000001d1f000000
        """.trimIndent()
        assertEquals(listOf("boot_a", "vbmeta_a"), MtkClient.parseGpt(out))
    }
}
