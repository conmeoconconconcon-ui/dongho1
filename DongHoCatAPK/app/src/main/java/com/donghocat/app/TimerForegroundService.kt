package com.donghocat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class TimerForegroundService : Service() {

    companion object {
        const val CHANNEL_TIMER_ID = "hourglass_timer_channel"
        const val CHANNEL_DONE_ID = "hourglass_done_channel"
        const val NOTIF_TIMER_ID = 1001
        const val NOTIF_DONE_ID = 1002

        const val ACTION_START = "com.donghocat.app.ACTION_START"
        const val ACTION_PAUSE = "com.donghocat.app.ACTION_PAUSE"
        const val ACTION_RESUME = "com.donghocat.app.ACTION_RESUME"
        const val ACTION_RESET = "com.donghocat.app.ACTION_RESET"
        const val ACTION_STOP = "com.donghocat.app.ACTION_STOP"
        const val ACTION_CANCEL_TIMER = "com.donghocat.app.ACTION_CANCEL_TIMER"
        const val ACTION_COMPLETE = "com.donghocat.app.ACTION_COMPLETE"
        const val ACTION_UPDATE_META = "com.donghocat.app.ACTION_UPDATE_META"

        const val ACTION_MUSIC_RELOAD = "com.donghocat.app.ACTION_MUSIC_RELOAD"
        const val ACTION_MUSIC_SELECT = "com.donghocat.app.ACTION_MUSIC_SELECT"
        const val ACTION_MUSIC_NEXT = "com.donghocat.app.ACTION_MUSIC_NEXT"
        const val ACTION_MUSIC_PLAY = "com.donghocat.app.ACTION_MUSIC_PLAY"
        const val ACTION_MUSIC_PAUSE = "com.donghocat.app.ACTION_MUSIC_PAUSE"
        const val ACTION_MUSIC_DELETE = "com.donghocat.app.ACTION_MUSIC_DELETE"
        const val ACTION_MUSIC_VOLUME = "com.donghocat.app.ACTION_MUSIC_VOLUME"
        const val ACTION_MUSIC_AUTO_FOLLOW = "com.donghocat.app.ACTION_MUSIC_AUTO_FOLLOW"
        const val ACTION_MUSIC_LOOP_MODE = "com.donghocat.app.ACTION_MUSIC_LOOP_MODE"
        const val ACTION_SET_CHIME = "com.donghocat.app.ACTION_SET_CHIME"

        const val ACTION_STATE_CHANGED = "com.donghocat.app.ACTION_STATE_CHANGED"
        const val EXTRA_END_TIME_MS = "end_time_ms"
        const val EXTRA_REMAINING_SEC = "remaining_sec"
        const val EXTRA_TOTAL_SEC = "total_sec"
        const val EXTRA_LABEL = "label"
        const val EXTRA_DEC_PLACES = "dec_places"
        const val EXTRA_PCT_REVERSE = "pct_reverse"
        const val EXTRA_VOLUME = "volume"
        const val EXTRA_AUTO_FOLLOW = "auto_follow"
        const val EXTRA_LOOP_MODE = "loop_mode"
        const val EXTRA_TRACK_ID = "track_id"
        const val EXTRA_AUTO_PLAY = "auto_play"
        const val EXTRA_CHIME = "chime"
        const val EXTRA_FROM_NOTIF = "from_notif"
        const val EXTRA_STATE_JSON = "state_json"
        const val EXTRA_MUSIC_JSON = "music_json"

        @Volatile
        var isTimerActive: Boolean = false
        @Volatile
        var currentRunning: Boolean = false
        @Volatile
        var currentCompleted: Boolean = false
        @Volatile
        var currentEndTimeMs: Long = 0L
        @Volatile
        var currentRemainingSec: Double = 60.0
        @Volatile
        var currentTotalSec: Double = 60.0
        @Volatile
        var currentMusicPlaying: Boolean = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var notificationManager: NotificationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var timerLabel: String = ""
    private var decPlaces: Int = 5
    private var pctReverse: Boolean = false
    private var chimeEnabled: Boolean = true

    private var mediaPlayer: MediaPlayer? = null
    private var loadedTrackId: String = ""
    private var musicPrepared: Boolean = false
    private var wantMusicPlaying: Boolean = false
    private var musicVolume: Int = 65
    private var musicAutoFollow: Boolean = true
    private var musicLoopMode: String = "single"
    private var completionAlertFiredForRun: Boolean = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isTimerActive || !currentRunning) return
            val remMs = currentEndTimeMs - System.currentTimeMillis()
            if (remMs <= 0L) {
                finishTimerFromService()
                return
            }
            currentRemainingSec = remMs / 1000.0
            updateOngoingNotification()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannels()
        MusicLibraryStore.migrateLegacyIfNeeded(this)
        loadPrefs()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        loadPrefs()
        val action = intent?.action ?: return START_NOT_STICKY
        val fromNotif = intent.getBooleanExtra(EXTRA_FROM_NOTIF, false)

        when (action) {
            ACTION_START -> {
                currentEndTimeMs = intent.getLongExtra(EXTRA_END_TIME_MS, System.currentTimeMillis() + 60_000L)
                currentTotalSec = max(1.0, intent.getDoubleExtra(EXTRA_TOTAL_SEC, 60.0))
                currentRemainingSec = max(0.0, (currentEndTimeMs - System.currentTimeMillis()) / 1000.0)
                timerLabel = intent.getStringExtra(EXTRA_LABEL) ?: ""
                decPlaces = intent.getIntExtra(EXTRA_DEC_PLACES, 5)
                pctReverse = intent.getBooleanExtra(EXTRA_PCT_REVERSE, false)
                isTimerActive = true
                currentRunning = true
                currentCompleted = false
                completionAlertFiredForRun = false
                notificationManager?.cancel(NOTIF_DONE_ID)

                acquireWakeLock()
                ensureForeground()
                if (musicAutoFollow && MusicLibraryStore.getActiveTrack(this) != null) {
                    playMusicInternal()
                }
                startTicking()
                if (fromNotif) broadcastTimerState(stopped = false)
            }

            ACTION_PAUSE -> {
                if (intent.hasExtra(EXTRA_REMAINING_SEC)) {
                    currentRemainingSec = max(0.0, intent.getDoubleExtra(EXTRA_REMAINING_SEC, currentRemainingSec))
                } else if (currentRunning && currentEndTimeMs > 0L) {
                    currentRemainingSec = max(0.0, (currentEndTimeMs - System.currentTimeMillis()) / 1000.0)
                }
                if (intent.hasExtra(EXTRA_TOTAL_SEC)) {
                    currentTotalSec = max(1.0, intent.getDoubleExtra(EXTRA_TOTAL_SEC, currentTotalSec))
                }
                if (intent.hasExtra(EXTRA_LABEL)) timerLabel = intent.getStringExtra(EXTRA_LABEL) ?: ""
                if (intent.hasExtra(EXTRA_DEC_PLACES)) decPlaces = intent.getIntExtra(EXTRA_DEC_PLACES, decPlaces)
                if (intent.hasExtra(EXTRA_PCT_REVERSE)) pctReverse = intent.getBooleanExtra(EXTRA_PCT_REVERSE, pctReverse)

                isTimerActive = true
                currentRunning = false
                currentCompleted = false
                handler.removeCallbacks(tickRunnable)
                releaseWakeLock()

                if (musicAutoFollow) {
                    pauseMusicInternal()
                }
                ensureForeground()
                if (fromNotif) broadcastTimerState(stopped = false)
            }

            ACTION_RESUME -> {
                if (!isTimerActive) {
                    currentTotalSec = max(1.0, currentTotalSec)
                    currentRemainingSec = currentTotalSec
                }
                if (currentRemainingSec <= 0.1) {
                    currentRemainingSec = currentTotalSec
                }
                currentEndTimeMs = System.currentTimeMillis() + (currentRemainingSec * 1000.0).toLong()
                isTimerActive = true
                currentRunning = true
                currentCompleted = false
                completionAlertFiredForRun = false
                notificationManager?.cancel(NOTIF_DONE_ID)

                acquireWakeLock()
                ensureForeground()
                if (musicAutoFollow && MusicLibraryStore.getActiveTrack(this) != null) {
                    playMusicInternal()
                }
                startTicking()
                broadcastTimerState(stopped = false)
            }

            ACTION_RESET -> {
                currentTotalSec = max(1.0, currentTotalSec)
                currentRemainingSec = currentTotalSec
                currentEndTimeMs = System.currentTimeMillis() + (currentTotalSec * 1000.0).toLong()
                isTimerActive = true
                currentRunning = true
                currentCompleted = false
                completionAlertFiredForRun = false
                notificationManager?.cancel(NOTIF_DONE_ID)

                acquireWakeLock()
                ensureForeground()
                if (musicAutoFollow && MusicLibraryStore.getActiveTrack(this) != null) {
                    playMusicInternal()
                }
                startTicking()
                broadcastTimerState(stopped = false)
            }

            ACTION_CANCEL_TIMER -> {
                // Hủy bộ đếm cũ im lặng khi người dùng đổi thời gian trong WebView
                isTimerActive = false
                currentRunning = false
                currentCompleted = false
                handler.removeCallbacks(tickRunnable)
                releaseWakeLock()
                notificationManager?.cancel(NOTIF_DONE_ID)
                if (musicAutoFollow) {
                    pauseMusicInternal()
                }
                if (currentMusicPlaying) {
                    ensureForeground()
                } else {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
            }

            ACTION_COMPLETE -> {
                if (intent.hasExtra(EXTRA_LABEL)) timerLabel = intent.getStringExtra(EXTRA_LABEL) ?: timerLabel
                finishTimerFromService()
            }

            ACTION_UPDATE_META -> {
                timerLabel = intent.getStringExtra(EXTRA_LABEL) ?: timerLabel
                decPlaces = intent.getIntExtra(EXTRA_DEC_PLACES, decPlaces)
                pctReverse = intent.getBooleanExtra(EXTRA_PCT_REVERSE, pctReverse)
                if (isTimerActive || currentMusicPlaying) {
                    updateOngoingNotification()
                }
            }

            ACTION_SET_CHIME -> {
                chimeEnabled = intent.getBooleanExtra(EXTRA_CHIME, chimeEnabled)
                MusicLibraryStore.setChimeEnabled(this, chimeEnabled)
            }

            ACTION_MUSIC_RELOAD -> {
                loadPrefs()
                val active = MusicLibraryStore.getActiveTrack(this)
                if (active == null) {
                    releaseMediaPlayer()
                } else if (active.id != loadedTrackId) {
                    val shouldKeepPlaying = currentMusicPlaying || (musicAutoFollow && isTimerActive && currentRunning)
                    releaseMediaPlayer()
                    wantMusicPlaying = shouldKeepPlaying
                    prepareMediaPlayer(active)
                    if (shouldKeepPlaying) ensureForeground()
                }
                broadcastMusicState()
                if (isTimerActive || currentMusicPlaying) updateOngoingNotification()
            }

            ACTION_MUSIC_SELECT -> {
                val trackId = intent.getStringExtra(EXTRA_TRACK_ID) ?: ""
                val autoPlay = intent.getBooleanExtra(EXTRA_AUTO_PLAY, true)
                val tracks = MusicLibraryStore.loadTracks(this)
                val chosen = tracks.firstOrNull { it.id == trackId }
                if (chosen != null) {
                    MusicLibraryStore.setActiveTrackId(this, chosen.id)
                    if (chosen.id != loadedTrackId || mediaPlayer == null) {
                        releaseMediaPlayer()
                        wantMusicPlaying = autoPlay
                        prepareMediaPlayer(chosen)
                        if (autoPlay) {
                            currentMusicPlaying = true
                            ensureForeground()
                        }
                    } else if (autoPlay) {
                        playMusicInternal()
                        ensureForeground()
                    }
                }
                broadcastMusicState()
                if (isTimerActive || currentMusicPlaying) updateOngoingNotification()
            }

            ACTION_MUSIC_NEXT -> {
                advanceToNextTrack(autoPlay = true)
            }

            ACTION_MUSIC_PLAY -> {
                if (MusicLibraryStore.getActiveTrack(this) != null) {
                    playMusicInternal()
                    ensureForeground()
                }
                broadcastMusicState()
                if (isTimerActive || currentMusicPlaying) updateOngoingNotification()
            }

            ACTION_MUSIC_PAUSE -> {
                pauseMusicInternal()
                broadcastMusicState()
                if (isTimerActive) {
                    updateOngoingNotification()
                } else {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
            }

            ACTION_MUSIC_DELETE -> {
                val trackId = intent.getStringExtra(EXTRA_TRACK_ID) ?: ""
                val wasPlaying = currentMusicPlaying
                val (remainingTracks, wasActive) = MusicLibraryStore.deleteTrack(this, trackId)
                if (wasActive || trackId == loadedTrackId) {
                    releaseMediaPlayer()
                    val nextTrack = remainingTracks.firstOrNull()
                    if (wasPlaying && nextTrack != null) {
                        wantMusicPlaying = true
                        prepareMediaPlayer(nextTrack)
                        currentMusicPlaying = true
                    }
                }
                broadcastMusicState()
                if (isTimerActive || currentMusicPlaying) {
                    updateOngoingNotification()
                } else {
                    stopServiceCleanly()
                    return START_NOT_STICKY
                }
            }

            ACTION_MUSIC_VOLUME -> {
                musicVolume = intent.getIntExtra(EXTRA_VOLUME, musicVolume).coerceIn(0, 100)
                MusicLibraryStore.setVolume(this, musicVolume)
                applyPlayerVolume()
                broadcastMusicState()
            }

            ACTION_MUSIC_AUTO_FOLLOW -> {
                musicAutoFollow = intent.getBooleanExtra(EXTRA_AUTO_FOLLOW, musicAutoFollow)
                MusicLibraryStore.setAutoFollow(this, musicAutoFollow)
                broadcastMusicState()
            }

            ACTION_MUSIC_LOOP_MODE -> {
                val mode = intent.getStringExtra(EXTRA_LOOP_MODE) ?: "single"
                musicLoopMode = if (mode == "all") "all" else "single"
                MusicLibraryStore.setLoopMode(this, musicLoopMode)
                applyLoopingBehavior()
                broadcastMusicState()
            }

            ACTION_STOP -> {
                isTimerActive = false
                currentRunning = false
                currentCompleted = false
                handler.removeCallbacks(tickRunnable)
                releaseWakeLock()
                pauseMusicInternal()
                notificationManager?.cancel(NOTIF_DONE_ID)
                if (fromNotif) {
                    broadcastTimerState(stopped = true)
                }
                stopServiceCleanly()
                return START_NOT_STICKY
            }
        }

        return START_STICKY
    }

    private fun advanceToNextTrack(autoPlay: Boolean) {
        val tracks = MusicLibraryStore.loadTracks(this)
        if (tracks.isEmpty()) {
            releaseMediaPlayer()
            broadcastMusicState()
            return
        }
        val activeId = MusicLibraryStore.getActiveTrackId(this)
        val idx = tracks.indexOfFirst { it.id == activeId }
        val nextTrack = tracks[(if (idx >= 0) idx + 1 else 0) % tracks.size]
        MusicLibraryStore.setActiveTrackId(this, nextTrack.id)
        releaseMediaPlayer()
        wantMusicPlaying = autoPlay
        prepareMediaPlayer(nextTrack)
        if (autoPlay) {
            currentMusicPlaying = true
            ensureForeground()
        }
        broadcastMusicState()
        if (isTimerActive || currentMusicPlaying) updateOngoingNotification()
    }

    private fun finishTimerFromService() {
        handler.removeCallbacks(tickRunnable)
        releaseWakeLock()
        currentRemainingSec = 0.0
        currentRunning = false
        currentCompleted = true
        isTimerActive = false

        if (musicAutoFollow) {
            pauseMusicInternal()
        }

        if (!completionAlertFiredForRun) {
            completionAlertFiredForRun = true
            if (chimeEnabled) {
                triggerDoneAlert()
            }
            showDoneNotification()
        }

        broadcastTimerState(stopped = false)

        if (!currentMusicPlaying) {
            stopServiceCleanly()
        } else {
            updateOngoingNotification()
        }
    }

    private fun startTicking() {
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    private fun loadPrefs() {
        musicVolume = MusicLibraryStore.getVolume(this)
        musicAutoFollow = MusicLibraryStore.getAutoFollow(this)
        musicLoopMode = MusicLibraryStore.getLoopMode(this)
        chimeEnabled = MusicLibraryStore.getChimeEnabled(this)
    }

    private fun shouldLoopSingleTrack(): Boolean {
        val count = MusicLibraryStore.loadTracks(this).size
        return musicLoopMode == "single" || count <= 1
    }

    private fun applyLoopingBehavior() {
        try {
            mediaPlayer?.isLooping = shouldLoopSingleTrack()
        } catch (_: Exception) {}
    }

    private fun prepareMediaPlayer(track: SavedTrack) {
        val f = MusicLibraryStore.getTrackFile(this, track)
        if (!f.exists() || f.length() == 0L) return
        try {
            releaseMediaPlayer()
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.isLooping = shouldLoopSingleTrack()
            FileInputStream(f).use { fis ->
                mp.setDataSource(fis.fd)
            }
            mp.setOnPreparedListener {
                musicPrepared = true
                applyPlayerVolume()
                applyLoopingBehavior()
                if (wantMusicPlaying) {
                    try {
                        it.start()
                        currentMusicPlaying = true
                    } catch (_: Exception) {
                        currentMusicPlaying = false
                    }
                    broadcastMusicState()
                    if (isTimerActive || currentMusicPlaying) updateOngoingNotification()
                }
            }
            mp.setOnCompletionListener {
                if (wantMusicPlaying && musicLoopMode == "all" && MusicLibraryStore.loadTracks(this).size > 1) {
                    advanceToNextTrack(autoPlay = true)
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                musicPrepared = false
                currentMusicPlaying = false
                wantMusicPlaying = false
                loadedTrackId = ""
                broadcastMusicState()
                true
            }
            mediaPlayer = mp
            loadedTrackId = track.id
            musicPrepared = false
            mp.prepareAsync()
        } catch (_: Exception) {
            releaseMediaPlayer()
            currentMusicPlaying = false
            wantMusicPlaying = false
        }
    }

    private fun playMusicInternal() {
        val track = MusicLibraryStore.getActiveTrack(this) ?: return
        wantMusicPlaying = true
        if (mediaPlayer == null || loadedTrackId != track.id) {
            prepareMediaPlayer(track)
            currentMusicPlaying = true
            broadcastMusicState()
            return
        }
        if (musicPrepared) {
            try {
                applyPlayerVolume()
                applyLoopingBehavior()
                if (mediaPlayer?.isPlaying == false) {
                    mediaPlayer?.start()
                }
                currentMusicPlaying = true
            } catch (_: Exception) {
                prepareMediaPlayer(track)
            }
        }
        broadcastMusicState()
    }

    private fun pauseMusicInternal() {
        wantMusicPlaying = false
        currentMusicPlaying = false
        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        } catch (_: Exception) {}
        broadcastMusicState()
    }

    private fun applyPlayerVolume() {
        val v = (musicVolume / 100f).coerceIn(0f, 1f)
        try {
            mediaPlayer?.setVolume(v, v)
        } catch (_: Exception) {}
    }

    private fun releaseMediaPlayer() {
        musicPrepared = false
        currentMusicPlaying = false
        loadedTrackId = ""
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DongHoCat::TimerLock")
                wakeLock?.setReferenceCounted(false)
            }
            val timeoutMs = max(60_000L, (currentRemainingSec * 1000.0).toLong() + 30_000L)
            wakeLock?.acquire(min(timeoutMs, 24L * 3600L * 1000L))
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {}
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val timerChannel = NotificationChannel(
                CHANNEL_TIMER_ID,
                "Đồng hồ cát đang chạy",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiển thị thanh đếm ngược và điều khiển nhạc nền"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val doneChannel = NotificationChannel(
                CHANNEL_DONE_ID,
                "Báo hết giờ đồng hồ cát",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo và chuông khi cát chảy đầy 100%"
                enableVibration(true)
                setSound(soundUri, audioAttr)
            }

            notificationManager?.createNotificationChannel(timerChannel)
            notificationManager?.createNotificationChannel(doneChannel)
        }
    }

    private fun ensureForeground() {
        val notif = buildOngoingNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_TIMER_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_TIMER_ID, notif)
            }
        } catch (_: Exception) {
            notificationManager?.notify(NOTIF_TIMER_ID, notif)
        }
    }

    private fun updateOngoingNotification() {
        notificationManager?.notify(NOTIF_TIMER_ID, buildOngoingNotification())
    }

    private fun buildOngoingNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val displayTitleBase = if (timerLabel.isNotBlank()) timerLabel else "Đồng hồ cát"
        val progress = if (currentTotalSec > 0.0) {
            (1.0 - (currentRemainingSec / currentTotalSec)).coerceIn(0.0, 1.0)
        } else 1.0

        val pctStr = formatPercent(progress)
        val timeStr = formatTime(currentRemainingSec)
        val activeTrackName = MusicLibraryStore.getActiveTrack(this)?.name ?: ""

        val builder = NotificationCompat.Builder(this, CHANNEL_TIMER_ID)
            .setSmallIcon(R.drawable.ic_stat_hourglass)
            .setContentIntent(contentPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (isTimerActive) {
            val statusSuffix = if (currentRunning) "" else " (Tạm dừng)"
            builder.setContentTitle("$displayTitleBase · $pctStr$statusSuffix")
            val musicTail = if (currentMusicPlaying && activeTrackName.isNotBlank()) " · ♫ $activeTrackName" else ""
            builder.setContentText("Còn lại $timeStr$musicTail")
            builder.setProgress(1000, (progress * 1000.0).toInt().coerceIn(0, 1000), false)

            if (currentRunning && currentEndTimeMs > System.currentTimeMillis()) {
                builder.setWhen(currentEndTimeMs)
                builder.setShowWhen(true)
                builder.setUsesChronometer(true)
                builder.setChronometerCountDown(true)
            } else {
                builder.setUsesChronometer(false)
                builder.setShowWhen(false)
            }

            if (currentRunning) {
                builder.addAction(
                    R.drawable.ic_notif_pause,
                    "Tạm dừng",
                    servicePendingIntent(ACTION_PAUSE, 11)
                )
            } else {
                builder.addAction(
                    R.drawable.ic_notif_play,
                    "Tiếp tục",
                    servicePendingIntent(ACTION_RESUME, 12)
                )
            }
            builder.addAction(
                R.drawable.ic_notif_reset,
                "Lật lại",
                servicePendingIntent(ACTION_RESET, 13)
            )
            builder.addAction(
                R.drawable.ic_notif_close,
                "Tắt",
                servicePendingIntent(ACTION_STOP, 14)
            )
        } else {
            builder.setContentTitle("Đang phát nhạc nền")
            builder.setContentText(activeTrackName.ifBlank { "Nhạc nền đồng hồ cát" })
            builder.addAction(
                R.drawable.ic_notif_pause,
                "Tạm dừng",
                servicePendingIntent(ACTION_MUSIC_PAUSE, 15)
            )
            builder.addAction(
                R.drawable.ic_notif_close,
                "Tắt",
                servicePendingIntent(ACTION_STOP, 16)
            )
        }

        return builder.build()
    }

    private fun showDoneNotification() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            20,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val displayTitleBase = if (timerLabel.isNotBlank()) timerLabel else "Đồng hồ cát"
        val doneNotif = NotificationCompat.Builder(this, CHANNEL_DONE_ID)
            .setSmallIcon(R.drawable.ic_stat_hourglass)
            .setContentTitle("$displayTitleBase · 100%")
            .setContentText("Cát đã chảy đầy! Nhấn để mở hoặc lật lại.")
            .setContentIntent(contentPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                R.drawable.ic_notif_reset,
                "Lật lại",
                servicePendingIntent(ACTION_RESET, 21)
            )
            .build()

        notificationManager?.notify(NOTIF_DONE_ID, doneNotif)
    }

    private fun triggerDoneAlert() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            ringtone?.play()
        } catch (_: Exception) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0, 280, 140, 280, 140, 420), -1)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 280, 140, 280, 140, 420), -1)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(longArrayOf(0, 280, 140, 280), -1)
                }
            }
        } catch (_: Exception) {}
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val i = Intent(this, TimerForegroundService::class.java).apply {
            this.action = action
            putExtra(EXTRA_FROM_NOTIF, true)
        }
        return PendingIntent.getService(
            this,
            reqCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun stopServiceCleanly() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun broadcastTimerState(stopped: Boolean) {
        val obj = JSONObject().apply {
            put("active", isTimerActive || currentCompleted)
            put("running", currentRunning)
            put("completed", currentCompleted)
            put("stopped", stopped)
            put("endTimeMs", currentEndTimeMs)
            put("remainingSec", currentRemainingSec)
            put("totalDurationSec", currentTotalSec)
        }
        val intent = Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATE_JSON, obj.toString())
        }
        sendBroadcast(intent)
    }

    private fun broadcastMusicState() {
        val json = MusicLibraryStore.buildStatusJson(this, currentMusicPlaying)
        val intent = Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_MUSIC_JSON, json)
        }
        sendBroadcast(intent)
    }

    private fun formatTime(sec: Double): String {
        val s = max(0L, ceil(sec).toLong())
        val d = s / 86400L
        val h = (s % 86400L) / 3600L
        val m = (s % 3600L) / 60L
        val r = s % 60L
        return when {
            d > 0L -> String.format(Locale.US, "%d ngày %02d:%02d:%02d", d, h, m, r)
            currentTotalSec >= 3600.0 || h > 0L -> String.format(Locale.US, "%02d:%02d:%02d", h, m, r)
            else -> String.format(Locale.US, "%02d:%02d", m, r)
        }
    }

    private fun formatPercent(progress: Double): String {
        val clamped = progress.coerceIn(0.0, 1.0)
        return if (!pctReverse) {
            if (clamped >= 1.0) "100%"
            else when (decPlaces) {
                5 -> {
                    val pct = min(99.99999, 0.00001 + clamped * (100.0 - 0.00001))
                    String.format(Locale.US, "%.5f%%", pct)
                }
                2 -> String.format(Locale.US, "%.2f%%", min(99.99, clamped * 100.0))
                else -> "${min(99, floor(clamped * 100.0).toInt())}%"
            }
        } else {
            if (clamped >= 1.0) "0%"
            else {
                val rem = max(0.0, (1.0 - clamped) * 100.0)
                when (decPlaces) {
                    5 -> if (clamped <= 0.0) "100%" else String.format(Locale.US, "%.5f%%", min(99.99999, rem))
                    2 -> if (clamped <= 0.0) "100%" else String.format(Locale.US, "%.2f%%", min(99.99, rem))
                    else -> "${ceil(rem).toInt()}%"
                }
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        releaseWakeLock()
        releaseMediaPlayer()
        super.onDestroy()
    }
}
