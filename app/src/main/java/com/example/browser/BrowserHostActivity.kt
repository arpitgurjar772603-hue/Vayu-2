package com.example.browser

import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.VayuApplication
import com.example.core.AgentSettings
import com.example.ui.theme.VayuTheme
import kotlinx.coroutines.launch

/**
 * Full-screen host for Vayu's shared [AgentBrowser] WebView session.
 * Closing or hiding keeps the page, scroll position, and history completely intact in hidden mode.
 */
class BrowserHostActivity : ComponentActivity() {

    private var webContainer: FrameLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as VayuApplication
        val browser = app.agentBrowser

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (browser.state.value.canGoBack) {
                    kotlinx.coroutines.MainScope().launch { browser.back() }
                } else {
                    finish()
                }
            }
        })

        setContent {
            val settings by app.settingsRepository.settingsFlow.collectAsState(initial = AgentSettings())
            val bState by browser.state.collectAsState()
            val scope = rememberCoroutineScope()
            var addressText by remember(bState.currentUrl) { mutableStateOf(bState.currentUrl) }

            VayuTheme(themeMode = settings.themeMode, accentOption = settings.accentOption) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                ) {
                    Column(Modifier.fillMaxSize()) {
                        // Address & control toolbar
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            OutlinedTextField(
                                value = addressText,
                                onValueChange = { addressText = it },
                                singleLine = true,
                                placeholder = { Text("Search or URL...") },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(onGo = {
                                    val q = addressText.trim()
                                    if (q.isNotBlank()) {
                                        scope.launch {
                                            val url = BrowserUrlValidator.normalizeUserUrl(q)
                                            if (url != null) browser.navigate(url) else browser.search(q)
                                        }
                                    }
                                }),
                                modifier = Modifier.weight(1f).testTag("browser_address_bar")
                            )
                            IconButton(
                                onClick = { scope.launch { browser.reload() } },
                                modifier = Modifier.testTag("browser_reload_btn")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Reload")
                            }
                            IconButton(
                                onClick = { browser.show(useOverlay = true); finish() },
                                modifier = Modifier.testTag("browser_float_btn")
                            ) {
                                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = "Float overlay")
                            }
                            IconButton(
                                onClick = { finish() },
                                modifier = Modifier.testTag("browser_hide_btn")
                            ) {
                                Icon(Icons.Rounded.VisibilityOff, contentDescription = "Hide (keep session)")
                            }
                        }

                        // Loading bar
                        if (bState.isLoading && bState.progress in 1..99) {
                            LinearProgressIndicator(
                                progress = { bState.progress / 100f },
                                modifier = Modifier.fillMaxWidth().height(3.dp)
                            )
                        }

                        // Tabs strip (up to 3 tabs) + back/forward
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(
                                onClick = { scope.launch { browser.back() } },
                                enabled = bState.canGoBack,
                                modifier = Modifier.testTag("browser_back_btn")
                            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
                            IconButton(
                                onClick = { scope.launch { browser.forward() } },
                                enabled = bState.canGoForward,
                                modifier = Modifier.testTag("browser_forward_btn")
                            ) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward") }

                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                bState.tabs.forEach { tab ->
                                    FilterChip(
                                        selected = tab.index == bState.activeTabIndex,
                                        onClick = { scope.launch { browser.switchTab(tab.index) } },
                                        label = {
                                            Text(
                                                tab.title.take(10),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        trailingIcon = if (bState.tabs.size > 1) {
                                            {
                                                Icon(
                                                    Icons.Rounded.Close,
                                                    contentDescription = "Close tab",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        } else null
                                    )
                                }
                            }
                            if (bState.tabs.size < AgentBrowser.MAX_TABS) {
                                IconButton(
                                    onClick = { scope.launch { browser.newTab() } },
                                    modifier = Modifier.testTag("browser_new_tab_btn")
                                ) { Icon(Icons.Rounded.Add, contentDescription = "New tab") }
                            }
                        }

                        // Shared WebView container (attached without reload!)
                        AndroidView(
                            factory = { ctx ->
                                FrameLayout(ctx).apply {
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        Gravity.FILL
                                    )
                                    webContainer = this
                                    browser.attachHostActivity(this@BrowserHostActivity, this)
                                }
                            },
                            update = { container ->
                                webContainer = container
                            },
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        val app = application as VayuApplication
        webContainer?.let { app.agentBrowser.detachHostActivity(this, it) }
        webContainer = null
        super.onDestroy()
    }
}
