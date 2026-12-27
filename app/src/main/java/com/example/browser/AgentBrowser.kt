package com.example.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.core.SafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import kotlin.coroutines.resume

data class BrowserTabInfo(
    val index: Int,
    val title: String,
    val url: String
)

data class BrowserUiState(
    val isBrowsing: Boolean = false,
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val currentUrl: String = "",
    val currentTitle: String = "",
    val activeTabIndex: Int = 0,
    val tabs: List<BrowserTabInfo> = emptyList(),
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val desktopMode: Boolean = false,
    val lastStatus: String = ""
)

/**
 * Owns the single in-app agent WebView session (up to 3 tabs).
 * Default mode is HIDDEN so the agent researches off-screen while other apps stay in front.
 * Showing in BrowserHostActivity or BrowserOverlay re-parents the EXACT same WebView instance
 * so page, scroll position, DOM state, and history never reload.
 */
class AgentBrowser(
    private val appContext: Context,
    private val clearOnExitProvider: () -> Boolean = { false },
    private val desktopModeProvider: () -> Boolean = { false },
    private val allowGeolocationProvider: () -> Boolean = { false }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabs = mutableListOf<TabSlot>()
    private var activeIndex = 0
    private var desktopMode = false
    private var attachedContainer: ViewGroup? = null
    private var overlayRef: BrowserOverlay? = null
    private var activeHostActivity: BrowserHostActivity? = null

    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private class TabSlot(
        val webView: WebView,
        var title: String = "New Tab",
        var url: String = "",
        var loading: Boolean = false,
        var progress: Int = 0,
        var pageFinishedDeferred: CompletableDeferred<Boolean>? = null
    )

    companion object {
        const val MAX_TABS = 3
        private const val NAV_TIMEOUT_MS = 20_000L
        private const val MOBILE_UA_SUFFIX = ""
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        block()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTabLocked(): TabSlot {
        val wv = WebView(appContext.applicationContext).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            // Keep off-screen layout sized reasonably for screenshots and scroll queries
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 1080, 1920)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setGeolocationEnabled(allowGeolocationProvider())
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                if (desktopMode) {
                    userAgentString = DESKTOP_UA
                }
            }
            val webViewRef = this
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webViewRef, false)
            }
        }
        val slot = TabSlot(wv)
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString().orEmpty()
                return !BrowserUrlValidator.isAllowedHttpUrl(target)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return !BrowserUrlValidator.isAllowedHttpUrl(url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                slot.loading = true
                slot.url = url.orEmpty()
                slot.progress = 10
                pushState()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                slot.loading = false
                slot.url = url.orEmpty()
                slot.title = view?.title.orEmpty().ifBlank { slot.url.ifBlank { "Page" } }
                slot.progress = 100
                slot.pageFinishedDeferred?.let { d ->
                    if (!d.isCompleted) d.complete(true)
                }
                pushState()
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                slot.progress = newProgress
                pushState()
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    slot.title = title
                    pushState()
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                callback?.invoke(origin, allowGeolocationProvider(), false)
            }
        }
        return slot
    }

    private fun ensureActiveTabLocked(): TabSlot {
        if (tabs.isEmpty()) {
            desktopMode = desktopModeProvider()
            tabs.add(createTabLocked())
            activeIndex = 0
        }
        activeIndex = activeIndex.coerceIn(0, tabs.lastIndex)
        return tabs[activeIndex]
    }

    private fun pushState(statusNote: String? = null) {
        val active = tabs.getOrNull(activeIndex)
        val tabInfos = tabs.mapIndexed { idx, slot ->
            BrowserTabInfo(idx, slot.title.ifBlank { "Tab ${idx + 1}" }, slot.url)
        }
        _state.update { prev ->
            prev.copy(
                isBrowsing = tabs.isNotEmpty() && (active?.loading == true || active?.url?.isNotBlank() == true),
                isLoading = active?.loading ?: false,
                progress = active?.progress ?: 0,
                currentUrl = active?.url.orEmpty(),
                currentTitle = active?.title.orEmpty(),
                activeTabIndex = activeIndex,
                tabs = tabInfos,
                canGoBack = runCatching { active?.webView?.canGoBack() == true }.getOrDefault(false),
                canGoForward = runCatching { active?.webView?.canGoForward() == true }.getOrDefault(false),
                desktopMode = desktopMode,
                lastStatus = statusNote ?: prev.lastStatus
            )
        }
    }

    suspend fun navigate(rawUrl: String, timeoutMs: Long = NAV_TIMEOUT_MS): Result<BrowserPageSnapshot> = onMain {
        val normalized = BrowserUrlValidator.normalizeUserUrl(rawUrl)
            ?: return@onMain Result.failure(IllegalArgumentException("Blocked or invalid URL (only http/https allowed)"))
        val slot = ensureActiveTabLocked()
        val deferred = CompletableDeferred<Boolean>()
        slot.pageFinishedDeferred = deferred
        slot.loading = true
        slot.url = normalized
        pushState("Loading $normalized")
        slot.webView.loadUrl(normalized)
        withTimeoutOrNull(timeoutMs) { deferred.await() }
        slot.loading = false
        pushState("Loaded ${slot.title.ifBlank { normalized }}")
        val snap = readPageInternal(slot, 4500)
        Result.success(snap)
    }

    suspend fun search(query: String): List<BrowserSearchResult> = onMain {
        val clean = query.trim()
        if (clean.isBlank()) return@onMain emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val searchUrl = "https://html.duckduckgo.com/html/?q=$encoded"
        val slot = ensureActiveTabLocked()
        val deferred = CompletableDeferred<Boolean>()
        slot.pageFinishedDeferred = deferred
        slot.loading = true
        slot.url = searchUrl
        pushState("Searching: $clean")
        slot.webView.loadUrl(searchUrl)
        withTimeoutOrNull(NAV_TIMEOUT_MS) { deferred.await() }
        slot.loading = false
        val raw = evalJs(slot.webView, PageExtractor.searchResultsScript())
        val parsed = PageExtractor.parseSearchResults(raw)
        pushState("Found ${parsed.size} results")
        parsed
    }

    suspend fun readPage(maxChars: Int = 6000): BrowserPageSnapshot = onMain {
        val slot = ensureActiveTabLocked()
        readPageInternal(slot, maxChars.coerceIn(500, 20000))
    }

    private suspend fun readPageInternal(slot: TabSlot, maxChars: Int): BrowserPageSnapshot {
        val raw = evalJs(slot.webView, PageExtractor.readPageScript(maxChars))
        return PageExtractor.parsePageSnapshot(raw)
    }

    suspend fun findText(text: String): String = onMain {
        if (text.isBlank()) return@onMain "NOT_FOUND"
        val slot = ensureActiveTabLocked()
        val raw = evalJs(slot.webView, PageExtractor.findTextScript(text))
        PageExtractor.unwrapJsJsonString(raw) ?: "NOT_FOUND"
    }

    suspend fun click(selectorOrText: String): String = onMain {
        if (selectorOrText.isBlank()) return@onMain "INVALID"
        val slot = ensureActiveTabLocked()
        val raw = evalJs(slot.webView, PageExtractor.clickScript(selectorOrText))
        PageExtractor.unwrapJsJsonString(raw) ?: "NOT_FOUND"
    }

    suspend fun type(selectorOrText: String, value: String): String = onMain {
        if (SafetyPolicy.looksLikeCardNumber(value) || SafetyPolicy.containsSensitiveOtpOrSecret(value)) {
            return@onMain "BLOCKED_SENSITIVE_VALUE"
        }
        val slot = ensureActiveTabLocked()
        val raw = evalJs(slot.webView, PageExtractor.typeScript(selectorOrText, value))
        PageExtractor.unwrapJsJsonString(raw) ?: "NOT_FOUND"
    }

    suspend fun submitForm(): String = onMain {
        val slot = ensureActiveTabLocked()
        val raw = evalJs(slot.webView, PageExtractor.submitFormScript())
        PageExtractor.unwrapJsJsonString(raw) ?: "NO_FORM"
    }

    suspend fun scroll(direction: String = "down", amountPx: Int = 700): String = onMain {
        val slot = ensureActiveTabLocked()
        val raw = evalJs(slot.webView, PageExtractor.scrollScript(direction, amountPx.coerceIn(100, 4000)))
        PageExtractor.unwrapJsJsonString(raw) ?: "SCROLLED"
    }

    suspend fun screenshot(): Bitmap? = onMain {
        val slot = ensureActiveTabLocked()
        val wv = slot.webView
        val w = wv.width.takeIf { it > 0 } ?: 1080
        val h = wv.height.takeIf { it > 0 } ?: 1920
        runCatching {
            if (wv.width <= 0 || wv.height <= 0) {
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
                )
                wv.layout(0, 0, w, h)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            wv.draw(canvas)
            bmp
        }.getOrNull()
    }

    suspend fun back(): Boolean = onMain {
        val slot = ensureActiveTabLocked()
        if (slot.webView.canGoBack()) {
            slot.webView.goBack()
            pushState()
            true
        } else false
    }

    suspend fun forward(): Boolean = onMain {
        val slot = ensureActiveTabLocked()
        if (slot.webView.canGoForward()) {
            slot.webView.goForward()
            pushState()
            true
        } else false
    }

    suspend fun reload() = onMain {
        val slot = ensureActiveTabLocked()
        slot.webView.reload()
    }

    suspend fun newTab(url: String? = null): Int = onMain {
        if (tabs.size >= MAX_TABS) {
            activeIndex = tabs.lastIndex
            if (!url.isNullOrBlank()) navigate(url)
            return@onMain activeIndex
        }
        val prevContainer = attachedContainer
        val newSlot = createTabLocked()
        tabs.add(newSlot)
        activeIndex = tabs.lastIndex
        if (prevContainer != null) {
            attachToContainer(prevContainer)
        }
        pushState("Tab ${activeIndex + 1} opened")
        if (!url.isNullOrBlank()) navigate(url)
        activeIndex
    }

    suspend fun switchTab(index: Int): Boolean = onMain {
        if (index !in tabs.indices) return@onMain false
        activeIndex = index
        attachedContainer?.let { attachToContainer(it) }
        pushState("Switched to tab ${index + 1}")
        true
    }

    suspend fun closeTab(index: Int = activeIndex): Boolean = onMain {
        if (index !in tabs.indices) return@onMain false
        val removed = tabs.removeAt(index)
        (removed.webView.parent as? ViewGroup)?.removeView(removed.webView)
        runCatching { removed.webView.destroy() }
        if (tabs.isEmpty()) {
            activeIndex = 0
            if (clearOnExitProvider()) clearPrivacyData()
            _state.update { it.copy(isBrowsing = false, isVisible = false, tabs = emptyList(), currentUrl = "", currentTitle = "") }
        } else {
            activeIndex = activeIndex.coerceIn(0, tabs.lastIndex)
            attachedContainer?.let { attachToContainer(it) }
            pushState()
        }
        true
    }

    fun setDesktopMode(enabled: Boolean) {
        mainHandler.post {
            desktopMode = enabled
            tabs.forEach { slot ->
                slot.webView.settings.userAgentString = if (enabled) DESKTOP_UA else null
                slot.webView.settings.useWideViewPort = true
            }
            pushState()
        }
    }

    fun clearPrivacyData() {
        mainHandler.post {
            tabs.forEach { slot ->
                runCatching {
                    slot.webView.clearCache(true)
                    slot.webView.clearHistory()
                }
            }
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
        }
    }

    /**
     * Shows the active WebView session without reloading.
     * Supports full-screen [BrowserHostActivity] or floating [BrowserOverlay].
     */
    fun show(useOverlay: Boolean = false) {
        mainHandler.post {
            ensureActiveTabLocked()
            if (useOverlay) {
                if (overlayRef == null) {
                    overlayRef = BrowserOverlay(appContext, this)
                }
                overlayRef?.show()
            } else {
                overlayRef?.hide(keepSession = true)
                val intent = Intent(appContext, BrowserHostActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appContext.startActivity(intent) }
            }
            _state.update { it.copy(isVisible = true) }
        }
    }

    /**
     * Returns browser to HIDDEN mode while keeping page, scroll, and history completely intact.
     */
    fun hide() {
        mainHandler.post {
            overlayRef?.hide(keepSession = true)
            activeHostActivity?.finish()
            activeHostActivity = null
            _state.update { it.copy(isVisible = false) }
            if (clearOnExitProvider() && tabs.isEmpty()) {
                clearPrivacyData()
            }
        }
    }

    internal fun attachHostActivity(activity: BrowserHostActivity, container: ViewGroup) {
        activeHostActivity = activity
        overlayRef?.hide(keepSession = true)
        attachToContainer(container)
        _state.update { it.copy(isVisible = true) }
    }

    internal fun detachHostActivity(activity: BrowserHostActivity, container: ViewGroup) {
        if (activeHostActivity === activity) activeHostActivity = null
        detachFromContainer(container)
        _state.update { it.copy(isVisible = overlayRef?.isShowing == true) }
    }

    internal fun attachToContainer(container: ViewGroup) {
        val slot = ensureActiveTabLocked()
        val wv = slot.webView
        // Detach from any previous parent without reloading or destroying!
        (wv.parent as? ViewGroup)?.removeView(wv)
        // Remove any other tab's WebView sitting inside this container
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i) is WebView) {
                container.removeViewAt(i)
            }
        }
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        container.addView(wv)
        attachedContainer = container
        pushState()
    }

    internal fun detachFromContainer(container: ViewGroup) {
        if (attachedContainer === container) attachedContainer = null
        for (i in container.childCount - 1 downTo 0) {
            if (container.getChildAt(i) is WebView) {
                container.removeViewAt(i)
            }
        }
    }

    private suspend fun evalJs(wv: WebView, script: String): String? =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(script) { res ->
                if (cont.isActive) cont.resume(res)
            }
        }

    fun getDisplayVersionLabel(): String = if (Build.VERSION.SDK_INT >= 26) "WebView" else "Browser"
}
