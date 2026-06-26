package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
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
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

class MainActivity : ComponentActivity() {

  companion object {
    @Volatile
    private var geckoRuntimeInstance: GeckoRuntime? = null

    // Safe, thread-safe lazy singleton helper for GeckoRuntime to prevent memory leaks and overhead
    fun getGeckoRuntime(context: Context): GeckoRuntime {
      return geckoRuntimeInstance ?: synchronized(this) {
        geckoRuntimeInstance ?: GeckoRuntime.create(context.applicationContext).also {
          geckoRuntimeInstance = it
        }
      }
    }
  }

  private var pendingPermissionCallback: GeckoSession.PermissionDelegate.Callback? = null
  private var pendingFilePrompt: GeckoSession.PromptDelegate.FilePrompt? = null

  // Modern Activity Result Contract for Requesting Permissions (Google Play Policy Compliant)
  private val permissionLauncher = registerForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { permissionsMap ->
    val callback = pendingPermissionCallback ?: return@registerForActivityResult
    pendingPermissionCallback = null
    
    val granted = permissionsMap.values.isNotEmpty() && permissionsMap.values.all { it }
    if (granted) {
      callback.grant()
    } else {
      callback.reject()
    }
  }

  // Modern Activity Result Contract for File Picker (No Deprecated startActivityForResult)
  private val filePickerLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) { result ->
    val prompt = pendingFilePrompt ?: return@registerForActivityResult
    pendingFilePrompt = null

    if (result.resultCode == RESULT_OK && result.data != null) {
      val data = result.data
      val clipData = data?.clipData
      val uri = data?.data

      if (clipData != null) {
        val uris = Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
        prompt.confirm(this, uris)
      } else if (uri != null) {
        prompt.confirm(this, uri)
      } else {
        prompt.dismiss()
      }
    } else {
      prompt.dismiss()
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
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

  fun requestAndroidPermissions(permissions: Array<out String>?, callback: GeckoSession.PermissionDelegate.Callback) {
    if (permissions == null) {
      callback.reject()
      return
    }
    pendingPermissionCallback = callback
    val permsArray = permissions.map { it }.toTypedArray()
    permissionLauncher.launch(permsArray)
  }

  fun requestFilePrompt(prompt: GeckoSession.PromptDelegate.FilePrompt) {
    pendingFilePrompt = prompt
    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
      type = "*/*"
      addCategory(Intent.CATEGORY_OPENABLE)
      putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }
    filePickerLauncher.launch(Intent.createChooser(intent, "Select File"))
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AppWebView(activity: MainActivity) {
  val context = LocalContext.current
  var canGoBack by remember { mutableStateOf(false) }

  // Use the thread-safe application-wide GeckoRuntime singleton
  val runtime = remember { MainActivity.getGeckoRuntime(context) }
  val session = remember {
    GeckoSession().apply {
      settings.useTrackingProtection = true
      settings.allowJavascript = true

      // Setup delegates for comprehensive support
      navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLoadRequest(
          session: GeckoSession,
          request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny>? {
          val uri = request.uri
          // SPA History Routing Fallback
          if (uri.startsWith("resource://android/assets/public/") && !uri.substringAfterLast("/").contains(".")) {
            session.loadUri("resource://android/assets/public/index.html")
            return GeckoResult.fromValue(AllowOrDeny.DENY)
          }
          return GeckoResult.fromValue(AllowOrDeny.ALLOW)
        }
      }

      permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onAndroidPermissionsRequest(
          session: GeckoSession,
          permissions: Array<out String>?,
          callback: GeckoSession.PermissionDelegate.Callback
        ) {
          activity.requestAndroidPermissions(permissions, callback)
        }

        override fun onContentPermissionRequest(
          session: GeckoSession,
          permission: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int>? {
          return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)
        }
      }

      promptDelegate = object : GeckoSession.PromptDelegate {
        override fun onFilePrompt(
          session: GeckoSession,
          prompt: GeckoSession.PromptDelegate.FilePrompt
        ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse>? {
          activity.requestFilePrompt(prompt)
          return GeckoResult()
        }
      }

      // Track back/forward history dynamically to support smooth gesture/hardware back-button navigation
      historyDelegate = object : GeckoSession.HistoryDelegate {
        override fun onHistoryStateChange(
          session: GeckoSession,
          historyList: GeckoSession.HistoryDelegate.HistoryList
        ) {
          canGoBack = historyList.currentIndex > 0
        }
      }
    }
  }

  // Intercept the back press to handle web back navigation seamlessly when applicable
  BackHandler(enabled = canGoBack) {
    session.goBack()
  }

  AndroidView(
    modifier = Modifier.fillMaxSize(),
    factory = { ctx ->
      GeckoView(ctx).apply {
        setSession(session)
        session.open(runtime)
        session.loadUri("resource://android/assets/public/index.html")
      }
    },
    update = { _ -> }
  )
}
