package com.mobiinfer.demo.market

/**
 * Architecture names understood by the bundled llama.cpp build.
 *
 * Mirrors the `LLM_ARCH_NAMES` table in `src/llama-arch.cpp`; a unit test
 * (`MarketArchitecturesTest`) fails when the two drift apart.
 */
object MarketArchitectures {
    /** Generative architectures that the engine can actually run for chat/completion. */
    val SUPPORTED: Set<String> = setOf(
        "llama", "llama4", "deci", "falcon", "grok", "gpt2", "gptj", "gptneox", "mpt",
        "baichuan", "starcoder", "refact", "bloom", "stablelm", "qwen", "qwen2", "qwen2moe",
        "qwen2vl", "qwen3", "qwen3moe", "qwen3next", "qwen3vl", "qwen3vlmoe", "qwen35",
        "qwen35moe", "qwen4exp", "phi2", "phi3", "phimoe", "plamo", "plamo2", "plamo3",
        "codeshell", "orion", "internlm2", "minicpm", "minicpm3", "minicpm4", "minicpm5_moe",
        "gemma", "gemma2", "gemma3", "gemma3n", "gemma4", "starcoder2", "mamba", "mamba2",
        "jamba", "falcon-h1", "xverse", "command-r", "cohere2", "dbrx", "olmo", "olmo2",
        "olmoe", "openelm", "arctic", "deepseek", "deepseek2", "deepseek32", "chatglm",
        "glm4", "glm4moe", "glm-dsa", "bitnet", "t5", "jais", "jais2", "nemotron",
        "nemotron_h", "nemotron_h_moe", "exaone", "exaone4", "exaone-moe", "rwkv6",
        "rwkv6qwen2", "rwkv7", "arwkv7", "granite", "granitemoe", "granitehybrid",
        "chameleon", "plm", "bailingmoe", "bailingmoe2", "dots1", "arcee", "afmoe",
        "ernie4_5", "ernie4_5-moe", "hunyuan-moe", "hunyuan-dense", "hunyuan_vl",
        "smollm3", "gpt-oss", "lfm2", "lfm2moe", "dream", "smallthinker", "llada",
        "llada-moe", "seed_oss", "grovemoe", "apertus", "minimax-m2", "cogvlm", "rnd1",
        "mistral3", "mistral4", "mimo2", "step35", "maincoder", "kimi-linear", "talkie",
    )

    /**
     * Architectures the engine loads for non-generative tasks (embedding,
     * reranking, OCR, audio codecs) or as draft-only helper models. The market
     * only lists generative chat models, so these are rejected by rule F6.
     */
    val NON_GENERATIVE: Set<String> = setOf(
        "clip", "bert", "modern-bert", "nomic-bert", "nomic-bert-moe", "neo-bert",
        "jina-bert-v2", "jina-bert-v3", "eurobert", "gemma-embedding", "llama-embed",
        "pangu-embedded", "paddleocr", "deepseek2-ocr", "wavtokenizer-dec", "t5encoder",
        "dflash", "dspine",
    )

    fun isSupported(architecture: String): Boolean {
        val arch = architecture.trim().lowercase()
        return arch in SUPPORTED || arch in NON_GENERATIVE
    }

    fun isGenerative(architecture: String): Boolean {
        val arch = architecture.trim().lowercase()
        return arch in SUPPORTED && arch !in NON_GENERATIVE
    }
}
