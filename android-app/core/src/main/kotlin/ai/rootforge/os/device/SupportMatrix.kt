// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
// Victorious Framework
package ai.rootforge.os.device

import ai.rootforge.os.catalog.BuildCatalog
import ai.rootforge.os.catalog.CatalogEntry

/** How a maker lets owners unlock the bootloader, from RootForge's own brand table. */
enum class UnlockRoute(val label: String) {
    /** The maker runs an unlock-token or unlock-code site. */
    TOKEN_SITE("Unlock site"),

    /** OEM unlocking in Developer options, then `fastboot flashing unlock`. */
    FASTBOOT("Fastboot unlock"),

    /** The maker offers no official unlock today. */
    CLOSED("No official unlock"),
}

/** What RootForge can do for one maker. Built from tables already in the app; nothing is fetched. */
data class BrandSupport(
    val brand: BrandRecord,
    val unlock: UnlockRoute,
    val unlockUrl: String?,
    val rootWizard: Boolean,
    val fastbootFlash: Boolean,
    val edlGuide: Boolean,
    val firmwarePage: String?,
    val note: String,
)

/** One phone model in the build catalog, with what the catalog lists for it. */
data class ModelSupport(
    val brandName: String,
    val model: String,
    val codename: String,
    val brand: BrandRecord?,
    val unlock: UnlockRoute?,
    val roms: Int,
    val recoveries: Int,
    val roots: Int,
    val recoveryNames: List<String>,
)

object SupportMatrix {
    fun unlockRoute(brand: BrandRecord): UnlockRoute {
        val portal = UnlockPortals.byId(brand.portalId)
        return when {
            !brand.unlockOffered -> UnlockRoute.CLOSED
            portal?.url != null -> UnlockRoute.TOKEN_SITE
            else -> UnlockRoute.FASTBOOT
        }
    }

    fun brands(): List<BrandSupport> = BrandCatalog.all.map { b ->
        val route = unlockRoute(b)
        BrandSupport(
            brand = b,
            unlock = route,
            unlockUrl = if (route == UnlockRoute.TOKEN_SITE) UnlockPortals.byId(b.portalId)?.url else null,
            rootWizard = b.guideKind != RootGuideKind.GENERIC,
            fastbootFlash = b.unlockOffered,
            edlGuide = b.usesMsm,
            firmwarePage = b.firmware?.url,
            note = b.note,
        )
    }

    /** Whole-word match of a catalog brand string ("OnePlus", "Xiaomi / Redmi") against the brand table. */
    fun brandFor(name: String): BrandRecord? {
        val words = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()
        if (words.isEmpty()) return null
        return BrandCatalog.all.firstOrNull { rec -> rec.aliases.any { it.lowercase() in words } }
    }

    /**
     * Folds every ROM, recovery and root entry of [catalog] into one row per
     * (brand, codename). A device listed with several codenames ("a/b") stays one row
     * under the codename text as the catalog wrote it.
     */
    fun models(catalog: BuildCatalog): List<ModelSupport> {
        data class Acc(
            var brandName: String,
            var model: String,
            val codename: String,
            var roms: Int = 0,
            var recoveries: Int = 0,
            var roots: Int = 0,
            val recoveryNames: MutableSet<String> = linkedSetOf(),
        )
        val acc = LinkedHashMap<String, Acc>()
        fun add(entries: List<CatalogEntry>, kind: Int) {
            for (entry in entries) {
                for (d in entry.devices) {
                    val codename = d.codename.trim()
                    if (codename.isEmpty()) continue
                    val key = d.brand.trim().lowercase() + "|" + codename.lowercase()
                    val a = acc.getOrPut(key) { Acc(d.brand.trim(), d.model.trim(), codename) }
                    if (a.model.isEmpty()) a.model = d.model.trim()
                    when (kind) {
                        0 -> a.roms++
                        1 -> { a.recoveries++; a.recoveryNames += entry.name }
                        else -> a.roots++
                    }
                }
            }
        }
        add(catalog.roms, 0)
        add(catalog.recoveries, 1)
        add(catalog.roots, 2)
        return acc.values.map { a ->
            val rec = brandFor(a.brandName)
            ModelSupport(
                brandName = a.brandName,
                model = a.model,
                codename = a.codename,
                brand = rec,
                unlock = rec?.let { unlockRoute(it) },
                roms = a.roms,
                recoveries = a.recoveries,
                roots = a.roots,
                recoveryNames = a.recoveryNames.toList(),
            )
        }.sortedWith(compareBy({ it.brandName.lowercase() }, { it.model.lowercase() }, { it.codename.lowercase() }))
    }

    /** Case-insensitive match on brand, model or codename; blank returns everything. */
    fun filterModels(rows: List<ModelSupport>, query: String): List<ModelSupport> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return rows
        return rows.filter { r ->
            r.brandName.lowercase().contains(q) || r.model.lowercase().contains(q) || r.codename.lowercase().contains(q)
        }
    }

    fun filterBrands(rows: List<BrandSupport>, query: String): List<BrandSupport> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return rows
        return rows.filter { r -> r.brand.displayName.lowercase().contains(q) || r.brand.tokens().any { it.contains(q) } }
    }

    /** The row for the phone you are looking at, if its brand is in the table. */
    fun brandRowFor(identity: DeviceIdentity?, rows: List<BrandSupport>): BrandSupport? {
        val rec = BrandCatalog.forIdentity(identity) ?: return null
        return rows.firstOrNull { it.brand.id == rec.id }
    }
}
