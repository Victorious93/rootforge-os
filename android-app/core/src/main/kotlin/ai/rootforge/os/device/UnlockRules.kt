// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.device

/**
 * "Can this phone be unlocked and rooted in 2026?" — versioned rules data.
 *
 * Builds on the tables already in the app: every rule names a [BrandCatalog] id,
 * and the official unlock page comes from [UnlockPortals] unless a rule names a
 * better official page. Nothing here is fetched at run time and nothing is written
 * to a phone.
 *
 * Each rule says where it came from ([UnlockRule.sourceUrl]) and when it was last
 * checked ([UnlockRule.lastChecked]). Confidence:
 * - [RuleConfidence.CONFIRMED]: the maker's own page (or Android's own docs) says it.
 * - [RuleConfidence.REPORTED]: reputable reporting or well-known community sources say it,
 *   but the maker has not published it.
 * - [RuleConfidence.UNKNOWN]: not enough reliable information.
 *
 * Rules are guidance, not a promise. Root that needs an unlocked bootloader (Magisk,
 * KernelSU, APatch by patching the boot image) is only possible where the bootloader
 * can be unlocked.
 */
enum class RuleConfidence(val label: String) {
    CONFIRMED("Confirmed by the maker"),
    REPORTED("Reported, not confirmed by the maker"),
    UNKNOWN("Unknown"),
}

/** Plain answer to "can this phone be unlocked officially?". */
enum class UnlockVerdictKind(val label: String) {
    YES_OFFICIALLY("Yes, officially"),
    YES_BUT("Yes, but…"),
    NOT_OFFICIALLY("Not officially"),
    UNKNOWN("Unknown"),
}

/** Where the phone was sold. */
enum class UnlockRegion(val label: String) {
    ANY("Any / not sure"),
    US("United States"),
    CHINA("Mainland China"),
    OTHER("Outside the US and China"),
}

/** How the phone was sold. */
enum class UnlockCarrier(val label: String) {
    ANY("Any / not sure"),
    US_CARRIER("Sold by a US carrier"),
    VERIZON("Verizon model"),
    TMOBILE("T-Mobile / Metro model"),
    UNLOCKED_RETAIL("Bought unlocked"),
}

/** One researched rule. Empty match lists mean "any". */
data class UnlockRule(
    val id: String,
    val brandId: String,
    val verdict: UnlockVerdictKind,
    /** Plain-words reason shown under the verdict. */
    val reason: String,
    val requirements: List<String> = emptyList(),
    val losses: List<String> = emptyList(),
    val confidence: RuleConfidence,
    /** ISO date yyyy-MM-dd this rule was last checked. */
    val lastChecked: String,
    /** Page the rule is based on (official or reputable). */
    val sourceUrl: String,
    val sourceLabel: String,
    /** Official unlock page, when the rule has one that differs from [UnlockPortals]. */
    val officialUrl: String? = null,
    val regions: Set<UnlockRegion> = emptySet(),
    val carriers: Set<UnlockCarrier> = emptySet(),
    /** Case-insensitive regexes tried against model, model number, product and codename. */
    val modelPatterns: List<String> = emptyList(),
    /** Case-insensitive regexes tried against the build fingerprint. */
    val fingerprintPatterns: List<String> = emptyList(),
    val minAndroid: Int? = null,
    val maxAndroid: Int? = null,
    /** Rule stops applying after this date (inclusive), e.g. a service shutdown. */
    val validUntil: String? = null,
    /** Rule starts applying the day after this date. */
    val validAfter: String? = null,
    /** Higher wins when two rules are equally specific. */
    val priority: Int = 0,
) {
    init {
        require(id.isNotBlank() && brandId.isNotBlank() && reason.isNotBlank()) { id }
        require(BrandCatalog.byId(brandId) != null) { "$id: unknown brand $brandId" }
        require(Regex("\\d{4}-\\d{2}-\\d{2}").matches(lastChecked)) { "$id: lastChecked" }
        require(sourceUrl.startsWith("https://")) { "$id: source must be https" }
        officialUrl?.let { require(it.startsWith("https://")) { "$id: official url must be https" } }
    }

    /** How many conditions this rule sets; the most specific match wins. */
    val specificity: Int
        get() = (if (regions.isNotEmpty()) 1 else 0) +
            (if (carriers.isNotEmpty()) 1 else 0) +
            (if (modelPatterns.isNotEmpty()) 1 else 0) +
            (if (fingerprintPatterns.isNotEmpty()) 1 else 0) +
            (if (minAndroid != null || maxAndroid != null) 1 else 0)
}

