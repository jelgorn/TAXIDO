package eu.taxido.mobile.feature.driver

import android.net.Uri
import android.net.http.SslError
import android.webkit.*
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.net.URI
import kotlinx.serialization.json.*

internal const val DRIVER_MAP_ORIGIN = "https://127.0.0.1:8443"
internal const val DRIVER_MAP_PAGE = "$DRIVER_MAP_ORIGIN/driver-demo-map"

internal fun allowedDriverMapRequest(url: String, mainFrame: Boolean): Boolean {
    if (mainFrame) return url == DRIVER_MAP_PAGE
    val uri = try { URI(url) } catch (_: IllegalArgumentException) { return false }
        catch (_: java.net.URISyntaxException) { return false }
    if (uri.scheme != "https" || uri.userInfo != null) return false
    if (uri.host == "127.0.0.1" && uri.port == 8443) {
        return uri.rawPath in setOf("/map-config.json", "/driver-demo-map.js")
    }
    return (uri.port == -1 || uri.port == 443) && uri.host in setOf(
        "maps.googleapis.com", "mapsresources-pa.googleapis.com", "maps.gstatic.com",
        "fonts.googleapis.com", "fonts.gstatic.com"
    )
}

@Composable
fun DriverDemoMap(state: DriverMapState, modifier: Modifier) {
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        Box(modifier) { Text("Lokálnu Google mapu sa nepodarilo načítať.") }
        return
    }
    AndroidView(modifier = modifier, factory = { context ->
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            CookieManager.getInstance().setAcceptCookie(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage) = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if ((request.method == "GET" || request.method in setOf("POST", "OPTIONS") && request.url.host != "127.0.0.1") &&
                        allowedDriverMapRequest(request.url.toString(), request.isForMainFrame)) null
                    else WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), "".byteInputStream())
                override fun onPageFinished(view: WebView, url: String) { ready = url == DRIVER_MAP_PAGE }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed = true
                }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) failed = true
                }
                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    failed = true
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    failed = true
                    return true
                }
            }
            loadUrl(DRIVER_MAP_PAGE)
        }
    }, onRelease = { view -> view.stopLoading(); view.destroy() }, update = { view ->
        if (ready && view.url == DRIVER_MAP_PAGE) {
            view.postWebMessage(WebMessage(mapMessage(state)), Uri.parse(DRIVER_MAP_ORIGIN))
        }
    })
}

internal fun mapMessage(state: DriverMapState): String = buildJsonObject {
    put("vehicle", state.vehicle?.let { fix -> buildJsonObject {
        put("lat", fix.latitude); put("lng", fix.longitude)
        fix.heading?.let { put("heading", it) }
    } } ?: JsonNull)
    put("stops", buildJsonArray {
        state.stops.forEach { stop -> add(buildJsonObject {
            put("lat", stop.latitude); put("lng", stop.longitude)
        }) }
    })
    put("route", state.route)
    put("routeUnavailable", state.routeUnavailable)
    put("recenter", state.recenter)
}.toString()
