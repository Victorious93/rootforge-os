// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.device

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** What we know about the phone being checked. Unknown fields stay null / ANY. */
data class UnlockQuery(
    val brandId: String? = null,
    val model: String? = null,
    val modelNumber: String? = null,
    val product: String? = null,
    val codename: String? = null,
    val fingerprint: String? = null,
    /** Android release, e.g. "16" or "15". */
    val androidVersion: String? = null,
    val region: UnlockRegion = UnlockRegion.ANY,
    val carrier: UnlockCarrier = UnlockCarrier.ANY,
    val bootloader: BootloaderLock = BootloaderLock.UNKNOWN,
    /** Where the region / carrier guess came from, shown to the user. */
    val detectedNote: String? = null,
)

/** The plain answer shown before any root plan. */
data class UnlockVerdict(
    val kind: UnlockVerdictKind,
    val brandName: String,
    val headline: String,
    val reason: String,
    val requirements: List<String>,
    val losses: List<String>,
    val officialUrl: String?,
    val officialLabel: String?,
    val sourceUrl: String?,
    val sourceLabel: String?,
    val confidence: RuleConfidence,
    val lastChecked: String?,
    val stale: Boolean,
    val ruleId: String?,
    val bootloaderNote: String?,
    val detectedNote: String?,
    /** Other rules for this maker, so the user can see what changes the answer. */
    val otherRules: List<UnlockRule>,
) {
    val notOfficial: Boolean get() = kind == UnlockVerdictKind.NOT_OFFICIALLY
}

object Unlockability {
    /** Builds a query from a phone RootForge identified, guessing region from model numbers and builds. */
    fun queryFor(identity: DeviceIdentity?): UnlockQuery {
        if (identity == null) return UnlockQuery()
        val brand = BrandCatalog.forIdentity(identity)
        val base = UnlockQuery(
            brandId = brand?.id,
            model = identity.model,
            modelNumber = identity.modelNumber,
            product = identity.product,
            codename = identity.codename,
            fingerprint = identity.fingerprint,
            androidVersion = identity.androidVersion,
            bootloader = identity.bootloader,
        )
        return base.copy(region = guessRegion(base), detectedNote = guessNote(base))
    }

    private fun modelStrings(q: UnlockQuery): List<String> =
        listOfNotNull(q.model, q.modelNumber, q.product, q.codename).map { it.trim() }

    /** US Samsung model numbers end in U (carrier) or U1 (unlocked). */
    private val SAMSUNG_US_MODEL = Regex("^sm-[a-z]\\d{3}u1?[a-z]?$", RegexOption.IGNORE_CASE)

    fun guessRegion(q: UnlockQuery): UnlockRegion {
        if (q.region != UnlockRegion.ANY) return q.region
        if (q.brandId == "samsung" && modelStrings(q).any { SAMSUNG_US_MODEL.matches(it) }) return UnlockRegion.US
        val fp = q.fingerprint?.lowercase().orEmpty()
        if (q.brandId == "xiaomi" && fp.contains("cnxm")) return UnlockRegion.CHINA
        return UnlockRegion.ANY
    }

    private fun guessNote(q: UnlockQuery): String? {
        if (q.region != UnlockRegion.ANY) return null
        if (q.brandId == "samsung" && modelStrings(q).any { SAMSUNG_US_MODEL.matches(it) }) {
            return "Region guessed from the model number: US Samsung models end in U or U1."
        }
        val fp = q.fingerprint?.lowercase().orEmpty()
        if (q.brandId == "xiaomi" && fp.contains("cnxm")) return "Region guessed from the build name: CNXM means a mainland China build."
        return null
    }

    private fun androidMajor(v: String?): Int? =
        v?.trim()?.substringBefore('.')?.toIntOrNull()

    private fun date(s: String): LocalDate = LocalDate.parse(s)

