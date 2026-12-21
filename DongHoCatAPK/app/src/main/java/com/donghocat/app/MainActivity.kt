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
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var lastBackPressMs = 0L

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            copyPickedAudiosToInternal(uris)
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
                pushMusicStatusToWeb(jsonStr)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MusicLibraryStore.migrateLegacyIfNeeded(this)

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

    private fun pushMusicStatusToWeb(jsonStr: String) {
        val escaped = JSONObject.quote(jsonStr)
        runOnUiThread {
            webView.evaluateJavascript("if (window.onNativeMusicChanged) window.onNativeMusicChanged($escaped);", null)
        }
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

    private fun copyPickedAudiosToInternal(uris: List<Uri>) {
        Toast.makeText(this, "Đang lưu ${uris.size} file nhạc...", Toast.LENGTH_SHORT).show()

        Thread {
            var addedCount = 0
            var firstAddedId = ""
            var lastAddedName = ""
            val musicDir = MusicLibraryStore.getMusicDir(this)

            for (uri in uris) {
                try {
                    val displayName = queryDisplayName(uri) ?: "Nhạc nền"
                    val id = "trk_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().take(6)
                    val fileName = "$id.audio"
                    val tempFile = File(musicDir, "$fileName.tmp")
                    val destFile = File(musicDir, fileName)

                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var bytesRead: Int
                            while (input.read(buffer).also { bytesRead = it } != -1) {
                                output.write(buffer, 0, bytesRead)
                            }
                            output.flush()
                        }
                    } ?: continue

                    if (destFile.exists()) destFile.delete()
                    if (!tempFile.renameTo(destFile)) {
                        tempFile.copyTo(destFile, overwrite = true)
                        tempFile.delete()
                    }

                    MusicLibraryStore.addTrack(this, SavedTrack(id, displayName, fileName))
                    if (firstAddedId.isEmpty()) firstAddedId = id
                    lastAddedName = displayName
                    addedCount++
                } catch (_: Exception) {}
            }

            if (addedCount > 0) {
                if (MusicLibraryStore.getActiveTrackId(this).isBlank() || addedCount == 1) {
                    MusicLibraryStore.setActiveTrackId(this, firstAddedId)
                }
                val statusJson = MusicLibraryStore.buildStatusJson(this, TimerForegroundService.currentMusicPlaying)
                runOnUiThread {
                    pushMusicStatusToWeb(statusJson)
                    if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                        val reload = Intent(this, TimerForegroundService::class.java).apply {
                            action = TimerForegroundService.ACTION_MUSIC_RELOAD
                        }
                        sendServiceAction(reload, foreground = true)
                    }
                    val msg = if (addedCount == 1) "Đã lưu nhạc: $lastAddedName" else "Đã lưu $addedCount bài nhạc"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            } else {
                runOnUiThread {
                    Toast.makeText(this, "Không đọc được file nhạc đã chọn", Toast.LENGTH_LONG).show()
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
                    putExtra(TimerForegroundService.EXTRA_FROM_NOTIF, false)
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
                    putExtra(TimerForegroundService.EXTRA_FROM_NOTIF, false)
                }
                sendServiceAction(intent, foreground = true)
            }
        }

        @JavascriptInterface
        fun cancelCountdown() {
            runOnUiThread {
                if (!TimerForegroundService.isTimerActive && !TimerForegroundService.currentRunning && !TimerForegroundService.currentCompleted) {
                    return@runOnUiThread
                }
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_CANCEL_TIMER
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun completeCountdown(label: String) {
            runOnUiThread {
                if (!TimerForegroundService.isTimerActive && !TimerForegroundService.currentRunning) {
                    return@runOnUiThread
                }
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
                if (!TimerForegroundService.isTimerActive && !TimerForegroundService.currentMusicPlaying) return@runOnUiThread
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
            MusicLibraryStore.setChimeEnabled(this@MainActivity, enabled)
            if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                runOnUiThread {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_SET_CHIME
                        putExtra(TimerForegroundService.EXTRA_CHIME, enabled)
                    }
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
        fun selectMusicTrack(trackId: String, autoPlay: Boolean) {
            runOnUiThread {
                MusicLibraryStore.setActiveTrackId(this@MainActivity, trackId)
                if (autoPlay || TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_SELECT
                        putExtra(TimerForegroundService.EXTRA_TRACK_ID, trackId)
                        putExtra(TimerForegroundService.EXTRA_AUTO_PLAY, autoPlay)
                    }
                    sendServiceAction(intent, foreground = autoPlay || TimerForegroundService.isTimerActive)
                } else {
                    pushMusicStatusToWeb(MusicLibraryStore.buildStatusJson(this@MainActivity, false))
                }
            }
        }

        @JavascriptInterface
        fun deleteMusicTrack(trackId: String) {
            runOnUiThread {
                if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_DELETE
                        putExtra(TimerForegroundService.EXTRA_TRACK_ID, trackId)
                    }
                    startService(intent)
                } else {
                    MusicLibraryStore.deleteTrack(this@MainActivity, trackId)
                    pushMusicStatusToWeb(MusicLibraryStore.buildStatusJson(this@MainActivity, false))
                }
            }
        }

        @JavascriptInterface
        fun nextMusicTrack() {
            runOnUiThread {
                val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                    action = TimerForegroundService.ACTION_MUSIC_NEXT
                }
                sendServiceAction(intent, foreground = true)
            }
        }

        @JavascriptInterface
        fun setMusicPlaying(playing: Boolean) {
            runOnUiThread {
                if (playing && MusicLibraryStore.getActiveTrack(this@MainActivity) == null) {
                    Toast.makeText(this@MainActivity, "Bạn chưa thêm file nhạc nền", Toast.LENGTH_SHORT).show()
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
            MusicLibraryStore.setVolume(this@MainActivity, v)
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
            MusicLibraryStore.setAutoFollow(this@MainActivity, autoFollow)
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
        fun setMusicLoopMode(mode: String) {
            MusicLibraryStore.setLoopMode(this@MainActivity, mode)
            if (TimerForegroundService.isTimerActive || TimerForegroundService.currentMusicPlaying) {
                runOnUiThread {
                    val intent = Intent(this@MainActivity, TimerForegroundService::class.java).apply {
                        action = TimerForegroundService.ACTION_MUSIC_LOOP_MODE
                        putExtra(TimerForegroundService.EXTRA_LOOP_MODE, mode)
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
            return MusicLibraryStore.buildStatusJson(this@MainActivity, TimerForegroundService.currentMusicPlaying)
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
