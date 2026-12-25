// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One module's current release, as a repository listing describes it. Metadata only. */
data class ListedModule(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Int,
    val zipUrl: String,
    val author: String?,
    val description: String?,
)

/** An entry the parser set aside, with why. */
data class RejectedModule(val index: Int, val id: String?, val reason: String)

/** A parsed MRepo-style v1 `modules.json`. [sha256] identifies these bytes, nothing more. */
data class ModuleListing(
    val repositoryId: String,
    val repositoryName: String,
    val sha256: String,
    val modules: List<ListedModule>,
    val rejected: List<RejectedModule>,
) {
    fun find(id: String): ListedModule? = modules.firstOrNull { it.id == id }

    fun search(query: String, limit: Int = 50): List<ListedModule> {
        val q = query.trim().lowercase()
        return modules.asSequence()
            .filter { q.isEmpty() || q in it.id.lowercase() || q in it.name.lowercase() }
            .take(limit)
            .toList()
    }
}

/** A listing kept on this device, with where and when it was fetched. */
data class KeptListing(val listing: ModuleListing, val url: String, val fetchedAt: String)

class ModuleListingException(message: String) : IOException(message)

/**
 * Reads a repository's `modules.json` with the same rules as the CLI's `rootforge module
 * catalog` (`core/module_catalog.py`): an entry is usable only with a valid id, name,
 * version, versionCode and one matching release with a plain https zipUrl; anything else
 * is listed as rejected with its reason. Duplicate module ids reject the whole listing.
 * A repository `verified` flag is ignored: it is not a cryptographic check.
 * Known difference: the CLI also rejects a listing with a duplicate JSON key; this parser
 * keeps the last value.
 */
object ModuleListingParser {
    const val MAX_BYTES: Long = 4L * 1024 * 1024
    const val MAX_MODULES = 4096
    const val MAX_VERSIONS = 128
    private const val MAX_TEXT = 4096
    private val ID = Regex("[A-Za-z][A-Za-z0-9_.-]{0,127}")
    private val json = Json { isLenient = false }

    private class Bad(message: String) : Exception(message)