    private fun matches(rule: UnlockRule, q: UnlockQuery, region: UnlockRegion, today: LocalDate): Boolean {
        if (rule.brandId != q.brandId) return false
        if (rule.regions.isNotEmpty() && region !in rule.regions) return false
        if (rule.carriers.isNotEmpty() && q.carrier !in rule.carriers) return false
        if (rule.modelPatterns.isNotEmpty()) {
            val models = modelStrings(q)
            val hit = rule.modelPatterns.any { p ->
                val re = Regex(p, RegexOption.IGNORE_CASE)
                models.any { re.containsMatchIn(it) }
            }
            if (!hit) return false
        }
        if (rule.fingerprintPatterns.isNotEmpty()) {
            val fp = q.fingerprint.orEmpty()
            if (fp.isEmpty() || rule.fingerprintPatterns.none { Regex(it, RegexOption.IGNORE_CASE).containsMatchIn(fp) }) return false
        }
        val major = androidMajor(q.androidVersion)
        if (rule.minAndroid != null || rule.maxAndroid != null) {
            if (major == null) return false
            if (rule.minAndroid != null && major < rule.minAndroid) return false
            if (rule.maxAndroid != null && major > rule.maxAndroid) return false
        }
        rule.validUntil?.let { if (today.isAfter(date(it))) return false }
        rule.validAfter?.let { if (!today.isAfter(date(it))) return false }
        return true
    }

    /** The rule that answers [query] on [today], or null when the maker is unknown. */
    fun ruleFor(query: UnlockQuery, today: LocalDate): UnlockRule? {
        val brandId = query.brandId ?: return null
        val region = guessRegion(query)
        return UnlockRules.forBrand(brandId)
            .filter { matches(it, query, region, today) }
            .maxWithOrNull(compareBy<UnlockRule>({ it.specificity }, { it.priority }))
    }

    fun isStale(lastChecked: String, today: LocalDate): Boolean =
        ChronoUnit.DAYS.between(date(lastChecked), today) > UnlockRules.STALE_AFTER_DAYS

    fun check(identity: DeviceIdentity?, today: LocalDate = LocalDate.now()): UnlockVerdict =
        check(queryFor(identity), today)

    fun check(query: UnlockQuery, today: LocalDate = LocalDate.now()): UnlockVerdict {
        val brand = query.brandId?.let { BrandCatalog.byId(it) }
        val rule = ruleFor(query, today)
        val bootNote = when (query.bootloader) {
            BootloaderLock.UNLOCKED -> "This phone's bootloader is already unlocked."
            BootloaderLock.LOCKED -> "This phone's bootloader is locked now."
            BootloaderLock.UNKNOWN -> null
        }
        if (brand == null || rule == null) {
            return UnlockVerdict(
                kind = UnlockVerdictKind.UNKNOWN,
                brandName = brand?.displayName ?: "Unknown maker",
                headline = UnlockVerdictKind.UNKNOWN.label,
                reason = if (brand == null) {
                    "RootForge does not recognise this maker, so it cannot say whether the bootloader can be unlocked."
                } else {
                    "There is no rule for this phone yet."
                },
                requirements = emptyList(),
                losses = emptyList(),
                officialUrl = null,
                officialLabel = null,
                sourceUrl = null,
                sourceLabel = null,
                confidence = RuleConfidence.UNKNOWN,
                lastChecked = null,
                stale = false,
                ruleId = null,
                bootloaderNote = bootNote,
                detectedNote = query.detectedNote,
                otherRules = brand?.let { UnlockRules.forBrand(it.id) }.orEmpty(),
            )
        }
        val portal = UnlockPortals.byId(brand.portalId)
        val official = if (rule.verdict == UnlockVerdictKind.NOT_OFFICIALLY) {
            null
        } else {
            rule.officialUrl ?: portal?.url?.takeIf { portal.offered }
        }
        val notOfficial = rule.verdict == UnlockVerdictKind.NOT_OFFICIALLY
        return UnlockVerdict(
            kind = rule.verdict,
            brandName = brand.displayName,
            headline = rule.verdict.label,
            reason = rule.reason,
            // "Not officially" shows only the verdict and the reason.
            requirements = if (notOfficial) emptyList() else rule.requirements,
            losses = if (notOfficial) emptyList() else rule.losses,
            officialUrl = official,
            officialLabel = official?.let { if (portal?.url == it) "Official unlock site" else "Official unlock instructions" },
            sourceUrl = rule.sourceUrl,
            sourceLabel = rule.sourceLabel,
            confidence = rule.confidence,
            lastChecked = rule.lastChecked,
            stale = isStale(rule.lastChecked, today),
            ruleId = rule.id,
            bootloaderNote = bootNote,
            detectedNote = query.detectedNote ?: guessNote(query),
            otherRules = UnlockRules.forBrand(brand.id).filter { it.id != rule.id },
        )
    }
}
