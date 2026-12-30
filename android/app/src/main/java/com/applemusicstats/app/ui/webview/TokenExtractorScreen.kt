package com.applemusicstats.app.ui.webview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.Keep
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.model.UpdateConfigRequest
import com.applemusicstats.app.ui.theme.AppIcons
import com.applemusicstats.app.ui.theme.SuccessGreen
import com.applemusicstats.app.util.Formatters
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val APPLE_MUSIC_URL = "https://music.apple.com"
private const val FALLBACK_CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.200 Mobile Safari/537.36"

private val TOKEN_CAPTURE_JS = """
(function() {
  if (window.__amStatsTokenHookInstalled) return;
  window.__amStatsTokenHookInstalled = true;

  function emit(devToken, userToken) {
    try {
      if (window.AndroidTokenBridge && (devToken || userToken)) {
        window.AndroidTokenBridge.onTokens(devToken || '', userToken || '');
      }
    } catch (e) {}
  }

  function cleanBearer(val) {
    if (!val || typeof val !== 'string') return '';
    return val.replace(/^Bearer\s+/i, '').trim();
  }

  function inspectHeaders(headers) {
    if (!headers) return;
    var dev = '';
    var user = '';
    try {
      if (typeof Headers !== 'undefined' && headers instanceof Headers) {
        headers.forEach(function(value, key) {
          var k = String(key).toLowerCase();
          if (k === 'authorization') dev = cleanBearer(value);
          if (k === 'media-user-token') user = String(value).trim();
        });
      } else if (Array.isArray(headers)) {
        for (var i = 0; i < headers.length; i++) {
          var pair = headers[i];
          if (!pair || pair.length < 2) continue;
          var k = String(pair[0]).toLowerCase();
          if (k === 'authorization') dev = cleanBearer(pair[1]);
          if (k === 'media-user-token') user = String(pair[1]).trim();
        }
      } else if (typeof headers === 'object') {
        Object.keys(headers).forEach(function(key) {
          var k = String(key).toLowerCase();
          if (k === 'authorization') dev = cleanBearer(headers[key]);
          if (k === 'media-user-token') user = String(headers[key]).trim();
        });
      }
    } catch (e) {}
    if (dev || user) emit(dev, user);
  }

  // 1. Hook window.fetch
  if (typeof window.fetch === 'function') {
    var origFetch = window.fetch;
    window.fetch = function(input, init) {
      try {
        if (init && init.headers) inspectHeaders(init.headers);
        if (typeof Request !== 'undefined' && input instanceof Request && input.headers) {
          inspectHeaders(input.headers);
        }
      } catch (e) {}
      return origFetch.apply(this, arguments);
    };
  }

  // 2. Hook XMLHttpRequest.prototype.setRequestHeader
  if (typeof XMLHttpRequest !== 'undefined' && XMLHttpRequest.prototype) {
    var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
    XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
      try {
        var k = String(name || '').toLowerCase();
        if (k === 'authorization') {
          emit(cleanBearer(value), '');
        } else if (k === 'media-user-token') {
          emit('', String(value || '').trim());
        }
      } catch (e) {}
      return origSetHeader.apply(this, arguments);
    };
  }

  // 3. Passive MusicKit check (if Apple Music Web exposes MusicKit instance)
  function checkMusicKit() {
    try {
      if (window.MusicKit && typeof window.MusicKit.getInstance === 'function') {
        var mk = window.MusicKit.getInstance();
        if (mk) {
          var dev = cleanBearer(mk.developerToken || '');
          var user = String(mk.musicUserToken || '').trim();
          if (dev || user) emit(dev, user);
        }
      }
    } catch (e) {}
  }
  checkMusicKit();
  setInterval(checkMusicKit, 2500);
})();
""".trimIndent()

private data class CapturedTokens(
    val devToken: String = "",
    val userToken: String = "",
) {
    val hasDev: Boolean get() = devToken.isNotBlank()
    val hasUser: Boolean get() = userToken.isNotBlank()
    val isComplete: Boolean get() = hasDev && hasUser
}

