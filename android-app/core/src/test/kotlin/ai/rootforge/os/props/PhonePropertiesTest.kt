package ai.rootforge.os.props

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePropertiesTest {
    private val dump = """
        [ro.product.model]: [Pixel 8]
        [ro.build.version.release]: [15]
        [ro.boot.verifiedbootstate]: [orange]
        [ro.boot.serialno]: [3A281FDJH00ABC]
        [ro.serialno]: [3A281FDJH00ABC]
        [persist.radio.imei]: [356938035643809]
        [ro.debuggable]: [0]
        [gsm.operator.alpha]: [Carrier]
        [dalvik.vm.heapsize]: [512m]
        [ro.empty.serial]: []
        not a property line
    """.trimIndent()

    @Test
    fun identifyingValuesAreMaskedAndOthersKept() {
        val props = PhoneProperties.parse(dump).associateBy { it.key }
        assertEquals("••••0ABC", props["ro.serialno"]!!.value)
        assertEquals("••••0ABC", props["ro.boot.serialno"]!!.value)
        assertEquals("••••3809", props["persist.radio.imei"]!!.value)
        assertEquals("", props["ro.empty.serial"]!!.value)
        assertEquals("Pixel 8", props["ro.product.model"]!!.value)
        assertFalse(props.values.any { "3A281FDJH00ABC" in it.value || "356938035643809" in it.value })
    }

    @Test
    fun groupedInPlainWordsAndSortedByGroup() {
        val props = PhoneProperties.parse(dump)
        assertEquals(PropertyGroup.BUILD, props.first().group)
        val byKey = props.associateBy { it.key }
        assertEquals(PropertyGroup.BOOT, byKey["ro.boot.verifiedbootstate"]!!.group)
        assertEquals(PropertyGroup.SECURITY, byKey["ro.debuggable"]!!.group)
        assertEquals(PropertyGroup.RADIO, byKey["gsm.operator.alpha"]!!.group)
        assertEquals(PropertyGroup.OTHER, byKey["dalvik.vm.heapsize"]!!.group)
        assertEquals(props.map { it.group.ordinal }.sorted(), props.map { it.group.ordinal })
    }

    @Test
    fun searchMatchesEveryWordInKeyOrValue() {
        val props = PhoneProperties.parse(dump)
        assertEquals(listOf("ro.product.model"), PhoneProperties.search(props, "pixel MODEL").map { it.key })
        assertEquals(listOf("ro.boot.verifiedbootstate"), PhoneProperties.search(props, "orange").map { it.key })
        assertEquals(props.size, PhoneProperties.search(props, "  ").size)
        // A masked serial cannot be found by its full value.
        assertTrue(PhoneProperties.search(props, "3A281FDJH00ABC").isEmpty())
    }
}
