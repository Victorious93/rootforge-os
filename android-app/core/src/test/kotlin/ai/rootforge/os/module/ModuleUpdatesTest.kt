// Licensed under the Apache License, Version 2.0. See LICENSE in this directory.
package ai.rootforge.os.module

import org.junit.Assert.assertEquals
import org.junit.Test

class ModuleUpdatesTest {
    private fun listing(repo: String, vararg rows: Pair<String, Int>): KeptListing {
        val modules = rows.joinToString(",") { (id, code) ->
            """{"id":"$id","name":"$id","version":"v$code","versionCode":$code,
               "versions":[{"version":"v$code","versionCode":$code,"zipUrl":"https://example.invalid/$id.zip"}]}"""
        }
        val bytes = """{"id":"$repo","name":"Repo $repo","metadata":{"version":1},"modules":[$modules]}""".toByteArray()
        return KeptListing(ModuleListingParser.parse(bytes), "https://example.invalid/$repo.json", "2026-12-25T00:00:00Z")
    }

    private fun installed(id: String, code: String) =
        InstalledModule(id, id, "v$code", code, "", "", enabled = true, removePending = false, updatePending = false)

    @Test
    fun comparesByIdAndVersionCode() {
        val kept = listOf(listing("a", "older" to 5, "same" to 3, "newer" to 1, "odd" to 2))
        val result = ModuleUpdates.compare(
            listOf(installed("older", "4"), installed("same", "3"), installed("newer", "9"), installed("odd", "x1"), installed("absent", "1")),
            kept,
        ).associate { it.installed.id to it.state }
        assertEquals(ModuleUpdateState.UPDATE_AVAILABLE, result["older"])
        assertEquals(ModuleUpdateState.UP_TO_DATE, result["same"])
        assertEquals(ModuleUpdateState.NEWER_THAN_LISTING, result["newer"])
        assertEquals(ModuleUpdateState.UNKNOWN_VERSION, result["odd"])
        assertEquals(ModuleUpdateState.NOT_LISTED, result["absent"])
    }

    @Test
    fun twoListingsThatDisagreeAreShownBoth() {
        val status = ModuleUpdates.compare(listOf(installed("m", "1")), listOf(listing("b", "m" to 3), listing("a", "m" to 2))).single()
        assertEquals(ModuleUpdateState.LISTINGS_DISAGREE, status.state)
        assertEquals(listOf("a", "b"), status.listed.map { it.repositoryId })
        assertEquals("listings differ: v2 (2) in Repo a; v3 (3) in Repo b", status.summary())
        val agree = ModuleUpdates.compare(listOf(installed("m", "1")), listOf(listing("a", "m" to 2), listing("b", "m" to 2))).single()
        assertEquals(ModuleUpdateState.UPDATE_AVAILABLE, agree.state)
        assertEquals("not in a kept listing", ModuleUpdates.compare(listOf(installed("z", "1")), emptyList()).single().summary())
    }
}
