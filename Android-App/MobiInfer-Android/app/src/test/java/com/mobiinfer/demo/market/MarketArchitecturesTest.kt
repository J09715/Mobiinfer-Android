package com.mobiinfer.demo.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MarketArchitecturesTest {

    @Test
    fun supportedAndNonGenerativeMatchEngineArchTable() {
        val cpp = locateRepoFile("src/llama-arch.cpp").readText()
        val block = Regex("LLM_ARCH_NAMES\\s*=\\s*\\{(.*?)\\n\\};", RegexOption.DOT_MATCHES_ALL)
            .find(cpp)?.groupValues?.get(1)
            ?: error("LLM_ARCH_NAMES table not found in src/llama-arch.cpp")
        val engineNames = Regex("\"([a-z0-9_-]+)\"")
            .findAll(block)
            .map { it.groupValues[1] }
            .toSet()
        val declared = MarketArchitectures.SUPPORTED + MarketArchitectures.NON_GENERATIVE
        assertEquals("Market architecture list drifted from src/llama-arch.cpp", engineNames, declared)
        assertTrue(MarketArchitectures.SUPPORTED.intersect(MarketArchitectures.NON_GENERATIVE).isEmpty())
    }

    @Test
    fun nonGenerativeArchitecturesAreNotOffered() {
        assertTrue(MarketArchitectures.isSupported("bert"))
        assertTrue(!MarketArchitectures.isGenerative("bert"))
        assertTrue(MarketArchitectures.isGenerative("qwen35moe"))
        assertTrue(!MarketArchitectures.isSupported("not-a-real-arch"))
    }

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
