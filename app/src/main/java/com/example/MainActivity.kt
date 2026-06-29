package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.MyApplicationTheme
import java.io.InputStream

class MainActivity : ComponentActivity() {

  private var pendingPermissionCallback: ((Boolean) -> Unit)? = null
  private var pendingFilePathCallback: ValueCallback<Array<Uri>>? = null

  // Modern Activity Result Contract for Requesting Permissions (Google Play Policy Compliant)
  private val permissionLauncher = registerForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { permissionsMap ->
    val callback = pendingPermissionCallback ?: return@registerForActivityResult
    pendingPermissionCallback = null
    
    val granted = permissionsMap.values.isNotEmpty() && permissionsMap.values.all { it }
    callback(granted)
  }

  // Modern Activity Result Contract for File Picker
  private val filePickerLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) { result ->
    val callback = pendingFilePathCallback
    pendingFilePathCallback = null

    if (result.resultCode == RESULT_OK && result.data != null) {
      val data = result.data
      val clipData = data?.clipData
      val uri = data?.data

      if (clipData != null) {
        val uris = Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
        callback?.onReceiveValue(uris)
      } else if (uri != null) {
        callback?.onReceiveValue(arrayOf(uri))
      } else {
        callback?.onReceiveValue(null)
      }
    } else {
      callback?.onReceiveValue(null)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    
    // Register Service Worker Client for Offline Support, Service Worker Caching, and Asset Loading
    setupServiceWorkerClient(applicationContext)

    setContent {
      MyApplicationTheme {
        Surface(
          modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
          color = MaterialTheme.colorScheme.background
        ) {
          AppWebView(this)
        }
      }
    }
  }

  fun requestWebPermissions(permissions: Array<String>, callback: (Boolean) -> Unit) {
    pendingPermissionCallback = callback
    permissionLauncher.launch(permissions)
  }

  fun requestFilePrompt(
    filePathCallback: ValueCallback<Array<Uri>>?,
    fileChooserParams: WebChromeClient.FileChooserParams?
  ) {
    pendingFilePathCallback?.onReceiveValue(null)
    pendingFilePathCallback = filePathCallback

    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
      type = "*/*"
      addCategory(Intent.CATEGORY_OPENABLE)
    }
    filePickerLauncher.launch(Intent.createChooser(intent, "Select File"))
  }

  private fun setupServiceWorkerClient(context: Context) {
    try {
      val swController = ServiceWorkerController.getInstance()
      swController.setServiceWorkerClient(object : ServiceWorkerClient() {
        override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
          return handleAssetIntercept(request.url, context)
        }
      })
    } catch (e: Exception) {
      e.printStackTrace()
    }
  }
}

/**
 * Robust, production-ready interceptor for local PWA assets.
 * Strips query parameters and hashes, sets proper MIME types, CORS headers, and caches.
 */