@Keep
private class TokenJsBridge(
    private val onTokensReceived: (devToken: String?, userToken: String?) -> Unit,
) {
    @Keep
    @JavascriptInterface
    fun onTokens(devToken: String?, userToken: String?) {
        onTokensReceived(devToken, userToken)
    }
}

private fun buildCleanMobileChromeUserAgent(context: Context): String {
    val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
    if (defaultUa.isBlank()) return FALLBACK_CHROME_UA
    val cleaned = defaultUa
        .replace("; wv", "")
        .replace(Regex("""Version/\d+(\.\d+)*\s*"""), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    return if (cleaned.contains("Chrome/")) cleaned else FALLBACK_CHROME_UA
}

private fun isAppleMusicApiHost(host: String?): Boolean {
    if (host.isNullOrBlank()) return false
    return host.equals("amp-api.music.apple.com", ignoreCase = true) ||
        host.equals("api.music.apple.com", ignoreCase = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenExtractorScreen(
    apiClient: ApiClient,
    onBack: () -> Unit,
    onCompleted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val tokensFlow = remember { MutableStateFlow(CapturedTokens()) }
    var captured by remember { mutableStateOf(CapturedTokens()) }

    var pageProgress by remember { mutableIntStateOf(0) }
    var popupCount by remember { mutableIntStateOf(0) }
    var isUploading by remember { mutableStateOf(false) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    var uploadSuccessMessage by remember { mutableStateOf<String?>(null) }
    var latestTracksPreview by remember { mutableStateOf<List<String>>(emptyList()) }

    val webViewHolder = remember { WebViewStackHolder() }

    val recordTokens: (String?, String?) -> Unit = remember {
        { rawDev, rawUser ->
            val cleanedDev = rawDev
                ?.replace(Regex("^Bearer\\s+", RegexOption.IGNORE_CASE), "")
                ?.trim()
                .orEmpty()
            val cleanedUser = rawUser?.trim().orEmpty()

            if (cleanedDev.isNotBlank() || cleanedUser.isNotBlank()) {
                tokensFlow.update { prev ->
                    val next = prev.copy(
                        devToken = if (cleanedDev.length >= 20) cleanedDev else prev.devToken,
                        userToken = if (cleanedUser.length >= 16) cleanedUser else prev.userToken,
                    )
                    next
                }
                scope.launch {
                    captured = tokensFlow.value
                }
            }
        }
    }

    BackHandler {
        val handled = webViewHolder.handleBackPress { count -> popupCount = count }
        if (!handled) {
            onBack()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder.destroyAll()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                text = if (popupCount > 0) "Apple ID 登录验证" else "提取 Apple Music Token",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (popupCount > 0) {
                                    "请完成弹窗登录，完成后会自动关闭"
                                } else {
                                    "music.apple.com"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回",
                            )
                        }
                    },
                    actions = {
                        if (popupCount > 0) {
                            TextButton(
                                onClick = {
                                    webViewHolder.closeTopPopup { count -> popupCount = count }
                                },
                            ) {
                                Text("关闭弹窗")
                            }
                        } else {
                            IconButton(onClick = { webViewHolder.reloadMain() }) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "刷新网页",
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
                if (pageProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Compact real-time capture guide bar (shown before both tokens are captured)
                if (!captured.isComplete) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "请登录 Apple Music 并任意浏览/点击一首歌曲",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            TokenCaptureChip(label = "Dev", captured = captured.hasDev)
                            Spacer(modifier = Modifier.width(6.dp))
                            TokenCaptureChip(label = "User", captured = captured.hasUser)
                        }
                    }
                }

                // WebView container hosting primary WebView + Apple ID OAuth popup WebViews
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        val container = FrameLayout(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                        }

                        val cleanUa = buildCleanMobileChromeUserAgent(context)
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)

                        val mainWebView = createConfiguredWebView(
                            context = context,
                            userAgent = cleanUa,
                            container = container,
                            holder = webViewHolder,
                            onTokenCaptured = recordTokens,
                            onProgressChanged = { p -> pageProgress = p },
                            onPopupCountChanged = { count -> popupCount = count },
                            isPopup = false,
                        )

                        webViewHolder.attachMain(container, mainWebView)
                        container.addView(
                            mainWebView,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            ),
                        )
                        mainWebView.loadUrl(APPLE_MUSIC_URL)
                        container
                    },
                )
            }

            // Floating success card at top of WebView once BOTH tokens are captured
            AnimatedVisibility(
                visible = captured.isComplete,
                enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(
                                        color = SuccessGreen.copy(alpha = 0.16f),
                                        shape = RoundedCornerShape(10.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = SuccessGreen,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已自动捕获 Apple Music Token",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = "Dev: ${Formatters.maskTokenPreview(captured.devToken)}  ·  User: ${Formatters.maskTokenPreview(captured.userToken)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!isUploading && uploadSuccessMessage == null) {
                                IconButton(
                                    onClick = {
                                        tokensFlow.value = CapturedTokens()
                                        captured = CapturedTokens()
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "重新捕获",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }

                        if (uploadError != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = uploadError.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                        }

                        if (uploadSuccessMessage != null) {
                            Surface(
                                color = SuccessGreen.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = uploadSuccessMessage.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (latestTracksPreview.isNotEmpty()) {
                                        Text(
                                            text = "最新曲目：${latestTracksPreview.joinToString(" / ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        text = "即将自动返回设置页...",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (isUploading) return@Button
                                    isUploading = true
                                    uploadError = null
                                    scope.launch {
                                        try {
                                            CookieManager.getInstance().flush()
                                            apiClient.updateConfig(
                                                UpdateConfigRequest(
                                                    appleDevToken = captured.devToken,
                                                    appleUserToken = captured.userToken,
                                                ),
                                            )
                                            val syncResult = apiClient.triggerSync()
                                            if (syncResult.ok) {
                                                uploadSuccessMessage = syncResult.message
                                                latestTracksPreview = syncResult.latestTracks
                                                isUploading = false
                                                delay(1600)
                                                onCompleted()
                                            } else {
                                                isUploading = false
                                                uploadError = "Token 已上传，但测试同步未通过：${syncResult.message}"
                                            }
                                        } catch (e: Exception) {
                                            isUploading = false
                                            uploadError = e.localizedMessage ?: "上传或测试同步失败"
                                        }
                                    }
                                },
                                enabled = !isUploading,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                if (isUploading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("正在上传并测试同步...")
                                } else {
                                    Icon(
                                        imageVector = AppIcons.CloudUpload,
                                        contentDescription = null,
                                        modifier = Modifier.size(19.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("一键上传到云端并测试同步")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TokenCaptureChip(
    label: String,
    captured: Boolean,
) {
    Surface(
        color = if (captured) {
            SuccessGreen.copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = if (captured) "$label ✓" else "$label 待捕获",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (captured) FontWeight.Bold else FontWeight.Normal,
            color = if (captured) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createConfiguredWebView(
    context: Context,
    userAgent: String,
    container: FrameLayout,
    holder: WebViewStackHolder,
    onTokenCaptured: (String?, String?) -> Unit,
    onProgressChanged: (Int) -> Unit,
    onPopupCountChanged: (Int) -> Unit,
    isPopup: Boolean,
): WebView {
    val webView = WebView(context)
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    cookieManager.setAcceptThirdPartyCookies(webView, true)

    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        userAgentString = userAgent
        setSupportMultipleWindows(true)
        javaScriptCanOpenWindowsAutomatically = true
        loadWithOverviewMode = true
        useWideViewPort = true
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    }

    // Layer 2: JS Hook bridge
    webView.addJavascriptInterface(TokenJsBridge(onTokenCaptured), "AndroidTokenBridge")

    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            // Keep Apple Music and Apple ID OAuth flows inside our WebView stack
            return false
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            super.onPageStarted(view, url, favicon)
            view?.evaluateJavascript(TOKEN_CAPTURE_JS, null)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            view?.evaluateJavascript(TOKEN_CAPTURE_JS, null)
            CookieManager.getInstance().flush()
        }

        // Layer 1: Native request header interception for amp-api.music.apple.com
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? {
            if (request != null &&
                !request.method.equals("OPTIONS", ignoreCase = true) &&
                isAppleMusicApiHost(request.url?.host)
            ) {
                var devToken: String? = null
                var userToken: String? = null
                request.requestHeaders?.forEach { (key, value) ->
                    when {
                        key.equals("Authorization", ignoreCase = true) -> devToken = value
                        key.equals("Media-User-Token", ignoreCase = true) -> userToken = value
                    }
                }
                if (devToken != null || userToken != null) {
                    onTokenCaptured(devToken, userToken)
                }
            }
            return super.shouldInterceptRequest(view, request)
        }
    }

    webView.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (!isPopup) {
                onProgressChanged(newProgress)
            }
        }

        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message?,
        ): Boolean {
            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

            val popupWebView = createConfiguredWebView(
                context = context,
                userAgent = userAgent,
                container = container,
                holder = holder,
                onTokenCaptured = onTokenCaptured,
                onProgressChanged = onProgressChanged,
                onPopupCountChanged = onPopupCountChanged,
                isPopup = true,
            )

            holder.pushPopup(popupWebView)
            container.addView(
                popupWebView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            onPopupCountChanged(holder.popupCount())

            transport.webView = popupWebView
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView?) {
            if (window != null && isPopup) {
                holder.removePopup(window)
                onPopupCountChanged(holder.popupCount())
                CookieManager.getInstance().flush()
            }
        }
    }

    return webView
}

private class WebViewStackHolder {
    private var container: FrameLayout? = null
    private var mainWebView: WebView? = null
    private val popups = mutableListOf<WebView>()

    fun attachMain(container: FrameLayout, main: WebView) {
        this.container = container
        this.mainWebView = main
    }

    fun pushPopup(popup: WebView) {
        popups.add(popup)
    }

    fun popupCount(): Int = popups.size

    fun removePopup(popup: WebView) {
        popups.remove(popup)
        container?.removeView(popup)
        runCatching {
            popup.stopLoading()
            popup.removeJavascriptInterface("AndroidTokenBridge")
            popup.destroy()
        }
    }

    fun closeTopPopup(onCountChanged: (Int) -> Unit) {
        val top = popups.lastOrNull() ?: return
        removePopup(top)
        onCountChanged(popups.size)
    }

    fun reloadMain() {
        mainWebView?.reload()
    }

    fun handleBackPress(onCountChanged: (Int) -> Unit): Boolean {
        val topPopup = popups.lastOrNull()
        if (topPopup != null) {
            if (topPopup.canGoBack()) {
                topPopup.goBack()
            } else {
                removePopup(topPopup)
                onCountChanged(popups.size)
            }
            return true
        }
        val main = mainWebView
        if (main != null && main.canGoBack()) {
            main.goBack()
            return true
        }
        return false
    }

    fun destroyAll() {
        val toDestroy = popups.toList()
        popups.clear()
        toDestroy.forEach { popup ->
            container?.removeView(popup)
            runCatching {
                popup.stopLoading()
                popup.removeJavascriptInterface("AndroidTokenBridge")
                popup.destroy()
            }
        }
        mainWebView?.let { main ->
            container?.removeView(main)
            runCatching {
                main.stopLoading()
                main.removeJavascriptInterface("AndroidTokenBridge")
                main.destroy()
            }
        }
        mainWebView = null
        container = null
    }
}
