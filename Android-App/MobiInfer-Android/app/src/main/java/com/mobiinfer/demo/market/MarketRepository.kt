package com.mobiinfer.demo.market

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.mobiinfer.demo.runCatchingNonCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class MarketState(
    val loaded: Boolean = false,
    val evaluations: List<MarketEvaluation> = emptyList(),
    val profile: MarketDeviceProfile? = null,
    val refreshing: Boolean = false,
    val updatedAtMs: Long = 0L,
    val probedCount: Int = 0,
    val error: String? = null,
    val rejections: List<MarketRejection> = emptyList(),
)

/**
 * Owns the three-layer market catalog (bundled asset -> remote Git index ->
 * background HF probe) plus its on-disk cache. All network access is
 * best-effort: any failure falls back to the cached/bundled entries so the
 * market page always opens with results.
 */
class MarketRepository private constructor(
    context: Context,
    private val http: MarketHttpTransport,
    private val prober: MarketProber,
    private val clock: () -> Long,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val metaPrefs by lazy {
        appContext.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)
    }
    private val _state = MutableStateFlow(MarketState())
    val state: StateFlow<MarketState> = _state.asStateFlow()

    val wifiOnly: Boolean
        get() = metaPrefs.getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(enabled: Boolean) {
        metaPrefs.edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()
    }

    /** Fire-and-forget refresh used at app start; never blocks the caller. */
    fun warmUpAsync() {
        scope.launch {
            runCatchingNonCancellation { refresh(force = false, includeProbe = true) }
                .onFailure { Log.w(TAG, "Market warm-up failed", it) }
        }
    }

    suspend fun load(): MarketState = lock.withLock {
        if (_state.value.loaded) {
            reevaluateLocked()
            return _state.value
        }
        val bundled = loadBundled()
        val cachedRemote = readCache(remoteIndexFile())
        val cachedProbed = readCache(probedFile())
        val profile = MarketDeviceProfileFactory.fromContext(appContext)
        val merged = MarketCatalogMerger.merge(bundled, cachedRemote, cachedProbed)
        val state = MarketState(
            loaded = true,
            evaluations = DeviceFitEvaluator.rank(profile, merged),
            profile = profile,
            updatedAtMs = metaPrefs.getLong(KEY_FETCHED_AT, 0L),
            probedCount = cachedProbed.size,
            rejections = MarketIndexParser.parse(readBundledJson()).rejections,
        )
        _state.value = state
        state
    }

    suspend fun refresh(force: Boolean = false, includeProbe: Boolean = true): MarketState = lock.withLock {
        if (_state.value.refreshing) return _state.value
        _state.update { it.copy(refreshing = true, error = null) }
        try {
            val now = clock()
            val bundled = loadBundled()
            var remote = readCache(remoteIndexFile())
            var probed = readCache(probedFile())
            var fetchedAt = metaPrefs.getLong(KEY_FETCHED_AT, 0L)
            val unmetered = isUnmeteredNetwork()
            val allowNet = MarketCachePolicy.allowNetwork(unmetered, wifiOnly, force)
            var error: String? = null

            if (allowNet && MarketCachePolicy.shouldRefreshIndex(fetchedAt, now, force)) {
                val etag = metaPrefs.getString(KEY_ETAG, null)?.takeIf { !force }
                val headers = if (etag != null) mapOf("If-None-Match" to etag) else emptyMap()
                val response = try {
                    http.request(REMOTE_INDEX_URL, headers)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Remote market index failed", e)
                    null
                }
                when {
                    response == null -> error = "network"
                    response.code == 304 -> fetchedAt = now
                    response.isSuccess -> {
                        val parsed = MarketIndexParser.parse(String(response.body, Charsets.UTF_8))
                        if (parsed.entries.isNotEmpty()) {
                            remote = parsed.entries
                            writeCache(remoteIndexFile(), remote, parsed.updatedAt ?: isoNow(now))
                            response.etag?.let { metaPrefs.edit().putString(KEY_ETAG, it).apply() }
                            if (parsed.rejections.isNotEmpty()) {
                                Log.i(TAG, "Remote index rejected ${parsed.rejections.size} entries")
                            }
                        }
                        fetchedAt = now
                    }
                    else -> error = "http_${response.code}"
                }
                if (error == null) metaPrefs.edit().putLong(KEY_FETCHED_AT, fetchedAt).apply()
            }

            val lastProbe = metaPrefs.getLong(KEY_LAST_PROBE, 0L)
            if (includeProbe && allowNet && MarketCachePolicy.shouldProbe(lastProbe, now, force)) {
                val known = MarketCatalogMerger.merge(bundled, remote, probed)
                val existingRepos = known.mapNotNull { it.source.hfRepo?.lowercase() }.toSet()
                val outcome = try {
                    prober.discover(existingRepos, isoNow(now))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Market probe failed", e)
                    null
                }
                if (outcome != null) {
                    val mergedProbed = (probed + outcome.entries)
                        .groupBy { it.id }
                        .map { it.value.last() }
                    probed = mergedProbed
                    writeCache(probedFile(), probed, isoNow(now))
                    metaPrefs.edit().putLong(KEY_LAST_PROBE, now).apply()
                    Log.i(
                        TAG,
                        "Market probe confirmed ${outcome.entries.size} models in ${outcome.requestsUsed} requests",
                    )
                }
            }

            val profile = MarketDeviceProfileFactory.fromContext(appContext)
            val merged = MarketCatalogMerger.merge(bundled, remote, probed)
            val state = MarketState(
                loaded = true,
                evaluations = DeviceFitEvaluator.rank(profile, merged),
                profile = profile,
                refreshing = false,
                updatedAtMs = fetchedAt,
                probedCount = probed.size,
                error = error,
                rejections = MarketIndexParser.parse(readBundledJson()).rejections,
            )
            _state.value = state
            return state
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Market refresh failed", e)
            _state.update { it.copy(refreshing = false, error = "internal") }
            return _state.value
        } finally {
            if (_state.value.refreshing) _state.update { it.copy(refreshing = false) }
        }
    }

    /**
     * User-initiated HuggingFace search. Confirmed entries are merged into the
     * probed cache and re-ranked immediately; rejected repositories come back
     * in [MarketProbeOutcome.skipped] so the UI can explain why they are absent.
     */
    suspend fun searchRemote(query: String): MarketProbeOutcome = lock.withLock {
        val now = clock()
        val outcome = try {
            prober.search(query, isoNow(now))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Market search failed", e)
            return MarketProbeOutcome(emptyList(), 0)
        }
        if (outcome.entries.isNotEmpty()) {
            val probed = readCache(probedFile())
            val merged = (probed + outcome.entries)
                .groupBy { it.id }
                .map { it.value.last() }
            writeCache(probedFile(), merged, isoNow(now))
            metaPrefs.edit().putLong(KEY_LAST_PROBE, now).apply()
            reevaluateLocked()
        }
        outcome
    }

    /** Re-runs fit evaluation with a fresh device profile (backend probe may have finished). */
    suspend fun reevaluate(): MarketState = lock.withLock {
        reevaluateLocked()
        _state.value
    }

    private fun reevaluateLocked() {
        val bundled = loadBundled()
        val remote = readCache(remoteIndexFile())
        val probed = readCache(probedFile())
        val profile = MarketDeviceProfileFactory.fromContext(appContext)
        val merged = MarketCatalogMerger.merge(bundled, remote, probed)
        _state.update {
            it.copy(
                loaded = true,
                profile = profile,
                evaluations = DeviceFitEvaluator.rank(profile, merged),
                probedCount = probed.size,
            )
        }
    }

    /** Bundled layer = built-in catalog synthesis + third-party asset index. */
    private fun loadBundled(): List<MarketEntry> =
        BuiltinMarketCatalog.entries() + MarketIndexParser.parse(readBundledJson()).entries

    private fun readBundledJson(): String = runCatching {
        appContext.assets.open(BUNDLED_INDEX_ASSET).bufferedReader().use { it.readText() }
    }.getOrElse {
        Log.w(TAG, "Bundled market index missing", it)
        """{"schema":1,"models":[]}"""
    }

    private fun readCache(file: File): List<MarketEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            MarketIndexParser.parse(file.readText()).entries
        }.getOrElse {
            Log.w(TAG, "Ignoring unreadable market cache ${file.name}", it)
            emptyList()
        }
    }

    private fun writeCache(file: File, entries: List<MarketEntry>, updatedAt: String) {
        runCatching {
            val dir = file.parentFile ?: return@runCatching
            if (!dir.isDirectory && !dir.mkdirs()) return@runCatching
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(MarketIndexParser.encode(entries, updatedAt))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "Could not write market cache ${file.name}", it) }
    }

    private fun cacheDir(): File = File(appContext.filesDir, "market")
    private fun remoteIndexFile(): File = File(cacheDir(), "remote_index.json")
    private fun probedFile(): File = File(cacheDir(), "probed_models.json")

    private fun isUnmeteredNetwork(): Boolean {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    companion object {
        private const val TAG = "MarketRepository"
        const val REMOTE_INDEX_URL =
            "https://raw.githubusercontent.com/J09715/Mobiinfer-Android/main/market/index.json"
        const val BUNDLED_INDEX_ASSET = "market/index.json"
        private const val PREFS_META = "market_meta"
        private const val KEY_ETAG = "etag"
        private const val KEY_FETCHED_AT = "fetched_at"
        private const val KEY_LAST_PROBE = "last_probe_at"
        private const val KEY_WIFI_ONLY = "wifi_only"

        @Volatile
        private var instance: MarketRepository? = null

        fun get(context: Context): MarketRepository =
            instance ?: synchronized(this) {
                instance ?: MarketRepository(
                    context = context.applicationContext,
                    http = UrlConnectionMarketHttp(),
                    prober = MarketProber(UrlConnectionMarketHttp()),
                    clock = { System.currentTimeMillis() },
                ).also { instance = it }
            }

        /** Test seam: build an isolated repository with injected transport and clock. */
        internal fun createForTesting(
            context: Context,
            http: MarketHttpTransport,
            prober: MarketProber,
            clock: () -> Long,
        ): MarketRepository = MarketRepository(context, http, prober, clock)

        fun isoNow(ms: Long): String {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date(ms))
        }
    }
}
