package com.mobiinfer.demo.market

/**
 * Merge rules for the three catalog layers: builtin synthesis, bundled asset
 * index, remote index, probe results.
 */
object MarketCatalogMerger {
    /**
     * Later layers override earlier ones by id. First-seen order is preserved so
     * bundled recommendations stay on top while refreshed entries update in place.
     *
     * Entries claiming a [MarketEntry.builtinModelId] are only ever produced by
     * [BuiltinMarketCatalog] (the bundled/remote JSON rows are dropped), so a
     * stale cached remote index cannot resurrect broken hand-written builtin
     * rows such as the old `krea2-turbo-q4` id.
     */
    fun merge(
        bundled: List<MarketEntry>,
        remote: List<MarketEntry> = emptyList(),
        probed: List<MarketEntry> = emptyList(),
    ): List<MarketEntry> {
        val order = LinkedHashMap<String, MarketEntry>()
        for (entry in bundled) order[entry.id] = entry
        for (entry in remote) if (entry.builtinModelId == null) order[entry.id] = entry
        for (entry in probed) if (entry.builtinModelId == null) order[entry.id] = entry
        return order.values.toList()
    }
}

/** Time and network policy for background market refreshes. */
object MarketCachePolicy {
    const val INDEX_TTL_MS = 24L * 60L * 60L * 1000L
    const val PROBE_TTL_MS = 24L * 60L * 60L * 1000L
    const val PROBE_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun shouldRefreshIndex(lastFetchMs: Long, nowMs: Long, force: Boolean = false): Boolean =
        force || lastFetchMs <= 0L || nowMs - lastFetchMs >= INDEX_TTL_MS

    fun shouldProbe(lastProbeMs: Long, nowMs: Long, force: Boolean = false): Boolean =
        force || lastProbeMs <= 0L || nowMs - lastProbeMs >= PROBE_INTERVAL_MS

    fun isStaleProbe(probedAtMs: Long, nowMs: Long): Boolean =
        probedAtMs <= 0L || nowMs - probedAtMs >= PROBE_TTL_MS

    /** Default policy: refresh only on unmetered networks unless forced by pull-to-refresh. */
    fun allowNetwork(unmetered: Boolean, wifiOnly: Boolean, force: Boolean): Boolean =
        force || !wifiOnly || unmetered
}
