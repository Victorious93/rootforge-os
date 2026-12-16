package ai.rootforge.os.device

import ai.rootforge.os.catalog.BuildCatalog
import ai.rootforge.os.catalog.CatalogDevice
import ai.rootforge.os.catalog.CatalogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportMatrixTest {
    @Test
    fun everyBrandHasARow() {
        val rows = SupportMatrix.brands()
        assertEquals(BrandCatalog.all.size, rows.size)
        assertEquals(BrandCatalog.all.map { it.id }, rows.map { it.brand.id })
    }

    @Test
    fun unlockRouteFollowsTheBrandTable() {
        val byId = SupportMatrix.brands().associateBy { it.brand.id }
        assertEquals(UnlockRoute.CLOSED, byId.getValue("samsung").unlock)
        assertEquals(UnlockRoute.FASTBOOT, byId.getValue("google").unlock)
        SupportMatrix.brands().forEach {
            if (it.unlock == UnlockRoute.TOKEN_SITE) assertNotNull(it.brand.id, it.unlockUrl) else assertNull(it.brand.id, it.unlockUrl)
            if (!it.brand.unlockOffered) assertEquals(it.brand.id, UnlockRoute.CLOSED, it.unlock)
        }
        assertTrue("at least one maker runs an unlock site", SupportMatrix.brands().any { it.unlock == UnlockRoute.TOKEN_SITE })
    }

    @Test
    fun catalogBrandNamesMatchWholeWords() {
        assertEquals("oneplus", SupportMatrix.brandFor("OnePlus")?.id)
        assertEquals("xiaomi", SupportMatrix.brandFor("Xiaomi / Redmi")?.id)
        assertEquals("xiaomi", SupportMatrix.brandFor("POCO")?.id)
        assertEquals("google", SupportMatrix.brandFor("Google")?.id)
        assertNull(SupportMatrix.brandFor("Unknown Maker"))
        assertNull(SupportMatrix.brandFor(""))
    }

    @Test
    fun modelsFoldEveryEntryKindIntoOneRow() {
        val oneplus6t = CatalogDevice(brand = "OnePlus", model = "OnePlus 6T", codename = "fajita")
        val pixel = CatalogDevice(brand = "Google", model = "Pixel 7", codename = "panther")
        val catalog = BuildCatalog(
            roms = listOf(
                CatalogEntry(id = "rom-a", name = "ROM A", devices = listOf(oneplus6t, pixel)),
                CatalogEntry(id = "rom-b", name = "ROM B", devices = listOf(oneplus6t.copy(codename = "FAJITA"))),
            ),
            recoveries = listOf(CatalogEntry(id = "twrp", name = "TWRP", devices = listOf(oneplus6t))),
            roots = listOf(CatalogEntry(id = "magisk", name = "Magisk", devices = listOf(pixel))),
        )
        val rows = SupportMatrix.models(catalog)
        assertEquals(2, rows.size)
        val op = rows.single { it.codename.equals("fajita", ignoreCase = true) }
        assertEquals(2, op.roms)
        assertEquals(1, op.recoveries)
        assertEquals(listOf("TWRP"), op.recoveryNames)
        assertEquals("oneplus", op.brand?.id)
        val px = rows.single { it.codename == "panther" }
        assertEquals(1, px.roots)
        assertEquals(UnlockRoute.FASTBOOT, px.unlock)
    }

    @Test
    fun rowsWithoutACodenameAreSkipped() {
        val catalog = BuildCatalog(roms = listOf(CatalogEntry(id = "x", name = "X", devices = listOf(CatalogDevice(brand = "Google", model = "?")))))
        assertTrue(SupportMatrix.models(catalog).isEmpty())
    }

    @Test
    fun filtersMatchBrandModelAndCodename() {
        val catalog = BuildCatalog(
            roms = listOf(
                CatalogEntry(
                    id = "r", name = "R",
                    devices = listOf(
                        CatalogDevice(brand = "OnePlus", model = "OnePlus 6T", codename = "fajita"),
                        CatalogDevice(brand = "Google", model = "Pixel 7", codename = "panther"),
                    ),
                ),
            ),
        )
        val rows = SupportMatrix.models(catalog)
        assertEquals(1, SupportMatrix.filterModels(rows, "FAJ").size)
        assertEquals(1, SupportMatrix.filterModels(rows, "pixel").size)
        assertEquals(2, SupportMatrix.filterModels(rows, "  ").size)
        assertEquals(1, SupportMatrix.filterBrands(SupportMatrix.brands(), "redmi").size)
    }
}