fun handleAssetIntercept(uri: Uri, context: Context): WebResourceResponse? {
  val url = uri.toString()
  val domain = "https://appassets.androidplatform.net/"
  if (url.startsWith(domain)) {
    // Extract file path without query parameters or hash segments
    val cleanPath = uri.path?.removePrefix("/") ?: ""
    val assetPath = if (cleanPath.isEmpty() || !cleanPath.contains(".") || cleanPath.endsWith("/")) {
      "public/index.html"
    } else {
      "public/$cleanPath"
    }

    try {
      val stream: InputStream = context.assets.open(assetPath)
      val mimeType = when {
        assetPath.endsWith(".html") -> "text/html"
        assetPath.endsWith(".js") -> "application/javascript"
        assetPath.endsWith(".css") -> "text/css"
        assetPath.endsWith(".svg") -> "image/svg+xml"
        assetPath.endsWith("manifest.json") -> "application/manifest+json"
        assetPath.endsWith(".json") -> "application/json"
        assetPath.endsWith(".sql") -> "application/sql"
        assetPath.endsWith(".pdf") -> "application/pdf"
        assetPath.endsWith(".png") -> "image/png"
        assetPath.endsWith(".jpg") || assetPath.endsWith(".jpeg") -> "image/jpeg"
        assetPath.endsWith(".gif") -> "image/gif"
        assetPath.endsWith(".webp") -> "image/webp"
        assetPath.endsWith(".woff") -> "font/woff"
        assetPath.endsWith(".woff2") -> "font/woff2"
        assetPath.endsWith(".ttf") -> "font/ttf"
        assetPath.endsWith(".otf") -> "font/otf"
        assetPath.endsWith(".ico") -> "image/x-icon"
        assetPath.endsWith(".mp3") -> "audio/mpeg"
        assetPath.endsWith(".wav") -> "audio/wav"
        assetPath.endsWith(".mp4") -> "video/mp4"
        assetPath.endsWith(".webm") -> "video/webm"
        assetPath.endsWith(".ogg") -> "audio/ogg"
        else -> "application/octet-stream"
      }

      val responseHeaders = mutableMapOf<String, String>().apply {
        put("Access-Control-Allow-Origin", "*")
        put("Access-Control-Allow-Methods", "GET, OPTIONS")
        put("Access-Control-Allow-Headers", "Content-Type")
        
        if (assetPath.contains("/assets/") && (assetPath.endsWith(".js") || assetPath.endsWith(".css"))) {
          // Cache immutable hashed build bundles for 1 year
          put("Cache-Control", "public, max-age=31536000, immutable")
        } else {
          // Force revalidation for dynamic manifest, html, and service worker files
          put("Cache-Control", "no-cache, no-store, must-revalidate")
          put("Pragma", "no-cache")
          put("Expires", "0")
        }
      }

      return WebResourceResponse(mimeType, "UTF-8", 200, "OK", responseHeaders, stream)
    } catch (e: Exception) {
      // Return null or handle errors gracefully
      e.printStackTrace()
    }
  }
  return null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AppWebView(activity: MainActivity) {
  val context = LocalContext.current
  var canGoBack by remember { mutableStateOf(false) }
  val webViewRef = remember { mutableStateOf<WebView?>(null) }

  // Intercept the back press to handle web back navigation seamlessly when applicable
  BackHandler(enabled = canGoBack) {
    webViewRef.value?.goBack()
  }

  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { ctx ->
      WebView(ctx).apply {
        webViewRef.value = this
        
        // Enable Hardware Acceleration explicitly at View level
        setLayerType(View.LAYER_TYPE_HARDWARE, null)

        // Web Settings Configuration
        settings.apply {
          javaScriptEnabled = true
          domStorageEnabled = true
          allowFileAccess = true
          allowContentAccess = true
          loadWithOverviewMode = true
          useWideViewPort = true
          mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
          mediaPlaybackRequiresUserGesture = false
          javaScriptCanOpenWindowsAutomatically = true
          safeBrowsingEnabled = true
          
          @Suppress("DEPRECATION")
          databaseEnabled = true
          
          // Performance Tuning & Optimal Caching
          cacheMode = WebSettings.LOAD_DEFAULT
        }

        // Configure Cookie Manager
        val currentWebView = this
        CookieManager.getInstance().apply {
          setAcceptCookie(true)
          setAcceptThirdPartyCookies(currentWebView, true)
        }

        // Setup Clients
        webViewClient = object : WebViewClient() {
          override fun shouldOverrideUrlLoading(
            view: WebView?,
            request: WebResourceRequest?
          ): Boolean {
            val url = request?.url?.toString() ?: return false
            val domain = "https://appassets.androidplatform.net/"
            if (url.startsWith(domain)) {
              return false
            }
            // Open other schemas or external websites in system browser
            try {
              val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
              view?.context?.startActivity(intent)
              return true
            } catch (e: Exception) {
              return false
            }
          }

          override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?
          ): WebResourceResponse? {
            val reqUrl = request?.url ?: return null
            return handleAssetIntercept(reqUrl, ctx) ?: super.shouldInterceptRequest(view, request)
          }

          override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            canGoBack = view?.canGoBack() ?: false
          }
        }

        webChromeClient = object : WebChromeClient() {
          // Geolocation permission request with proper Android Runtime Prompts
          override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
          ) {
            val permissions = arrayOf(
              android.Manifest.permission.ACCESS_FINE_LOCATION,
              android.Manifest.permission.ACCESS_COARSE_LOCATION
            )
            activity.requestWebPermissions(permissions) { granted ->
              callback?.invoke(origin, granted, false)
            }
          }

          // File upload handling
          override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
          ): Boolean {
            activity.requestFilePrompt(filePathCallback, fileChooserParams)
            return true
          }

          // Camera/Mic permissions
          override fun onPermissionRequest(request: PermissionRequest?) {
            val resources = request?.resources ?: return
            val permissionsNeeded = mutableListOf<String>()
            for (res in resources) {
              if (res == PermissionRequest.RESOURCE_VIDEO_CAPTURE) {
                permissionsNeeded.add(android.Manifest.permission.CAMERA)
              }
              if (res == PermissionRequest.RESOURCE_AUDIO_CAPTURE) {
                permissionsNeeded.add(android.Manifest.permission.RECORD_AUDIO)
              }
            }
            if (permissionsNeeded.isNotEmpty()) {
              activity.requestWebPermissions(permissionsNeeded.toTypedArray()) { granted ->
                if (granted) {
                  request.grant(resources)
                } else {
                  request.deny()
                }
              }
            } else {
              request.grant(resources)
            }
          }
        }

        // Setup Download Listener
        setDownloadListener { url, _, _, _, _ ->
          try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
          } catch (e: Exception) {
            e.printStackTrace()
          }
        }

        // Initial Load
        loadUrl("https://appassets.androidplatform.net/index.html")
      }
    },
    update = { _ -> }
  )
}