    fun parse(bytes: ByteArray): ModuleListing {
        if (bytes.size > MAX_BYTES) throw ModuleListingException("listing exceeds size limit")
        val text = try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw ModuleListingException("listing is not UTF-8")
        }
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw ModuleListingException("invalid listing JSON")
        }
        if (root !is JsonObject) throw ModuleListingException("missing repository metadata")
        val meta = root["metadata"] as? JsonObject ?: throw ModuleListingException("missing repository metadata")
        if (int(meta["version"]) != 1L) throw ModuleListingException("unsupported repository metadata version")
        val rows = root["modules"] as? JsonArray ?: throw ModuleListingException("invalid modules list")
        if (rows.size > MAX_MODULES) throw ModuleListingException("invalid modules list")
        val repoId = try { text(root["id"], "repository id", 128) } catch (e: Bad) { throw ModuleListingException(e.message!!) }
        val repoName = try { text(root["name"], "repository name", 256) } catch (e: Bad) { throw ModuleListingException(e.message!!) }

        val seen = HashSet<String>()
        val modules = ArrayList<ListedModule>()
        val rejected = ArrayList<RejectedModule>()
        rows.forEachIndexed { i, row ->
            val rawId = ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val validId = rawId?.takeIf { ID.matches(it) }
            if (validId != null && !seen.add(validId)) throw ModuleListingException("duplicate module id")
            try {
                modules += entry(row)
            } catch (e: Bad) {
                rejected += RejectedModule(i, validId, e.message ?: "invalid entry")
            }
        }
        return ModuleListing(repoId, repoName, sha256(bytes), modules, rejected)
    }

    private fun entry(row: JsonElement): ListedModule {
        if (row !is JsonObject) throw Bad("module entry is not an object")
        val id = (row["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { ID.matches(it) }
            ?: throw Bad("invalid module id")
        val version = text(row["version"], "version", 128)
        val code = int(row["versionCode"])?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: throw Bad("invalid versionCode")
        val versions = row["versions"] as? JsonArray
        if (versions == null || versions.size !in 1..MAX_VERSIONS) throw Bad("invalid versions list")
        val selected = versions.filterIsInstance<JsonObject>().filter {
            int(it["versionCode"]) == code && (it["version"] as? JsonPrimitive)?.let { v -> v.isString && v.content == version } == true
        }
        if (selected.size != 1) throw Bad("current version has no unique matching artifact")
        return ListedModule(
            id = id,
            name = text(row["name"], "name", 256),
            version = version,
            versionCode = code.toInt(),
            zipUrl = httpsUrl(selected[0]["zipUrl"]),
            author = runCatching { text(row["author"], "author", 256) }.getOrNull(),
            description = runCatching { text(row["description"], "description", MAX_TEXT) }.getOrNull(),
        )
    }

    /** A whole JSON number; booleans, strings and fractions are not. */
    private fun int(e: JsonElement?): Long? {
        val p = e as? JsonPrimitive ?: return null
        if (p.isString || !Regex("-?[0-9]{1,19}").matches(p.content)) return null
        return p.content.toLongOrNull()
    }

    private fun text(e: JsonElement?, field: String, limit: Int): String {
        val p = e as? JsonPrimitive
        if (p == null || !p.isString) throw Bad("invalid $field")
        val s = p.content
        if (s.length > limit || s.isBlank() || s.any { it.code < 32 || it.code == 127 || it.isSurrogate() }) throw Bad("invalid $field")
        return s
    }

    /** Plain https URL: host present, no credentials, fragment, whitespace or backslash. */
    fun isPlainHttps(value: String): Boolean {
        if (value.any { it.isWhitespace() } || '\\' in value || value.length > MAX_TEXT) return false
        return try {
            val u = URI(value)
            u.scheme == "https" && !u.host.isNullOrEmpty() && u.rawUserInfo == null && u.rawFragment == null && u.port in -1..65535
        } catch (e: Exception) {
            false
        }
    }

    private fun httpsUrl(e: JsonElement?): String {
        val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw Bad("invalid HTTPS zipUrl")
        if (!isPlainHttps(s)) throw Bad("invalid HTTPS zipUrl")
        return s
    }

    internal fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Opens an https URL for reading; redirects away from https are refused. */
fun interface HttpsOpener {
    fun open(url: String): InputStream
}

object DefaultHttpsOpener : HttpsOpener {
    override fun open(url: String): InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "rootforge-module-listing")
        val code = c.responseCode
        if (code != 200) { c.disconnect(); throw IOException("HTTP $code from ${c.url.host}") }
        // HttpURLConnection does not follow a redirect that changes protocol; check anyway.
        if (c.url.protocol != "https") { c.disconnect(); throw IOException("Redirected away from https") }
        return object : java.io.FilterInputStream(c.inputStream) {
            override fun close() { try { super.close() } finally { c.disconnect() } }
        }
    }
}

/**
 * Keeps repository listings in [dir] and downloads listed modules. Mirrors the CLI's
 * `module refresh` and `module fetch`: a listing is kept only if it parses, a failed
 * refresh leaves the kept copy, one repository id stays bound to one address, and a
 * module zip is kept only when its SHA-256 equals the one the user gave, it passes
 * [ModuleArchiveCheck], and its `module.prop` id and versionCode match the listing.
 */