object UnlockRules {
    /** Bump when rules change in a way callers may care about. */
    const val VERSION = 1

    /** Date the rules in this file were researched. */
    const val RESEARCHED_ON = "2026-12-19"

    /** A rule older than this many days shows a "may be out of date" warning (about 6 months). */
    const val STALE_AFTER_DAYS = 183

    private const val WIPE = "Unlocking erases everything on the phone. Back up first."
    private const val WARRANTY = "The warranty may be reduced or void, depending on the maker and country."
    private const val BANKING = "Banking, payment and some streaming or game apps may refuse to run while the bootloader is unlocked."
    private const val WIDEVINE = "Video streaming quality may drop if the phone loses its Widevine L1 certificate."

    private val SAMSUNG_LOSSES = listOf(
        WIPE,
        "Knox is tripped for good: Samsung Wallet / Samsung Pay, Secure Folder and some enterprise features stop working, even after relocking.",
        WARRANTY,
        BANKING,
    )
    private val GENERIC_LOSSES = listOf(WIPE, WARRANTY, BANKING)

    const val SRC_SAMMOBILE_UI8 = "https://www.sammobile.com/news/say-goodbye-to-your-custom-roms-as-one-ui-8-kills-bootloader-unlock/"
    const val SRC_MAGISK_9447 = "https://github.com/topjohnwu/Magisk/issues/9447"
    const val SRC_AOSP_FASTBOOT = "https://source.android.com/docs/setup/build/running"
    const val SRC_PIXEL_CARRIER = "https://gsm6.com/pixel-oem-unlocking-greyed-out/"
    const val SRC_XIAOMI_GUIDE = "https://xiaomifirmware.com/guides-and-tips/unlock-bootloader-xiaomi-hyperos/"
    const val SRC_XIAOMI_CHINA = "https://ximitime.com/xiaomi-completely-removes-bootloader-unlock-option-83911/"
    const val SRC_MOTO_ELIGIBILITY = "https://gsm6.com/moto-g-play-2026-bootloader-unlock-carrier-version-eligible/"
    const val SRC_ONEPLUS_POLICY = "https://www.notebookcheck.net/OnePlus-tightens-ColorOS-bootloader-unlock-policy-adds-device-quota-and-14-day-expiry-window.1350758.0.html"
    const val SRC_ONEPLUS_WOS = "https://github.com/zenfyrdev/bootloader-unlock-wall-of-shame/blob/main/brands/oneplus/README.md"
    const val SRC_SONY = "https://developer.sony.com/open-source/aosp-on-xperia-open-devices/get-started/unlock-bootloader/how-to-unlock-bootloader"
    const val SRC_FAIRPHONE = "https://support.fairphone.com/hc/en-us/articles/10492476238865-How-to-unlock-and-re-lock-the-bootloader"
    const val SRC_HTC_SHUTDOWN = "https://www.androidauthority.com/htcdev-bootloader-unlocking-shutdown-3744582/"
    const val SRC_REDMAGIC = "https://help.redmagic.gg/hc/en-us/articles/360030687292-Will-rooting-or-unlocking-the-bootloader-void-my-warranty"
    const val SRC_HUAWEI_2018 = "https://9to5google.com/2018/05/24/huawei-bootloader-unlock-stop/"

