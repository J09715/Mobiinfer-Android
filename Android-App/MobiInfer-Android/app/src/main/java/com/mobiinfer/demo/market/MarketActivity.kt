package com.mobiinfer.demo.market

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.mobiinfer.demo.AdaptiveColumnLayout
import com.mobiinfer.demo.DownloadNotificationPrompt
import com.mobiinfer.demo.HexagonArch
import com.mobiinfer.demo.LlamaEngine
import com.mobiinfer.demo.ModelDownloadController
import com.mobiinfer.demo.ModelDownloadService
import com.mobiinfer.demo.ModelInfo
import com.mobiinfer.demo.R
import com.mobiinfer.demo.RuntimeBackend
import com.mobiinfer.demo.runCatchingNonCancellation
import com.mobiinfer.demo.ScannedModelRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Model market: device-filtered, fit-ranked catalog with in-app download.
 *
 * All catalog logic lives in the pure [market] package; this activity only
 * wires the repository, the download runners and the views together.
 */
class MarketActivity : AppCompatActivity() {

    private enum class SizeBucket(val labelRes: Int) {
        SMALL(R.string.market_size_small),
        MEDIUM(R.string.market_size_medium),
        LARGE(R.string.market_size_large),
        HUGE(R.string.market_size_huge),
    }

    private enum class SortMode(val labelRes: Int) {
        RECOMMENDED(R.string.market_sort_recommended),
        SIZE(R.string.market_sort_size),
        DOWNLOADS(R.string.market_sort_downloads),
    }

    private lateinit var repo: MarketRepository
    private lateinit var adapter: MarketAdapter
    private lateinit var tvProfile: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnRefresh: MaterialButton
    private lateinit var layoutTypeFilters: LinearLayout
    private lateinit var layoutBackendFilters: LinearLayout
    private lateinit var layoutSizeFilters: LinearLayout
    private lateinit var recycler: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var etSearch: TextInputEditText
    private lateinit var btnSearch: MaterialButton
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var layoutSortFilters: LinearLayout
    private lateinit var headerMarketFilters: LinearLayout
    private lateinit var tvMarketFiltersLabel: TextView
    private lateinit var tvMarketFiltersArrow: TextView
    private var filtersExpanded: Boolean = false
    private var lastFilterSignature: Int = -1

    private val localeSync = com.mobiinfer.demo.LocaleSyncDelegate()

    private var marketState = MarketState()
    private var installedIds: Set<String> = emptySet()
    private var installedRefreshJob: Job? = null

    private var selectedType: MarketModelType? = null
    private var selectedBackend: RuntimeBackend? = null
    private var selectedSize: SizeBucket? = null
    private var sortMode: SortMode = SortMode.RECOMMENDED
    private var searchQuery: String = ""
    private var searchingRemote: Boolean = false

    private var pendingBuiltinDownload: Pair<String, RuntimeBackend>? = null

