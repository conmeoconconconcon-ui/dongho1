package com.donghocat.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var lastBackPressMs = 0L

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            copyPickedAudioToInternal(uri)
        }
    }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != TimerForegroundService.ACTION_STATE_CHANGED) return
            intent.getStringExtra(TimerForegroundService.EXTRA_STATE_JSON)?.let { jsonStr ->
                val escaped = JSONObject.quote(jsonStr)
                runOnUiThread {
                    webView.evaluateJavascript("if (window.onNativeTimerState) window.onNativeTimerState($escaped);", null)
                }
            }
            intent.getStringExtra(TimerForegroundService.EXTRA_MUSIC_JSON)?.let { jsonStr ->
                val escaped = JSONObject.quote(jsonStr)
                runOnUiThread {
                    webView.evaluateJavascript("if (window.onNativeMusicChanged) window.onNativeMusicChanged($escaped);", null)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        ViewCompat.setOnApplyWindowInsetsListener(webView) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        webView.setBackgroundColor(0xFF090B10.toInt())
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        requestNotificationPermissionIfNeeded()

        val filter = IntentFilter(TimerForegroundService.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(this, serviceReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                    Toast.makeText(
                        this@MainActivity,
                        "Đồng hồ cát đang chạy nền trên thanh thông báo",
                        Toast.LENGTH_SHORT
                    ).show()
                    moveTaskToBack(true)
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    finish()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(this@MainActivity, "Nhấn quay lại lần nữa để thoát", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(serviceReceiver)
        } catch (_: Exception) {}
        webView.destroy()
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun sendServiceAction(intent: Intent, foreground: Boolean = false) {
        try {
            if (foreground) {
                ContextCompat.startForegroundService(this, intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
            try {
                ContextCompat.startForegroundService(this, intent)
            } catch (_: Exception) {}
        }
    }

    private fun copyPickedAudioToInternal(uri: Uri) {
        val displayName = queryDisplayName(uri) ?: "Nhạc nền"
        Toast.makeText(this, "Đang thêm nhạc: $displayName", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val destFile = File(filesDir, TimerForegroundService.MUSIC_FILE_NAME)
                val tempFile = File(filesDir, TimerForegroundService.MUSIC_FILE_NAME + ".tmp")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                        }
                        output.flush()
                    }
                } ?: throw IllegalStateException("Cannot open audio stream")

                if (destFile.exists()) destFile.delete()
                tempFile.renameTo(destFile)

                getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(TimerForegroundService.KEY_MUSIC_NAME, displayName)
                    .apply()

                runOnUiThread {
                    val reload = Intent(this, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_RELOAD
                    }
                    sendServiceAction(reload, foreground = TimerForegroundService.isTimerActive)
                    Toast.makeText(this, "Đã lưu nhạc nền: $displayName", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Không đọc được file nhạc này", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun isAndroid(): Boolean = true

        @JavascriptInterface
        fun startCountdown(
            endTimeMs: Long,
            totalDurationSec: Double,
            label: String,
            decPlaces: Int,
            pctReverse: Boolean
        ) {
            runOnUiThread {
                requestNotificationPermissionIfNeeded()
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_START
                    putExtra(TimerForegroundService.EXTRA_END_TIME_MS, endTimeMs)
                    putExtra(TimerForegroundService.EXTRA_TOTAL_SEC, totalDurationSec)
                    putExtra(TimerForegroundService.EXTRA_LABEL, label)
                    putExtra(TimerForegroundService.EXTRA_DEC_PLACES, decPlaces)
                    putExtra(TimerForegroundService.EXTRA_PCT_REVERSE, pctReverse)
                }
                sendServiceAction(intent, foreground = true)
            }
        }

        @JavascriptInterface
        fun pauseCountdown(
            remainingSec: Double,
            totalDurationSec: Double,
            label: String,
            decPlaces: Int,
            pctReverse: Boolean
        ) {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_PAUSE
                    putExtra(TimerForegroundService.EXTRA_REMAINING_SEC, remainingSec)
                    putExtra(TimerForegroundService.EXTRA_TOTAL_SEC, totalDurationSec)
                    putExtra(TimerForegroundService.EXTRA_LABEL, label)
                    putExtra(TimerForegroundService.EXTRA_DEC_PLACES, decPlaces)
                    putExtra(TimerForegroundService.EXTRA_PCT_REVERSE, pctReverse)
                }
                sendServiceAction(intent, foreground = true)
            }
        }

        @JavascriptInterface
        fun stopCountdown() {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_STOP
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun completeCountdown(label: String) {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_COMPLETE
                    putExtra(TimerForegroundService.EXTRA_LABEL, label)
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun updateMeta(label: String, decPlaces: Int, pctReverse: Boolean) {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_UPDATE_META
                    putExtra(TimerForegroundService.EXTRA_LABEL, label)
                    putExtra(TimerForegroundService.EXTRA_DEC_PLACES, decPlaces)
                    putExtra(TimerForegroundService.EXTRA_PCT_REVERSE, pctReverse)
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun setChimeEnabled(enabled: Boolean) {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_SET_CHIME
                    putExtra(TimerForegroundService.EXTRA_CHIME, enabled)
                }
                getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).edit()
                    .putBoolean(TimerForegroundService.KEY_CHIME_ENABLED, enabled)
                    .apply()
                if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                    startService(intent)
                }
            }
        }

        @JavascriptInterface
        fun pickMusicFile() {
            runOnUiThread {
                try {
                    pickAudioLauncher.launch(arrayOf("audio/*"))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Không mở được trình chọn file âm thanh", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun clearMusicFile() {
            runOnUiThread {
                val f = File(filesDir, TimerForegroundService.MUSIC_FILE_NAME)
                if (f.exists()) f.delete()
                getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).edit()
                    .remove(TimerForegroundService.KEY_MUSIC_NAME)
                    .apply()
                if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_CLEAR
                    }
                    startService(intent)
                } else {
                    val obj = JSONObject().apply {
                        put("hasFile", false)
                        put("name", "")
                        put("playing", false)
                        put("volume", getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).getInt(TimerForegroundService.KEY_MUSIC_VOLUME, 65))
                        put("autoFollow", getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).getBoolean(TimerForegroundService.KEY_MUSIC_AUTO_FOLLOW, true))
                    }
                    val escaped = JSONObject.quote(obj.toString())
                    webView.evaluateJavascript("if (window.onNativeMusicChanged) window.onNativeMusicChanged($escaped);", null)
                }
            }
        }

        @JavascriptInterface
        fun setMusicPlaying(playing: Boolean) {
            runOnUiThread {
                val f = File(filesDir, TimerForegroundService.MUSIC_FILE_NAME)
                if (playing && (!f.exists() || f.length() == 0L)) {
                    Toast.makeText(this@MainActivity, "Bạn chưa chọn file nhạc nền", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = if (playing) TimerForegroundService.ACTION_MUSIC_PLAY else TimerForegroundService.ACTION_MUSIC_PAUSE
                }
                sendServiceAction(intent, foreground = playing || TimerForegroundService.isTimerActive)
            }
        }

        @JavascriptInterface
        fun setMusicVolume(volume: Int) {
            val v = volume.coerceIn(0, 100)
            getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).edit()
                .putInt(TimerForegroundService.KEY_MUSIC_VOLUME, v)
                .apply()
            if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                runOnUiThread {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_VOLUME
                        putExtra(TimerForegroundService.EXTRA_VOLUME, v)
                    }
                    startService(intent)
                }
            }
        }

        @JavascriptInterface
        fun setMusicAutoFollow(autoFollow: Boolean) {
            getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE).edit()
                .putBoolean(TimerForegroundService.KEY_MUSIC_AUTO_FOLLOW, autoFollow)
                .apply()
            if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                runOnUiThread {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_AUTO_FOLLOW
                        putExtra(TimerForegroundService.EXTRA_AUTO_FOLLOW, autoFollow)
                    }
                    startService(intent)
                }
            }
        }

        @JavascriptInterface
        fun setKeepScreenOn(enabled: Boolean) {
            runOnUiThread {
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        @JavascriptInterface
        fun getMusicStatus(): String {
            val prefs = getSharedPreferences(TimerForegroundService.PREFS_NAME, MODE_PRIVATE)
            val f = File(filesDir, TimerForegroundService.MUSIC_FILE_NAME)
            val obj = JSONObject().apply {
                put("hasFile", f.exists() && f.length() > 0L)
                put("name", prefs.getString(TimerForegroundService.KEY_MUSIC_NAME, "") ?: "")
                put("playing", TimerForegroundService.currentMusicPlaying)
                put("volume", prefs.getInt(TimerForegroundService.KEY_MUSIC_VOLUME, 65))
                put("autoFollow", prefs.getBoolean(TimerForegroundService.KEY_MUSIC_AUTO_FOLLOW, true))
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun getTimerSync(): String {
            val obj = JSONObject().apply {
                put("active", TimerForegroundService.isTimerActive || TimerForegroundService.currentCompleted)
                put("running", TimerForegroundService.currentRunning)
                put("completed", TimerForegroundService.currentCompleted)
                put("stopped", false)
                put("endTimeMs", TimerForegroundService.currentEndTimeMs)
                put("remainingSec", TimerForegroundService.currentRemainingSec)
                put("totalDurationSec", TimerForegroundService.currentTotalSec)
            }
            return obj.toString()
        }
    }
}