class ModuleListingStore(
    private val dir: File,
    private val opener: HttpsOpener = DefaultHttpsOpener,
) {
    private val REPO_ID = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
    private val HEX64 = Regex("[0-9a-f]{64}")
    private val json = Json { prettyPrint = true }

    /** Listings kept on this device; a file that no longer parses is skipped. */
    fun kept(): List<KeptListing> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && !f.name.endsWith(".source.json") }.orEmpty()
        return files.sortedBy { it.name }.mapNotNull { f ->
            runCatching {
                val listing = ModuleListingParser.parse(f.readBytes())
                val source = File(dir, f.name.removeSuffix(".json") + ".source.json")
                val record = runCatching { Json.parseToJsonElement(source.readText()) as JsonObject }.getOrNull()
                KeptListing(
                    listing,
                    (record?.get("url") as? JsonPrimitive)?.content.orEmpty(),
                    (record?.get("fetched_at") as? JsonPrimitive)?.content.orEmpty(),
                )
            }.getOrNull()
        }
    }

    /** Blocking; call off the main thread. */
    fun refresh(url: String, now: () -> Instant = Instant::now): KeptListing {
        if (!ModuleListingParser.isPlainHttps(url)) {
            throw ModuleListingException("Listing address must be a plain https:// URL with no credentials or fragment")
        }
        dir.mkdirs()
        val bytes = try {
            opener.open(url).use { readCapped(it, ModuleListingParser.MAX_BYTES) }
        } catch (e: ModuleListingException) {
            throw e
        } catch (e: IOException) {
            throw ModuleListingException("Download failed: ${e.message}; the kept copy is unchanged")
        }
        val listing = try {
            ModuleListingParser.parse(bytes)
        } catch (e: ModuleListingException) {
            throw ModuleListingException("Not a valid repository listing: ${e.message}; the kept copy is unchanged")
        }
        val id = listing.repositoryId
        if (!REPO_ID.matches(id)) throw ModuleListingException("Repository id is not usable as a file name; the kept copy is unchanged")
        val source = File(dir, "$id.source.json")
        if (source.isFile) {
            val record = runCatching { Json.parseToJsonElement(source.readText()) as JsonObject }.getOrNull()
                ?: throw ModuleListingException("Unreadable source record for $id; clear it to refresh")
            val keptUrl = (record["url"] as? JsonPrimitive)?.content
            if (keptUrl != url) throw ModuleListingException("Repository $id is already kept from another address; the kept copy is unchanged")
        }
        val fetchedAt = now().toString()
        writeAtomic(File(dir, "$id.json"), bytes)
        val record = buildJsonObject {
            put("url", url)
            put("snapshot_sha256", listing.sha256)
            put("bytes", bytes.size)
            put("fetched_at", fetchedAt)
        }
        writeAtomic(source, json.encodeToString(JsonObject.serializer(), record).toByteArray())
        return KeptListing(listing, url, fetchedAt)
    }

    /**
     * Downloads [moduleId]'s current release into [target] (a library path). Blocking.
     * Returns the zip check report; on any failure nothing is left at [target] or beside it.
     */
    fun download(listing: ModuleListing, moduleId: String, expectedSha256: String, target: File): ModuleArchiveReport {
        val expected = expectedSha256.trim().lowercase()
        if (!HEX64.matches(expected)) {
            throw ModuleListingException("Enter the zip's SHA-256 (64 hex digits). Repositories publish none, so RootForge needs yours.")
        }
        val entry = listing.find(moduleId) ?: throw ModuleListingException("$moduleId is not a usable entry in ${listing.repositoryName}")
        val part = File(target.parentFile, target.name + ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                opener.open(entry.zipUrl).use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > ModuleArchiveCheck.MAX_ARCHIVE_BYTES) throw ModuleListingException("Download exceeds size limit")
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                }
            } catch (e: ModuleListingException) {
                throw e
            } catch (e: IOException) {
                throw ModuleListingException("Download failed: ${e.message}")
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) throw ModuleListingException("SHA-256 mismatch: expected $expected, got $actual. The file was not kept.")
            val report = try {
                ModuleArchiveCheck.inspect(part)
            } catch (e: ModuleArchiveException) {
                throw ModuleListingException("The download is not an intact module zip: ${e.message}")
            }
            if (!report.ok) throw ModuleListingException(report.refusal(target.name))
            if (report.moduleProp["id"] != entry.id) throw ModuleListingException("module.prop id is not ${entry.id}. The file was not kept.")
            if (report.moduleProp["versionCode"] != entry.versionCode.toString()) {
                throw ModuleListingException("module.prop versionCode does not match the listing's current release. The file was not kept.")
            }
            if (!part.renameTo(target)) throw ModuleListingException("Could not store ${target.name}")
            return report
        } finally {
            part.delete()
        }
    }

    private fun readCapped(input: InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) throw ModuleListingException("Download exceeds size limit; the kept copy is unchanged")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val tmp = File(dir, ".${target.name}.part")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Could not store ${target.name}")
        }
    }

    companion object {
        /** Library file name for a listed module's current release. */
        fun libraryName(module: ListedModule): String = "${module.id}-${module.versionCode}.zip"

        /** A listing checked on 2026-12-24 that parses with these rules (111 usable, 6 rejected then). */
        const val SUGGESTED_URL = "https://raw.githubusercontent.com/Magisk-Modules-Alt-Repo/json-v2/main/json/modules.json"
    }
}