    private fun wos(brand: String) = "https://github.com/zenfyrdev/bootloader-unlock-wall-of-shame/blob/main/brands/$brand/README.md"
    private const val WOS_LABEL = "Community unlock-status list (bootloader-unlock-wall-of-shame)"

    private const val D = RESEARCHED_ON

    val all: List<UnlockRule> = listOf(
        // ---------------- Google Pixel ----------------
        UnlockRule(
            id = "google-default",
            brandId = "google",
            verdict = UnlockVerdictKind.YES_OFFICIALLY,
            reason = "Google lets owners unlock Pixel bootloaders: turn on OEM unlocking in Developer options, then unlock in fastboot.",
            requirements = listOf(
                "Turn on OEM unlocking in Developer options (the phone may need to be online to allow it).",
                "Unlock in fastboot mode and confirm on the phone.",
                "If OEM unlocking stays greyed out, the phone may be carrier-locked or a carrier model that cannot be unlocked.",
            ),
            losses = GENERIC_LOSSES + WIDEVINE + "Some Pixel AI features are reported to turn off after unlocking.",
            confidence = RuleConfidence.CONFIRMED,
            lastChecked = D,
            sourceUrl = SRC_AOSP_FASTBOOT,
            sourceLabel = "Android Open Source Project: Flash with Fastboot",
            officialUrl = SRC_AOSP_FASTBOOT,
        ),
        UnlockRule(
            id = "google-verizon",
            brandId = "google",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Verizon-model Pixels keep the bootloader locked by carrier policy. OEM unlocking stays greyed out even after the contract ends and the SIM is unlocked.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_PIXEL_CARRIER,
            sourceLabel = "Pixel OEM unlocking carrier-variant check (gsm6.com)",
            carriers = setOf(UnlockCarrier.VERIZON),
        ),

        // ---------------- Samsung ----------------
        UnlockRule(
            id = "samsung-default",
            brandId = "samsung",
            verdict = UnlockVerdictKind.UNKNOWN,
            reason = "It depends on the software version and where the phone was sold. Samsung phones in the US have not allowed bootloader unlocking for years, and reports say One UI 8 (Android 16) removed it everywhere. Tell us the Android version and region for a clearer answer.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_SAMMOBILE_UI8,
            sourceLabel = "SamMobile: One UI 8 removes bootloader unlock",
        ),
        UnlockRule(
            id = "samsung-us",
            brandId = "samsung",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Samsung removed bootloader unlocking from Galaxy phones sold in the United States years ago. US models have no official way to unlock.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_SAMMOBILE_UI8,
            sourceLabel = "SamMobile: One UI 8 removes bootloader unlock",
            regions = setOf(UnlockRegion.US),
        ),
        UnlockRule(
            id = "samsung-us-carrier",
            brandId = "samsung",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Samsung phones sold by US carriers do not allow bootloader unlocking.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_SAMMOBILE_UI8,
            sourceLabel = "SamMobile: One UI 8 removes bootloader unlock",
            carriers = setOf(UnlockCarrier.US_CARRIER, UnlockCarrier.VERIZON, UnlockCarrier.TMOBILE),
        ),
        UnlockRule(
            id = "samsung-us-model",
            brandId = "samsung",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "This model number ends in U or U1, which marks a US Galaxy model. US Galaxy models do not allow bootloader unlocking.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_SAMMOBILE_UI8,
            sourceLabel = "SamMobile: One UI 8 removes bootloader unlock",
            modelPatterns = listOf("^sm-[a-z]\\d{3}u1?[a-z]?$"),
        ),
        UnlockRule(
            id = "samsung-pre-ui8",
            brandId = "samsung",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "On One UI 7 (Android 15) or older, Galaxy phones sold outside the US could be unlocked with OEM unlocking. Updating to One UI 8 removes unlocking and relocks phones that were unlocked.",
            requirements = listOf(
                "Only outside the US. US models cannot be unlocked.",
                "Turn on OEM unlocking in Developer options, then use the unlock step in Download Mode.",
                "Do not update to One UI 8 if you want to keep the unlocked bootloader.",
            ),
            losses = SAMSUNG_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_SAMMOBILE_UI8,
            sourceLabel = "SamMobile: One UI 8 removes bootloader unlock",
            maxAndroid = 15,
            priority = -1,
        ),
        UnlockRule(
            id = "samsung-ui8",
            brandId = "samsung",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Reports and the Magisk developers say Samsung removed bootloader unlocking in One UI 8 (Android 16), in every region. Phones that were unlocked before the update are relocked, and going back to older software is blocked on most models.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_MAGISK_9447,
            sourceLabel = "Magisk issue #9447 (maintainer reply) and SamMobile",
            minAndroid = 16,
            priority = 2,
        ),

        // ---------------- Xiaomi / Redmi / POCO ----------------
        UnlockRule(
            id = "xiaomi-global",
            brandId = "xiaomi",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Xiaomi, Redmi and POCO phones sold outside mainland China can still be unlocked officially, but only after Xiaomi approves the request and a waiting time.",
            requirements = listOf(
                "A Xiaomi account in good standing; accounts younger than about 30 days are often refused.",
                "On HyperOS: apply for permission in the Xiaomi Community app. Only a limited number of requests are accepted each day.",
                "Bind the account to the phone under Developer options > Mi Unlock status, using mobile data and an active SIM.",
                "Wait, usually about 72 hours on HyperOS (7 days on MIUI), then unlock with Xiaomi's Mi Unlock tool on a Windows PC.",
                "Since 2025, one unlocked phone per account per year.",
            ),
            losses = GENERIC_LOSSES + "A warning screen shows on every boot.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_XIAOMI_GUIDE,
            sourceLabel = "HyperOS unlock guide (xiaomifirmware.com) and community unlock-status list",
        ),
        UnlockRule(
            id = "xiaomi-china",
            brandId = "xiaomi",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Xiaomi closed official bootloader unlocking for phones made for mainland China. The unlock request was removed from the China Community app.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_XIAOMI_CHINA,
            sourceLabel = "XimiTime: Xiaomi removes bootloader unlock in China",
            regions = setOf(UnlockRegion.CHINA),
        ),
        UnlockRule(
            id = "xiaomi-china-build",
            brandId = "xiaomi",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "This phone runs a mainland China build (CNXM). Xiaomi closed official bootloader unlocking for China builds.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_XIAOMI_CHINA,
            sourceLabel = "XimiTime: Xiaomi removes bootloader unlock in China",
            fingerprintPatterns = listOf("cnxm"),
            priority = 1,
        ),

        // ---------------- OnePlus ----------------
        UnlockRule(
            id = "oneplus-global",
            brandId = "oneplus",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Global OnePlus phones can be unlocked with OEM unlocking and fastboot. Phones sold in mainland China with ColorOS 16 or newer must apply through OnePlus's Deep Testing programme instead.",
            requirements = listOf(
                "Turn on OEM unlocking in Developer options, then unlock in fastboot mode.",
                "Mainland China phones on ColorOS 16 or newer: apply in Deep Testing (account age, ID checks, monthly quota, approval can take days).",
                "OnePlus 10T on later software is reported to have fastboot blocked.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_ONEPLUS_WOS,
            sourceLabel = WOS_LABEL + " (OnePlus)",
        ),
        UnlockRule(
            id = "oneplus-china",
            brandId = "oneplus",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "OnePlus phones sold in mainland China on ColorOS 16 or newer can only be unlocked through OnePlus's Deep Testing application, which became stricter in 2026.",
            requirements = listOf(
                "Apply to Deep Testing in the OnePlus Community (China).",
                "Since July 2026: account at least 60 days old, real-name and face check, 7 days of login on the phone, up to 4 phones per ID per year, review of about 7 working days.",
                "Approval expires after 14 days if not used.",
                "Carrier, company and government phones are excluded.",
            ),
            losses = listOf(WIPE, "OnePlus says the original warranty stays, but damage caused by unlocking is not covered for returns.", BANKING),
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_ONEPLUS_POLICY,
            sourceLabel = "Notebookcheck: OnePlus tightens ColorOS unlock policy",
            regions = setOf(UnlockRegion.CHINA),
        ),
        UnlockRule(
            id = "oneplus-tmobile",
            brandId = "oneplus",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "OnePlus phones bought from T-Mobile or Metro need an unlock token from OnePlus, and OnePlus asks for the original T-Mobile proof of purchase.",
            requirements = listOf(
                "Get the unlock token from OnePlus's unlock-token page.",
                "Keep the original T-Mobile proof of purchase.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_ONEPLUS_WOS,
            sourceLabel = WOS_LABEL + " (OnePlus)",
            carriers = setOf(UnlockCarrier.TMOBILE),
        ),

        // ---------------- Motorola ----------------
        UnlockRule(
            id = "motorola-default",
            brandId = "motorola",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Motorola runs an official unlock-code site, but it decides for each phone. Many carrier-sold models, and many budget E and older G models, are not eligible.",
            requirements = listOf(
                "Turn on OEM unlocking, read the phone's unlock data in fastboot, and paste it into Motorola's unlock site.",
                "If the site says the phone is not eligible, there is no official unlock.",
                "Phones bought from a carrier are often not eligible.",
            ),
            losses = GENERIC_LOSSES + "On some Motorola phones, relocking the bootloader later can brick the phone.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_MOTO_ELIGIBILITY,
            sourceLabel = "Motorola unlock eligibility explainer (gsm6.com)",
        ),
        UnlockRule(
            id = "motorola-carrier",
            brandId = "motorola",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Motorola's unlock site decides for each phone. Phones sold by US carriers and prepaid brands are usually not eligible, but only Motorola's site can say for sure.",
            requirements = listOf(
                "Check the phone's unlock data on Motorola's unlock site.",
                "If OEM unlocking is greyed out, or the site says not eligible, there is no official unlock.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_MOTO_ELIGIBILITY,
            sourceLabel = "Motorola unlock eligibility explainer (gsm6.com)",
            carriers = setOf(UnlockCarrier.US_CARRIER, UnlockCarrier.VERIZON, UnlockCarrier.TMOBILE),
        ),

        // ---------------- Sony ----------------
        UnlockRule(
            id = "sony-default",
            brandId = "sony",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Sony gives unlock codes for Xperia phones through its Open Devices site, but only for releases the carrier allows.",
            requirements = listOf(
                "Check the phone first: dial *#*#7378423#*#*, then Service info > Configuration > Rooting Status. If \"Bootloader unlock allowed\" is not Yes, it cannot be unlocked.",
                "Get the unlock code from Sony's site, then unlock in fastboot.",
                "Some carrier models, including Japanese carrier models, cannot be unlocked.",
            ),
            losses = GENERIC_LOSSES + "On Xperia models from before 2019, unlocking wipes camera and display tuning data for good.",
            confidence = RuleConfidence.CONFIRMED,
            lastChecked = D,
            sourceUrl = SRC_SONY,
            sourceLabel = "Sony Open Devices: How to unlock bootloader",
        ),

        // ---------------- Fairphone ----------------
        UnlockRule(
            id = "fairphone-default",
            brandId = "fairphone",
            verdict = UnlockVerdictKind.YES_OFFICIALLY,
            reason = "Fairphone publishes official unlock instructions for every model except the Fairphone 2.",
            requirements = listOf(
                "Update the phone, turn on OEM unlocking, then unlock in fastboot (and unlock_critical for the full unlock).",
            ),
            losses = listOf(WIPE, "Fairphone warns that an unlocked bootloader turns off security protections."),
            confidence = RuleConfidence.CONFIRMED,
            lastChecked = D,
            sourceUrl = SRC_FAIRPHONE,
            sourceLabel = "Fairphone Support: unlock or lock your bootloader",
        ),

        // ---------------- Nothing ----------------
        UnlockRule(
            id = "nothing-default",
            brandId = "nothing",
            verdict = UnlockVerdictKind.YES_OFFICIALLY,
            reason = "Nothing and CMF phones can be unlocked with OEM unlocking and fastboot, with no code from Nothing.",
            requirements = listOf("Turn on OEM unlocking in Developer options, then unlock in fastboot mode."),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("nothing"),
            sourceLabel = WOS_LABEL + " (Nothing)",
        ),

        // ---------------- SHIFT ----------------
        UnlockRule(
            id = "shift-default",
            brandId = "shift",
            verdict = UnlockVerdictKind.YES_OFFICIALLY,
            reason = "SHIFT phones can be unlocked with OEM unlocking and fastboot. SHIFT supports custom operating systems.",
            requirements = listOf("Turn on OEM unlocking in Developer options, then unlock in fastboot mode."),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("shift"),
            sourceLabel = WOS_LABEL + " (SHIFT)",
        ),

        // ---------------- HTC ----------------
        UnlockRule(
            id = "htc-until-2026",
            brandId = "htc",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "HTC's HTCdev site unlocks eligible older HTC phones, but HTC says it shuts down on December 31, 2026. Models released after June 2018 are not eligible.",
            requirements = listOf(
                "Only HTC models supported by HTCdev (released before June 2018, some carrier models excluded).",
                "Submit the phone's identifier token on HTCdev before December 31, 2026.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.CONFIRMED,
            lastChecked = D,
            sourceUrl = SRC_HTC_SHUTDOWN,
            sourceLabel = "Android Authority: HTC is shutting down its bootloader unlocking service",
            validUntil = "2026-12-31",
        ),
        UnlockRule(
            id = "htc-after-2026",
            brandId = "htc",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "HTC shut down HTCdev, its official bootloader unlock service, on December 31, 2026, with no replacement.",
            confidence = RuleConfidence.CONFIRMED,
            lastChecked = D,
            sourceUrl = SRC_HTC_SHUTDOWN,
            sourceLabel = "Android Authority: HTC is shutting down its bootloader unlocking service",
            validAfter = "2026-12-31",
        ),

        // ---------------- No official unlock ----------------
        UnlockRule(
            id = "huawei-default",
            brandId = "huawei",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Huawei stopped giving out bootloader unlock codes in 2018. (This brand entry also covers Honor: Honor publishes no official unlock programme.)",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_HUAWEI_2018,
            sourceLabel = "9to5Google: Huawei will no longer offer bootloader unlock codes",
        ),
        UnlockRule(
            id = "asus-default",
            brandId = "asus",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "ASUS took down its bootloader unlock tool, and ASUS said in October 2025 that it will not come back. Phones released after January 2024 are not covered.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("asus"),
            sourceLabel = WOS_LABEL + " (ASUS), quoting an ASUS reply",
        ),
        UnlockRule(
            id = "lg-default",
            brandId = "lg",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "LG shut down its developer unlock site in December 2021 when it stopped making phones. Only a few old models ever had an official unlock.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("lg"),
            sourceLabel = WOS_LABEL + " (LG)",
        ),
        UnlockRule(
            id = "vivo-default",
            brandId = "vivo",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "vivo and iQOO do not offer an official bootloader unlock for owners.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("vivo"),
            sourceLabel = WOS_LABEL + " (vivo)",
        ),
        UnlockRule(
            id = "meizu-default",
            brandId = "meizu",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "Meizu does not offer an official bootloader unlock.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("meizu"),
            sourceLabel = WOS_LABEL + " (Meizu)",
        ),
        UnlockRule(
            id = "zte-default",
            brandId = "zte",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "ZTE, nubia and REDMAGIC do not offer an official bootloader unlock for owners. REDMAGIC says it does not support unlocking the bootloader.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = SRC_REDMAGIC,
            sourceLabel = "REDMAGIC help: rooting or unlocking the bootloader",
        ),
        UnlockRule(
            id = "nokia-default",
            brandId = "nokia",
            verdict = UnlockVerdictKind.NOT_OFFICIALLY,
            reason = "HMD / Nokia does not offer an official bootloader unlock for most of its phones.",
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("nokia"),
            sourceLabel = WOS_LABEL + " (HMD)",
        ),

        // ---------------- Unclear ----------------
        UnlockRule(
            id = "oppo-default",
            brandId = "oppo",
            verdict = UnlockVerdictKind.UNKNOWN,
            reason = "Oppo offers an unlock request app (Deep Testing) only for some models, mainly phones sold in mainland China. Check with Oppo support for this model.",
            confidence = RuleConfidence.UNKNOWN,
            lastChecked = D,
            sourceUrl = wos("oppo"),
            sourceLabel = WOS_LABEL + " (OPPO)",
        ),
        UnlockRule(
            id = "realme-default",
            brandId = "realme",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "realme lets owners of supported models and regions unlock through its Deep Testing app. China and India models are supported; other regions depend on the model.",
            requirements = listOf(
                "Apply in realme's Deep Testing app, following realme's own forum instructions.",
                "Newer models may need a HeyTap account.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("oppo"),
            sourceLabel = WOS_LABEL + " (realme)",
        ),
        UnlockRule(
            id = "tecno-default",
            brandId = "tecno",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "TECNO phones with a MediaTek chip can be unlocked after a wait. Phones with a Unisoc chip cannot be unlocked.",
            requirements = listOf(
                "Sign in with a Tecno ID for two weeks before OEM unlocking becomes available.",
                "Then turn on OEM unlocking and unlock in fastboot.",
            ),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("tecno"),
            sourceLabel = WOS_LABEL + " (Tecno)",
        ),
        UnlockRule(
            id = "infinix-default",
            brandId = "infinix",
            verdict = UnlockVerdictKind.YES_BUT,
            reason = "Infinix phones with a MediaTek chip can be unlocked after a two-week wait. Phones with a Unisoc chip cannot be unlocked.",
            requirements = listOf("Wait about two weeks after setup, then turn on OEM unlocking and unlock in fastboot."),
            losses = GENERIC_LOSSES,
            confidence = RuleConfidence.REPORTED,
            lastChecked = D,
            sourceUrl = wos("infinix"),
            sourceLabel = WOS_LABEL + " (Infinix)",
        ),
        UnlockRule(
            id = "lenovo-default",
            brandId = "lenovo",
            verdict = UnlockVerdictKind.UNKNOWN,
            reason = "Lenovo does not publish a phone unlock programme. Motorola, which Lenovo owns, has its own unlock site.",
            confidence = RuleConfidence.UNKNOWN,
            lastChecked = D,
            sourceUrl = "https://en-us.support.motorola.com/app/standalone/bootloader/unlock-your-device-a",
            sourceLabel = "Motorola unlock site (Lenovo's phone unlock programme)",
        ),
        UnlockRule(
            id = "itel-default",
            brandId = "itel",
            verdict = UnlockVerdictKind.UNKNOWN,
            reason = "itel does not publish an unlock programme, and we found no reliable information for 2026.",
            confidence = RuleConfidence.UNKNOWN,
            lastChecked = D,
            sourceUrl = "https://www.itel-life.com/",
            sourceLabel = "itel official site",
        ),
        UnlockRule(
            id = "tcl-default",
            brandId = "tcl",
            verdict = UnlockVerdictKind.UNKNOWN,
            reason = "TCL / Alcatel publishes no unlock programme. Sources disagree on whether some models can be unlocked with OEM unlocking and fastboot.",
            confidence = RuleConfidence.UNKNOWN,
            lastChecked = D,
            sourceUrl = wos("tcl"),
            sourceLabel = WOS_LABEL + " (TCL)",
        ),
    )

    fun forBrand(brandId: String): List<UnlockRule> = all.filter { it.brandId == brandId }
}