    private val downloadNotificationPrompt = DownloadNotificationPrompt(this) { proceed ->
        val pending = pendingBuiltinDownload
        pendingBuiltinDownload = null
        if (proceed && pending != null) {
            ModelDownloadService.start(this, pending.first, pending.second)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        localeSync.onCreate(this)
        setContentView(R.layout.activity_market)
        findViewById<AdaptiveColumnLayout>(R.id.market_root).maxWidthDp = 720
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val rootContent = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootContent) { view, insets ->
            val systemBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        repo = MarketRepository.get(this)
        bindViews()
        setupFilters()
        observeState()
        lifecycleScope.launch {
            repo.load()
            // Respects Wi-Fi-only + TTL policy; a failure keeps cached results.
            runCatchingNonCancellation { repo.refresh(force = false, includeProbe = true) }
                .onFailure { Log.w(TAG, "Initial market refresh failed", it) }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        localeSync.onConfigurationChanged(this)
    }

    override fun onResume() {
        super.onResume()
        if (localeSync.syncOnResume(this)) return
        if (::adapter.isInitialized) render()
    }

    private fun bindViews() {
        findViewById<Toolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        tvProfile = findViewById(R.id.tv_market_profile)
        tvStatus = findViewById(R.id.tv_market_status)
        btnRefresh = findViewById(R.id.btn_market_refresh)
        layoutTypeFilters = findViewById(R.id.layout_market_type_filters)
        layoutBackendFilters = findViewById(R.id.layout_market_backend_filters)
        layoutSizeFilters = findViewById(R.id.layout_market_size_filters)
        recycler = findViewById(R.id.recycler_market)
        tvEmpty = findViewById(R.id.tv_market_empty)
        etSearch = findViewById(R.id.et_market_search)
        btnSearch = findViewById(R.id.btn_market_search)
        swipeRefresh = findViewById(R.id.swipe_market_refresh)
        layoutSortFilters = findViewById(R.id.layout_market_sort_filters)
        headerMarketFilters = findViewById(R.id.header_market_filters)
        tvMarketFiltersLabel = findViewById(R.id.tv_market_filters_label)
        tvMarketFiltersArrow = findViewById(R.id.tv_market_filters_arrow)
        headerMarketFilters.setOnClickListener { toggleFilters() }

        adapter = MarketAdapter(onAction = ::onRowAction, onDetail = ::showDetail)
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        btnRefresh.setOnClickListener { refreshNow() }
        swipeRefresh.setColorSchemeResources(R.color.model_card_brand)
        swipeRefresh.setOnRefreshListener { refreshNow() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                triggerRemoteSearch()
                true
            } else {
                false
            }
        }
        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val query = s?.toString().orEmpty().trim()
                if (query != searchQuery) {
                    searchQuery = query
                    render()
                }
            }
        })
        btnSearch.setOnClickListener {
            hideKeyboard()
            triggerRemoteSearch()
        }
    }

    private fun toggleFilters() {
        filtersExpanded = !filtersExpanded
        findViewById<LinearLayout>(R.id.layout_market_filters).visibility =
            if (filtersExpanded) View.VISIBLE else View.GONE
        tvMarketFiltersArrow.text = if (filtersExpanded) "\u25BE" else "\u25B8"
    }

    private fun activeFilterCount(): Int = listOfNotNull(
        selectedType,
        selectedBackend,
        selectedSize,
    ).size + if (searchQuery.isNotBlank()) 1 else 0

    private fun renderFilterHeader() {
        if (!::tvMarketFiltersLabel.isInitialized) return
        val active = activeFilterCount()
        tvMarketFiltersLabel.text = if (active > 0) {
            getString(R.string.market_filters_active, active)
        } else {
            getString(R.string.market_filters)
        }
    }

    private fun refreshNow() {
        lifecycleScope.launch {
            runCatchingNonCancellation { repo.refresh(force = true, includeProbe = true) }
                .onFailure { Log.w(TAG, "Manual market refresh failed", it) }
        }
    }

    private fun hideKeyboard() {
        val manager = getSystemService(InputMethodManager::class.java) ?: return
        manager.hideSoftInputFromWindow(etSearch.windowToken, 0)
        etSearch.clearFocus()
    }

    private fun triggerRemoteSearch() {
        val query = searchQuery.trim()
        if (searchingRemote) return
        if (query.length < 2) {
            Toast.makeText(this, R.string.market_empty, Toast.LENGTH_SHORT).show()
            return
        }
        searchingRemote = true
        renderStatus()
        lifecycleScope.launch {
            val outcome = runCatchingNonCancellation { repo.searchRemote(query) }
                .getOrElse { MarketProbeOutcome(emptyList(), 0) }
            searchingRemote = false
            if (outcome.entries.isNotEmpty()) {
                // Make the confirmed results visible even when the current
                // backend / type / size filters would hide them.
                selectedBackend = null
                selectedType = null
                selectedSize = null
                setupFilters()
            }
            render()
            val message = if (outcome.entries.isNotEmpty()) {
                getString(R.string.market_search_found, outcome.entries.size)
            } else {
                getString(R.string.market_search_no_result, outcome.skipped.size)
            }
            Toast.makeText(this@MarketActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun setupFilters() {
        val typeOptions = listOf<Pair<MarketModelType?, String>>(null to getString(R.string.market_type_all)) +
            MarketModelType.entries.map { it to MarketTextFormatter.typeLabel(this, it) }
        buildChipRow(layoutTypeFilters, typeOptions, selectedType) { value ->
            selectedType = value
            syncChipSelection(layoutTypeFilters, value)
            render()
        }

        val backendOptions = listOf<Pair<RuntimeBackend?, String>>(null to getString(R.string.market_backend_all)) +
            listOf(RuntimeBackend.NPU_HEXAGON, RuntimeBackend.GPU_VULKAN, RuntimeBackend.CPU)
                .map { it to backendChipLabel(it) }
        buildChipRow(layoutBackendFilters, backendOptions, selectedBackend) { value ->
            selectedBackend = value
            if (value != null) {
                // A backend filter means "every model usable on that backend,
                // any type, any size": clear the orthogonal filters so nothing
                // NPU-capable gets hidden behind an earlier type/size pick.
                selectedType = null
                selectedSize = null
            }
            setupFilters()
            render()
        }

        val sizeOptions = listOf<Pair<SizeBucket?, String>>(null to getString(R.string.market_size_all)) +
            SizeBucket.entries.map { it to getString(it.labelRes) }
        buildChipRow(layoutSizeFilters, sizeOptions, selectedSize) { value ->
            selectedSize = value
            syncChipSelection(layoutSizeFilters, value)
            render()
        }

        val sortOptions = SortMode.entries.map { it to getString(it.labelRes) }
        buildChipRow(layoutSortFilters, sortOptions, sortMode) { value ->
            if (value != null) {
                sortMode = value
                syncChipSelection(layoutSortFilters, value)
                render()
            }
        }
    }

    /** Backend chips show how many listed models resolve to that backend. */
    private fun backendChipLabel(backend: RuntimeBackend): String {
        val count = marketState.evaluations.count { it.fit.backend == backend }
        return if (count > 0) "${backend.badge} ($count)" else backend.badge
    }

    private fun <T> buildChipRow(
        container: LinearLayout,
        options: List<Pair<T?, String>>,
        selected: T?,
        onSelected: (T?) -> Unit,
    ) {
        container.removeAllViews()
        for ((value, label) in options) {
            val chip = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                setBackgroundResource(R.drawable.bg_mode_chip)
                setTextColor(ContextCompat.getColorStateList(this@MarketActivity, R.color.mode_chip_text))
                isSelected = value == selected
                isClickable = true
                isFocusable = true
                tag = value
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(48),
                ).apply { marginEnd = dp(6) }
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener { onSelected(value) }
            }
            container.addView(chip)
        }
    }

    private fun syncChipSelection(container: LinearLayout, selected: Any?) {
        for (index in 0 until container.childCount) {
            val child = container.getChildAt(index)
            child.isSelected = child.tag == selected
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repo.state.collectLatest { state ->
                        marketState = state
                        // Backend chips embed per-backend counts; rebuild the
                        // filter rows only when the catalog actually changes.
                        val signature = state.evaluations.size
                        if (signature != lastFilterSignature) {
                            lastFilterSignature = signature
                            setupFilters()
                        }
                        render()
                        refreshInstalled()
                    }
                }
                launch {
                    MarketDownloadManager.states.collect {
                        render()
                        refreshInstalled()
                    }
                }
                launch {
                    ModelDownloadController.statuses.collect {
                        render()
                        refreshInstalled()
                    }
                }
            }
        }
    }

    private fun refreshInstalled() {
        val entries = marketState.evaluations.map { it.entry }
        if (entries.isEmpty()) return
        installedRefreshJob?.cancel()
        installedRefreshJob = lifecycleScope.launch {
            val ids = withContext(Dispatchers.IO) {
                entries.filter { !it.isBuiltin && MarketDownloader.canDownload(it) }
                    .filter { MarketDownloader.isInstalled(this@MarketActivity, it) }
                    .mapTo(LinkedHashSet()) { it.id }
            }
            if (ids != installedIds) {
                installedIds = ids
                render()
            }
        }
    }

    private fun render() {
        val state = marketState
        val profile = state.profile
        tvProfile.text = if (profile != null) {
            profileLine(profile)
        } else {
            getString(R.string.market_profile_line, "—", "—", "—", "—")
        }
        renderStatus()
        renderFilterHeader()
        btnRefresh.isEnabled = !state.refreshing
        if (swipeRefresh.isRefreshing != state.refreshing) {
            swipeRefresh.isRefreshing = state.refreshing
        }

        val rows = buildRows(state)
        adapter.submitList(rows)
        tvEmpty.isVisible = state.loaded && rows.isEmpty()
    }

    private fun renderStatus() {
        val state = marketState
        tvStatus.text = when {
            searchingRemote -> getString(R.string.market_searching)
            state.refreshing -> getString(R.string.market_status_refreshing)
            state.updatedAtMs > 0L -> getString(
                R.string.market_status_line,
                MarketTextFormatter.formatTime(state.updatedAtMs),
                state.probedCount,
            )
            else -> getString(R.string.market_status_bundled)
        }
    }

    private fun buildRows(state: MarketState): List<MarketRow> {
        val profile = state.profile
        val localEvaluations = if (profile != null) {
            LocalModelMarket.evaluate(profile, ScannedModelRegistry.models())
        } else {
            emptyList()
        }
        val localRows = localEvaluations
            .filter { matchesFilters(it) && matchesQuery(it.entry) }
            .map { toRow(it) }
        val marketRows = state.evaluations
            .filter { matchesFilters(it) && matchesQuery(it.entry) }
            .map { toRow(it) }
        val combined = localRows + marketRows
        return when (sortMode) {
            SortMode.RECOMMENDED -> combined
            SortMode.SIZE -> combined.sortedWith(
                compareBy<MarketRow> { it.entry.isLocalModel }.thenBy { it.entry.totalBytes }
            )
            SortMode.DOWNLOADS -> combined.sortedWith(
                compareBy<MarketRow> { it.entry.isLocalModel }
                    .thenByDescending { it.entry.hfDownloads ?: -1L }
            )
        }
    }

    private fun matchesFilters(evaluation: MarketEvaluation): Boolean {
        val entry = evaluation.entry
        if (selectedType != null && entry.type != selectedType) return false
        if (selectedBackend != null && evaluation.fit.backend != selectedBackend) return false
        if (selectedSize != null && bucketFor(entry.totalBytes) != selectedSize) return false
        return true
    }

    private fun matchesQuery(entry: MarketEntry): Boolean {
        if (searchQuery.isBlank()) return true
        val haystack = buildList {
            add(entry.title)
            add(entry.id)
            add(entry.family)
            add(entry.architecture)
            add(entry.quant)
            entry.source.hfRepo?.let(::add)
            entry.source.msRepo?.let(::add)
            entry.builtinModelId?.let(::add)
            entry.localModelId?.let(::add)
            addAll(entry.tags)
        }.joinToString(" ").lowercase()
            .replace('-', ' ').replace('_', ' ').replace('.', ' ')
        // Token match: "granite guardian 8b" must hit "granite-guardian-3b".
        val tokens = searchQuery.lowercase()
            .split(Regex("[\\s\\-_.]+"))
            .filter { it.length >= 2 }
        if (tokens.isEmpty()) return true
        return tokens.any { token -> haystack.contains(token) }
    }

    // Download-size buckets, unrelated to the device RAM tier table.
    private fun bucketFor(totalBytes: Long): SizeBucket = when {
        totalBytes < 4_000_000_000L -> SizeBucket.SMALL // ci-allow-ram-threshold
        totalBytes < 10_000_000_000L -> SizeBucket.MEDIUM // ci-allow-ram-threshold
        totalBytes < 20_000_000_000L -> SizeBucket.LARGE // ci-allow-ram-threshold
        else -> SizeBucket.HUGE
    }

    private fun toRow(evaluation: MarketEvaluation): MarketRow {
        val entry = evaluation.entry
        val fit = evaluation.fit
        val typeLabel = MarketTextFormatter.typeLabel(this, entry.type)
        val reasonText = MarketTextFormatter.reasonLine(this, fit)
        val installed = isInstalled(entry)
        val builtinId = entry.builtinModelId
        if (entry.isLocalModel) {
            return MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.INSTALLED,
                actionLabel = getString(R.string.market_action_installed),
                installed = true,
                reasonText = reasonText,
                typeLabel = "${getString(R.string.market_badge_local)} · $typeLabel",
            )
        }
        if (entry.isBuiltin && !builtinId.isNullOrBlank()) {
            val status = ModelDownloadController.statusFor(builtinId)
            return when {
                status is ModelDownloadController.Status.Running -> MarketRow(
                    entry = entry,
                    fit = fit,
                    action = MarketRowAction.CANCEL,
                    actionLabel = getString(R.string.market_action_cancel),
                    progress = status.fraction,
                    progressText = progressText(status.fraction, status.message),
                    reasonText = reasonText,
                    typeLabel = typeLabel,
                )
                status is ModelDownloadController.Status.Failed -> MarketRow(
                    entry = entry,
                    fit = fit,
                    action = MarketRowAction.RETRY,
                    actionLabel = getString(R.string.market_action_retry),
                    progressText = status.message.takeIf { it.isNotBlank() },
                    reasonText = reasonText,
                    typeLabel = typeLabel,
                )
                installed || status is ModelDownloadController.Status.Completed -> MarketRow(
                    entry = entry,
                    fit = fit,
                    action = MarketRowAction.INSTALLED,
                    actionLabel = getString(R.string.market_action_installed),
                    installed = true,
                    reasonText = reasonText,
                    typeLabel = typeLabel,
                )
                else -> MarketRow(
                    entry = entry,
                    fit = fit,
                    action = MarketRowAction.BUILTIN_DOWNLOAD,
                    actionLabel = getString(R.string.market_action_download),
                    reasonText = reasonText,
                    typeLabel = typeLabel,
                )
            }
        }

        val download = MarketDownloadManager.stateFor(entry.id)
        return when {
            download?.status == MarketDownloadManager.Status.RUNNING -> MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.CANCEL,
                actionLabel = getString(R.string.market_action_cancel),
                progress = download.fraction,
                progressText = progressText(download.fraction, download.message),
                reasonText = reasonText,
                typeLabel = typeLabel,
            )
            download?.status == MarketDownloadManager.Status.FAILED -> MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.RETRY,
                actionLabel = getString(R.string.market_action_retry),
                progress = download.fraction,
                progressText = download.error?.let { getString(R.string.market_download_failed, it) },
                reasonText = reasonText,
                typeLabel = typeLabel,
            )
            installed || download?.status == MarketDownloadManager.Status.COMPLETED -> MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.INSTALLED,
                actionLabel = getString(R.string.market_action_installed),
                installed = true,
                reasonText = reasonText,
                typeLabel = typeLabel,
            )
            MarketDownloader.canDownload(entry) -> MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.DOWNLOAD,
                actionLabel = getString(R.string.market_action_download),
                reasonText = reasonText,
                typeLabel = typeLabel,
            )
            else -> MarketRow(
                entry = entry,
                fit = fit,
                action = MarketRowAction.DETAIL_ONLY,
                actionLabel = "",
                reasonText = reasonText,
                typeLabel = typeLabel,
            )
        }
    }

    private fun progressText(fraction: Float, message: String): String {
        val percent = (fraction * 100f).toInt().coerceIn(0, 100)
        val label = getString(R.string.market_action_downloading, percent)
        val fileName = message.substringAfterLast('/').takeIf { it.isNotBlank() }
        return if (fileName != null) "$label · $fileName" else label
    }

    private fun isInstalled(entry: MarketEntry): Boolean {
        if (entry.isLocalModel) return true
        if (entry.isBuiltin) {
            val id = entry.builtinModelId ?: return false
            return RuntimeBackend.entries.any { backend ->
                ModelInfo.findModelFor(id, backend)?.isLocal == true
            }
        }
        return entry.id in installedIds
    }

    private fun onRowAction(row: MarketRow) {
        val entry = row.entry
        when (row.action) {
            MarketRowAction.DOWNLOAD, MarketRowAction.RETRY, MarketRowAction.BUILTIN_DOWNLOAD -> {
                if (entry.isBuiltin) {
                    val id = entry.builtinModelId ?: return
                    val backend = row.fit.backend ?: LlamaEngine.getActiveBackend()
                    pendingBuiltinDownload = id to backend
                    downloadNotificationPrompt.request()
                    return
                }
                if (!MarketDownloader.canDownload(entry)) {
                    Toast.makeText(this, R.string.market_not_downloadable, Toast.LENGTH_SHORT).show()
                    return
                }
                MarketDownloadManager.clear(entry.id)
                MarketDownloadManager.start(this, entry)
            }
            MarketRowAction.CANCEL -> {
                if (entry.isBuiltin) {
                    entry.builtinModelId?.let { ModelDownloadService.pause(this, it) }
                } else {
                    MarketDownloadManager.cancel(entry.id)
                }
            }
            MarketRowAction.INSTALLED -> {
                Toast.makeText(this, R.string.market_installed_hint, Toast.LENGTH_SHORT).show()
            }
            MarketRowAction.DETAIL_ONLY -> {
                if (!MarketDownloader.canDownload(entry)) {
                    Toast.makeText(this, R.string.market_not_downloadable, Toast.LENGTH_SHORT).show()
                }
                showDetail(row)
            }
        }
    }

    private fun showDetail(row: MarketRow) {
        val entry = row.entry
        val fit = row.fit
        val typeLabel = MarketTextFormatter.typeLabel(this, entry.type)
        val meta = getString(
            R.string.market_detail_meta,
            entry.architecture,
            MarketFormatting.params(entry.paramsBillion),
            entry.quant.ifBlank { "—" },
            typeLabel,
        )
        val size = getString(
            R.string.market_detail_size,
            MarketFormatting.bytes(entry.totalBytes),
            MarketFormatting.bytes(entry.residentBytes),
        )
        val contextText = getString(
            R.string.market_detail_context,
            MarketFormatting.contextTokens(fit.effectiveContext),
            MarketFormatting.contextTokens(entry.contextMax),
        )
        val license = getString(R.string.market_detail_license, entry.license.ifBlank { "—" })
        val sourceLabel = entry.source.hfRepo ?: entry.source.msRepo ?: entry.builtinModelId ?: "—"
        val source = getString(R.string.market_detail_source, sourceLabel)
        val fitText = getString(
            R.string.market_detail_fit,
            MarketTextFormatter.fitLabel(this, fit.level),
            MarketTextFormatter.reasonLine(this, fit),
        )
        val filesText = getString(
            R.string.market_detail_files,
            entry.files.joinToString("\n") { file ->
                "· ${file.path} · ${MarketFormatting.bytes(file.bytes)}"
            },
        )
        val message = buildString {
            append(meta).append("\n\n")
            append(size).append('\n')
            append(contextText).append('\n')
            append(license).append('\n')
            append(source).append("\n\n")
            append(fitText).append("\n\n")
            append(filesText)
            entry.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                append("\n\n").append(getString(R.string.market_detail_notes, notes))
            }
            if (entry.type == MarketModelType.TTS) {
                append("\n\n").append(getString(R.string.market_tts_hint))
            }
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.market_detail_title, entry.title))
            .setMessage(message)
            .setPositiveButton(R.string.market_detail_close, null)
        sourceUrl(entry)?.let { url ->
            builder.setNeutralButton(R.string.market_detail_open_source) { _, _ -> openUrl(url) }
        }
        if (row.installed && !entry.isBuiltin && !entry.isLocalModel) {
            builder.setNegativeButton(R.string.market_detail_delete) { _, _ -> confirmDelete(entry) }
        }
        builder.show()
    }

    private fun confirmDelete(entry: MarketEntry) {
        AlertDialog.Builder(this)
            .setTitle(R.string.market_detail_delete)
            .setMessage(getString(R.string.market_detail_delete_confirm, entry.title))
            .setPositiveButton(android.R.string.ok) { _, _ -> deleteEntry(entry) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteEntry(entry: MarketEntry) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatchingNonCancellation {
                    MarketDownloader.delete(this@MarketActivity, entry).also {
                        if (it) ScannedModelRegistry.refresh(this@MarketActivity)
                    }
                }.getOrDefault(false)
            }
            if (deleted) {
                installedIds = installedIds - entry.id
                MarketDownloadManager.clear(entry.id)
                Toast.makeText(this@MarketActivity, R.string.market_delete_done, Toast.LENGTH_SHORT).show()
            }
            render()
            refreshInstalled()
        }
    }

    private fun sourceUrl(entry: MarketEntry): String? {
        entry.source.hfRepo?.takeIf { it.isNotBlank() }?.let { return "https://huggingface.co/$it" }
        entry.source.msRepo?.takeIf { it.isNotBlank() }?.let { return "https://modelscope.cn/models/$it" }
        return null
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No browser for $url", e)
        }
    }

    private fun profileLine(profile: MarketDeviceProfile): String {
        val soc = HexagonArch.displayName(profile.socModel).ifBlank {
            profile.socModel.ifBlank { "—" }
        }
        val backends = buildList {
            profile.availableBackends.sortedBy { it.ordinal }.forEach { backend ->
                if (backend == RuntimeBackend.NPU_HEXAGON) {
                    val arch = profile.hexagonArch
                    add(if (arch != null) "${backend.badge} ${arch.skelTag}" else backend.badge)
                } else {
                    add(backend.badge)
                }
            }
        }.joinToString(" + ").ifBlank { RuntimeBackend.CPU.badge }
        return getString(
            R.string.market_profile_line,
            soc,
            backends,
            MarketFormatting.bytes(profile.ramBytes),
            MarketFormatting.bytes(profile.freeStorageBytes),
        )
    }

    companion object {
        private const val TAG = "MarketActivity"
    }
}
