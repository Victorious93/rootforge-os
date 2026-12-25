// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleListingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(id: String, extra: String = "", code: Int = 1, url: String = "https://example.invalid/$id.zip") =
        """{"id":"$id","name":"$id","version":"v1","versionCode":$code,"author":"a","description":"d"$extra,
           "versions":[{"version":"v1","versionCode":$code,"zipUrl":"$url"}]}"""

    private fun listing(vararg rows: String, id: String = "t") =
        """{"id":"$id","name":"Test repository","metadata":{"version":1},"modules":[${rows.joinToString(",")}]}""".toByteArray()

    private fun zip(prop: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("module.prop")); z.write(prop.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("service.sh")); z.write("echo hi\n".toByteArray()); z.closeEntry()
        }
        return out.toByteArray()
    }

    private val goodZip = zip("id=example\nname=Example\nversion=v1\nversionCode=1\nauthor=a\ndescription=d\n")
    private val goodSha = ModuleListingParser.sha256(goodZip)

    /** Serves fixed bytes per URL and records what was opened. */
    private class FakeOpener(val bodies: Map<String, ByteArray>) : HttpsOpener {
        val opened = mutableListOf<String>()
        override fun open(url: String) = ByteArrayInputStream(bodies[url] ?: throw IOException("HTTP 404")).also { opened += url }
    }

    @Test
    fun parsesUsableEntriesAndListsRejectedOnes() {
        val bad = listOf(
            entry("../escape"), entry("bool").replace("\"versionCode\":1,", "\"versionCode\":true,"),
            entry("http", url = "http://example.invalid/a.zip"), entry("creds", url = "https://u:p@example.invalid/a.zip"),
            entry("frag", url = "https://example.invalid/a.zip#x"),
            """{"id":"noversions","name":"n","version":"v1","versionCode":1,"versions":[]}""",
        )
        val parsed = ModuleListingParser.parse(listing(entry("ok"), *bad.toTypedArray()))
        assertEquals(listOf("ok"), parsed.modules.map { it.id })
        assertEquals(bad.size, parsed.rejected.size)
        assertNull(parsed.rejected.first().id)
        assertEquals(64, parsed.sha256.length)
        assertEquals("ok", parsed.search("OK").single().id)
    }

    @Test
    fun currentReleaseIsTheAdvertisedOneNotTheHighest() {
        val row = """{"id":"m","name":"m","version":"v1","versionCode":1,"versions":[
            {"version":"v1","versionCode":1,"zipUrl":"https://example.invalid/old.zip"},
            {"version":"v9","versionCode":9,"zipUrl":"https://example.invalid/new.zip"}]}"""
        assertEquals("https://example.invalid/old.zip", ModuleListingParser.parse(listing(row)).find("m")!!.zipUrl)
    }

    @Test
    fun wholeListingRejections() {
        val cases = listOf(
            "<html>rate limited</html>".toByteArray(),
            "{}".toByteArray(),
            """{"id":"t","name":"T","metadata":{"version":2},"modules":[]}""".toByteArray(),
            listing(entry("dup"), entry("dup")),
        )
        for (c in cases) {
            try {
                ModuleListingParser.parse(c)
                fail("expected rejection for ${String(c).take(30)}")
            } catch (e: ModuleListingException) {
                assertFalse(e.message.isNullOrBlank())
            }
        }
    }

    @Test
    fun refreshKeepsOnlyValidListingsAndBindsIdToAddress() {
        val url = "https://example.invalid/modules.json"
        val dir = tmp.newFolder("repos")
        var body = listing(entry("example"))
        val store = ModuleListingStore(dir, HttpsOpener { ByteArrayInputStream(body) })
        val kept = store.refresh(url) { Instant.parse("2026-12-24T00:00:00Z") }
        assertEquals("t", kept.listing.repositoryId)
        assertEquals(1, store.kept().single().listing.modules.size)
        assertEquals(url, store.kept().single().url)

        body = "<html>error</html>".toByteArray()
        expect("Not a valid repository listing") { store.refresh(url) }
        assertEquals(1, store.kept().single().listing.modules.size)

        body = listing(entry("other"))
        expect("another address") { store.refresh("https://mirror.invalid/modules.json") }
        assertEquals("example", store.kept().single().listing.modules.single().id)

        for (bad in listOf("http://example.invalid/m.json", "file:///etc/passwd", "https://u:p@example.invalid/m.json", "https://example.invalid/m.json#x")) {
            expect("plain https") { store.refresh(bad) }
        }
        body = listing(entry("x"), id = "../escape")
        expect("file name") { store.refresh(url) }
        assertEquals(listOf("t.json", "t.source.json"), dir.list()!!.sorted())
    }

    @Test
    fun downloadNeedsTheRightChecksumAndAPassingZip() {
        val listed = ModuleListingParser.parse(listing(entry("example")))
        val lib = tmp.newFolder("library")
        val target = File(lib, ModuleListingStore.libraryName(listed.find("example")!!))
        assertEquals("example-1.zip", target.name)
        val zipUrl = "https://example.invalid/example.zip"

        val opener = FakeOpener(mapOf(zipUrl to goodZip))
        val store = ModuleListingStore(tmp.newFolder("repos"), opener)
        expect("64 hex digits") { store.download(listed, "example", "abc", target) }
        assertTrue(opener.opened.isEmpty())
        expect("SHA-256 mismatch") { store.download(listed, "example", "0".repeat(64), target) }
        assertTrue(lib.list()!!.isEmpty())

        val report = store.download(listed, "example", goodSha.uppercase(), target)
        assertTrue(report.ok)
        assertTrue(target.isFile)
        assertEquals(listOf("example-1.zip"), lib.list()!!.toList())
        target.delete()

        val wrongCode = zip("id=example\nversionCode=2\n")
        val s2 = ModuleListingStore(tmp.newFolder("r2"), FakeOpener(mapOf(zipUrl to wrongCode)))
        expect("versionCode") { s2.download(listed, "example", ModuleListingParser.sha256(wrongCode), target) }
        val html = "<html>page</html>".toByteArray()
        val s3 = ModuleListingStore(tmp.newFolder("r3"), FakeOpener(mapOf(zipUrl to html)))
        expect("not an intact module zip") { s3.download(listed, "example", ModuleListingParser.sha256(html), target) }
        expect("not a usable entry") { store.download(listed, "absent", goodSha, target) }
        assertTrue(lib.list()!!.isEmpty())
    }

    private fun expect(needle: String, block: () -> Unit) {
        try {
            block()
            fail("expected an error containing '$needle'")
        } catch (e: ModuleListingException) {
            assertTrue("'${e.message}' lacks '$needle'", e.message!!.contains(needle))
        }
    }
}
