package ai.rootforge.os.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UnlockabilityTest {
    private val today = LocalDate.parse("2026-12-19")

    private fun identity(
        brand: String,
        model: String,
        android: String? = null,
        fingerprint: String? = null,
        bootloader: BootloaderLock = BootloaderLock.UNKNOWN,
    ) = DeviceIdentity(
        mode = ai.rootforge.os.usb.TargetMode.ADB,
        brand = brand,
        model = model,
        modelNumber = model,
        androidVersion = android,
        fingerprint = fingerprint,
        bootloader = bootloader,
    )

    @Test
    fun everyBrandInTheCatalogHasARule() {
        for (b in BrandCatalog.all) {
            assertTrue("no unlock rule for ${b.id}", UnlockRules.forBrand(b.id).isNotEmpty())
        }
    }

    @Test
    fun ruleIdsAreUniqueAndSourcesAreHttps() {
        assertEquals(UnlockRules.all.size, UnlockRules.all.map { it.id }.toSet().size)
        for (r in UnlockRules.all) {
            assertTrue(r.id, r.sourceUrl.startsWith("https://"))
            assertTrue(r.id, r.sourceLabel.isNotBlank())
            LocalDate.parse(r.lastChecked)
        }
    }

    @Test
    fun rulesNeverPointToUnofficialUnlockTools() {
        val banned = listOf("unlock-service", "paid", "exploit", "mtkclient", "edl", "frp", "bypass", "chimera")
        for (r in UnlockRules.all) {
            val text = (r.reason + " " + r.requirements.joinToString(" ") + " " + r.losses.joinToString(" ")).lowercase()
            for (b in banned) assertFalse("${r.id} mentions $b", Regex("\\b" + Regex.escape(b)).containsMatchIn(text))
        }
    }

    @Test
    fun pixelIsOfficiallyUnlockable() {
        val v = Unlockability.check(identity("google", "Pixel 8", "15"), today)
        assertEquals(UnlockVerdictKind.YES_OFFICIALLY, v.kind)
        assertEquals(RuleConfidence.CONFIRMED, v.confidence)
        assertNotNull(v.officialUrl)
    }

    @Test
    fun verizonPixelIsNotOfficiallyUnlockable() {
        val q = Unlockability.queryFor(identity("google", "Pixel 8")).copy(carrier = UnlockCarrier.VERIZON)
        val v = Unlockability.check(q, today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, v.kind)
        assertTrue(v.requirements.isEmpty())
        assertTrue(v.losses.isEmpty())
        assertNull(v.officialUrl)
    }

    @Test
    fun samsungOnAndroid16IsNotOfficiallyUnlockable() {
        val v = Unlockability.check(identity("samsung", "SM-S921B", "16"), today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, v.kind)
        assertEquals("samsung-ui8", v.ruleId)
    }

    @Test
    fun samsungUsModelIsNotOfficiallyUnlockableEvenOnOlderSoftware() {
        val v = Unlockability.check(identity("samsung", "SM-S911U", "15"), today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, v.kind)
        assertNotNull(v.detectedNote)
        val u1 = Unlockability.check(identity("samsung", "SM-S911U1", "14"), today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, u1.kind)
    }

    @Test
    fun samsungInternationalOnOneUi7CanBeUnlockedWithLosses() {
        val v = Unlockability.check(identity("samsung", "SM-S921B", "15"), today)
        assertEquals(UnlockVerdictKind.YES_BUT, v.kind)
        assertTrue(v.losses.any { it.contains("Knox") })
    }

    @Test
    fun samsungWithUnknownVersionIsUnknown() {
        val v = Unlockability.check(identity("samsung", "SM-S921B"), today)
        assertEquals(UnlockVerdictKind.UNKNOWN, v.kind)
    }

    @Test
    fun xiaomiGlobalNeedsApprovalAndChinaBuildDoesNotUnlock() {
        val global = Unlockability.check(identity("Xiaomi", "2312DRA50G", "15", "Redmi/x/x:15/x/x:user/release-keys MIXM"), today)
        assertEquals(UnlockVerdictKind.YES_BUT, global.kind)
        assertTrue(global.requirements.any { it.contains("Community") })
        val china = Unlockability.check(identity("Xiaomi", "23127PN0CC", "15", "Xiaomi/houji/houji:15/x/OS1.0.CNXM:user/release-keys"), today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, china.kind)
        val chinaRegion = Unlockability.check(UnlockQuery(brandId = "xiaomi", region = UnlockRegion.CHINA), today)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, chinaRegion.kind)
    }

    @Test
    fun motorolaIsYesButEligibilityCheckedByMotorola() {
        val v = Unlockability.check(identity("motorola", "moto g play - 2026", "16"), today)
        assertEquals(UnlockVerdictKind.YES_BUT, v.kind)
        assertEquals("https://en-us.support.motorola.com/app/standalone/bootloader/unlock-your-device-a", v.officialUrl)
    }

    @Test
    fun oneplusChinaAndTmobileUseTheirOwnRules() {
        assertEquals("oneplus-global", Unlockability.check(UnlockQuery(brandId = "oneplus"), today).ruleId)
        assertEquals("oneplus-china", Unlockability.check(UnlockQuery(brandId = "oneplus", region = UnlockRegion.CHINA), today).ruleId)
        assertEquals("oneplus-tmobile", Unlockability.check(UnlockQuery(brandId = "oneplus", carrier = UnlockCarrier.TMOBILE), today).ruleId)
    }

    @Test
    fun htcChangesAfterItsShutdownDate() {
        assertEquals(UnlockVerdictKind.YES_BUT, Unlockability.check(UnlockQuery(brandId = "htc"), LocalDate.parse("2026-12-31")).kind)
        assertEquals(UnlockVerdictKind.NOT_OFFICIALLY, Unlockability.check(UnlockQuery(brandId = "htc"), LocalDate.parse("2027-01-01")).kind)
    }

    @Test
    fun closedBrandsAreNotOfficiallyUnlockable() {
        for (b in listOf("huawei", "asus", "lg", "vivo", "meizu", "zte")) {
            val v = Unlockability.check(UnlockQuery(brandId = b), today)
            assertEquals(b, UnlockVerdictKind.NOT_OFFICIALLY, v.kind)
            assertTrue(b, v.requirements.isEmpty())
        }
    }

    @Test
    fun unknownMakerIsUnknown() {
        val v = Unlockability.check(identity("acme", "Thing"), today)
        assertEquals(UnlockVerdictKind.UNKNOWN, v.kind)
        assertNull(v.ruleId)
        assertEquals(UnlockVerdictKind.UNKNOWN, Unlockability.check(null as DeviceIdentity?, today).kind)
    }

    @Test
    fun unlockedBootloaderIsMentioned() {
        val v = Unlockability.check(identity("google", "Pixel 8", "15", bootloader = BootloaderLock.UNLOCKED), today)
        assertEquals("This phone's bootloader is already unlocked.", v.bootloaderNote)
    }

    @Test
    fun staleAfterAboutSixMonths() {
        assertFalse(Unlockability.isStale("2026-12-19", LocalDate.parse("2027-06-19")))
        assertTrue(Unlockability.isStale("2026-12-19", LocalDate.parse("2027-06-21")))
        assertFalse(Unlockability.check(identity("google", "Pixel 8"), today).stale)
        assertTrue(Unlockability.check(identity("google", "Pixel 8"), LocalDate.parse("2027-07-01")).stale)
    }

    @Test
    fun pocoAndRedmiMapToXiaomi() {
        assertEquals("xiaomi", Unlockability.queryFor(identity("POCO", "POCO F6")).brandId)
        assertEquals("nothing", Unlockability.queryFor(identity("Nothing", "A142")).brandId)
    }

    @Test
    fun verdictListsOtherRulesForTheMaker() {
        val v = Unlockability.check(identity("samsung", "SM-S921B", "16"), today)
        assertTrue(v.otherRules.isNotEmpty())
        assertTrue(v.otherRules.none { it.id == v.ruleId })
    }
}
