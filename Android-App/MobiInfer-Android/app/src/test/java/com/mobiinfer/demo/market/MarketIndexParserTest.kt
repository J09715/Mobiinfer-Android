package com.mobiinfer.demo.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MarketIndexParserTest {

    @Test
    fun bundledIndexParsesCleanly() {
        val json = locateRepoFile("Android-App/MobiInfer-Android/app/src/main/assets/market/index.json").readText()
        val result = MarketIndexParser.parse(json)
        assertTrue("bundled index should not reject entries: ${result.rejections}", result.rejections.isEmpty())
        assertTrue(result.entries.size >= 8)
        assertNotNull(result.updatedAt)
        val ids = result.entries.map { it.id }.toSet()
        // Built-in entries are synthesized from ModelCatalog (BuiltinMarketCatalog),
        // so the JSON index must not carry builtinModelId rows anymore.
        assertFalse("qwen35-35b-a3b-q3km" in ids)
        assertFalse("qwen3-vl-4b-instruct" in ids)
        assertFalse("krea2-turbo-q4" in ids)
        assertTrue("llama-3.3-70b-q4km" in ids)
        assertTrue("voxcpm2-tts" in ids)
        for (entry in result.entries) {
            assertTrue("entry ${entry.id} has no files", entry.files.isNotEmpty())
            assertTrue("entry ${entry.id} has no license", entry.license.isNotBlank())
            assertTrue("entry ${entry.id} must not claim a builtinModelId", entry.builtinModelId == null)
        }
    }

    @Test
    fun encodeParseRoundTripPreservesEntries() {
        val json = locateRepoFile("Android-App/MobiInfer-Android/app/src/main/assets/market/index.json").readText()
        val original = MarketIndexParser.parse(json).entries
        val encoded = MarketIndexParser.encode(original, "2027-01-01T00:00:00Z")
        val reparsed = MarketIndexParser.parse(encoded)
        assertTrue(reparsed.rejections.isEmpty())
        assertEquals(original.size, reparsed.entries.size)
        assertEquals(original.map { it.id }, reparsed.entries.map { it.id })
        assertEquals(original.map { it.totalBytes }, reparsed.entries.map { it.totalBytes })
        assertEquals(original.map { it.backendHints }, reparsed.entries.map { it.backendHints })
        assertEquals(original.map { it.builtinModelId }, reparsed.entries.map { it.builtinModelId })
    }

    @Test
    fun rejectsUnsafePathsAndMissingLicense() {
        val base = validEntryJson()
        base.getJSONArray("files").getJSONObject(0).put("path", "../escape.gguf")
        val unsafe = MarketIndexParser.parseEntry(base)
        assertNull(unsafe.first)
        assertEquals(MarketRule.F3_FILES, unsafe.second?.rule)

        val noLicense = validEntryJson().put("license", "")
        val rejected = MarketIndexParser.parseEntry(noLicense)
        assertNull(rejected.first)
        assertEquals(MarketRule.F5_LICENSE, rejected.second?.rule)
    }

    @Test
    fun rejectsUnsupportedAndNonGenerativeArchitecture() {
        val unknown = validEntryJson().put("architecture", "unknown-arch").put("family", "unknown-arch")
        assertEquals(MarketRule.F2_ARCHITECTURE, MarketIndexParser.parseEntry(unknown).second?.rule)

        val bert = validEntryJson().put("architecture", "bert").put("family", "bert")
        assertEquals(MarketRule.F6_PURPOSE, MarketIndexParser.parseEntry(bert).second?.rule)

        val tagged = validEntryJson().put("tags", JSONArray().put("embedding"))
        assertEquals(MarketRule.F6_PURPOSE, MarketIndexParser.parseEntry(tagged).second?.rule)
    }

    @Test
    fun rejectsTypeFormatMismatchAndImplausibleSize() {
        val mismatch = validEntryJson().put("type", "image")
        assertEquals(MarketRule.F1_FORMAT, MarketIndexParser.parseEntry(mismatch).second?.rule)

        val tiny = validEntryJson()
        tiny.getJSONArray("files").getJSONObject(0).put("bytes", 1024L)
        assertEquals(MarketRule.F4_QUANT, MarketIndexParser.parseEntry(tiny).second?.rule)
    }

    @Test
    fun diffusionEntriesSkipTextArchitectureRules() {
        val image = JSONObject()
            .put("id", "test-image")
            .put("title", "Test Image")
            .put("family", "krea2")
            .put("architecture", "krea2")
            .put("type", "image")
            .put("format", "image")
            .put("params", "12B")
            .put("quant", "")
            .put("license", "apache-2.0")
            .put("files", JSONArray().put(JSONObject().put("path", "krea2_turbo_q4.gguf").put("bytes", 6_000_000_000L)))
            .put("source", JSONObject().put("hfRepo", "example/krea2"))
        val parsed = MarketIndexParser.parseEntry(image)
        assertNull(parsed.second)
        assertNotNull(parsed.first)
        assertEquals(setOf(com.mobiinfer.demo.RuntimeBackend.NPU_HEXAGON), parsed.first!!.backendHints)
    }

    private fun validEntryJson(): JSONObject = JSONObject()
        .put("id", "test-model")
        .put("title", "Test Model")
        .put("family", "qwen35")
        .put("architecture", "qwen35")
        .put("type", "text")
        .put("format", "gguf")
        .put("params", "4B")
        .put("quant", "Q4_K_M")
        .put("contextDefault", 8192)
        .put("contextMax", 32768)
        .put("license", "apache-2.0")
        .put(
            "files",
            JSONArray().put(
                JSONObject().put("path", "Test-Model-Q4_K_M.gguf").put("bytes", 2_600_000_000L)
            )
        )
        .put("source", JSONObject().put("hfRepo", "example/test-model"))

    private fun locateRepoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("Could not locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
