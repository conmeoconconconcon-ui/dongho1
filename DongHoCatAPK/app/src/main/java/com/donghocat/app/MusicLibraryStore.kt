package com.donghocat.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedTrack(
    val id: String,
    val name: String,
    val fileName: String
)

object MusicLibraryStore {
    const val PREFS_NAME = "dong_ho_cat_prefs"
    const val MUSIC_DIR_NAME = "saved_music"
    const val LEGACY_MUSIC_FILE = "bg_music_track"
    const val LEGACY_MUSIC_NAME_KEY = "music_display_name"

    const val KEY_TRACKS_JSON = "saved_music_tracks_v2"
    const val KEY_ACTIVE_TRACK_ID = "active_music_track_id_v2"
    const val KEY_MUSIC_VOLUME = "music_volume"
    const val KEY_MUSIC_AUTO_FOLLOW = "music_auto_follow"
    const val KEY_MUSIC_LOOP_MODE = "music_loop_mode"
    const val KEY_CHIME_ENABLED = "chime_enabled"

    fun getMusicDir(context: Context): File {
        val dir = File(context.filesDir, MUSIC_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @Synchronized
    fun migrateLegacyIfNeeded(context: Context) {
        val legacyFile = File(context.filesDir, LEGACY_MUSIC_FILE)
        if (!legacyFile.exists() || legacyFile.length() <= 0L) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacyName = prefs.getString(LEGACY_MUSIC_NAME_KEY, "Nhạc nền đã lưu") ?: "Nhạc nền đã lưu"
        val id = "trk_legacy_" + System.currentTimeMillis()
        val destFileName = "$id.audio"
        val destFile = File(getMusicDir(context), destFileName)
        try {
            legacyFile.copyTo(destFile, overwrite = true)
            legacyFile.delete()
            val tracks = loadTracks(context).toMutableList()
            tracks.add(SavedTrack(id, legacyName, destFileName))
            saveTracks(context, tracks)
            if (getActiveTrackId(context).isBlank()) {
                setActiveTrackId(context, id)
            }
            prefs.edit().remove(LEGACY_MUSIC_NAME_KEY).commit()
        } catch (_: Exception) {}
    }

    @Synchronized
    fun loadTracks(context: Context): List<SavedTrack> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TRACKS_JSON, "[]") ?: "[]"
        val dir = getMusicDir(context)
        val result = mutableListOf<SavedTrack>()
        var changed = false
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val name = obj.optString("name", "")
                val fileName = obj.optString("fileName", "")
                if (id.isNotBlank() && fileName.isNotBlank()) {
                    val f = File(dir, fileName)
                    if (f.exists() && f.length() > 0L) {
                        result.add(SavedTrack(id, name.ifBlank { "Nhạc nền" }, fileName))
                    } else {
                        changed = true
                    }
                } else {
                    changed = true
                }
            }
        } catch (_: Exception) {}

        if (changed) {
            saveTracks(context, result)
        }
        return result
    }

    @Synchronized
    fun saveTracks(context: Context, tracks: List<SavedTrack>) {
        val arr = JSONArray()
        tracks.forEach { t ->
            val obj = JSONObject().apply {
                put("id", t.id)
                put("name", t.name)
                put("fileName", t.fileName)
            }
            arr.put(obj)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRACKS_JSON, arr.toString())
            .commit()
    }

    @Synchronized
    fun addTrack(context: Context, track: SavedTrack): List<SavedTrack> {
        val tracks = loadTracks(context).toMutableList()
        tracks.add(track)
        saveTracks(context, tracks)
        return tracks
    }

    @Synchronized
    fun deleteTrack(context: Context, trackId: String): Pair<List<SavedTrack>, Boolean> {
        val tracks = loadTracks(context).toMutableList()
        val removed = tracks.firstOrNull { it.id == trackId }
        if (removed != null) {
            val f = File(getMusicDir(context), removed.fileName)
            if (f.exists()) f.delete()
            tracks.removeAll { it.id == trackId }
            saveTracks(context, tracks)
        }
        val wasActive = getActiveTrackId(context) == trackId
        if (wasActive) {
            val nextId = tracks.firstOrNull()?.id ?: ""
            setActiveTrackId(context, nextId)
        }
        return Pair(tracks, wasActive)
    }

    fun getActiveTrackId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_ACTIVE_TRACK_ID, "") ?: ""
        val tracks = loadTracks(context)
        if (tracks.isEmpty()) return ""
        return if (tracks.any { it.id == saved }) saved else {
            val first = tracks.first().id
            setActiveTrackId(context, first)
            first
        }
    }

    fun setActiveTrackId(context: Context, trackId: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE_TRACK_ID, trackId)
            .commit()
    }

    fun getActiveTrack(context: Context): SavedTrack? {
        val tracks = loadTracks(context)
        if (tracks.isEmpty()) return null
        val activeId = getActiveTrackId(context)
        return tracks.firstOrNull { it.id == activeId } ?: tracks.first()
    }

    fun getTrackFile(context: Context, track: SavedTrack): File {
        return File(getMusicDir(context), track.fileName)
    }

    fun getVolume(context: Context): Int {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_MUSIC_VOLUME, 65).coerceIn(0, 100)
    }

    fun setVolume(context: Context, vol: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_MUSIC_VOLUME, vol.coerceIn(0, 100))
            .apply()
    }

    fun getAutoFollow(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_MUSIC_AUTO_FOLLOW, true)
    }

    fun setAutoFollow(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_MUSIC_AUTO_FOLLOW, enabled)
            .apply()
    }

    fun getLoopMode(context: Context): String {
        val v = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MUSIC_LOOP_MODE, "single") ?: "single"
        return if (v == "all") "all" else "single"
    }

    fun setLoopMode(context: Context, mode: String) {
        val clean = if (mode == "all") "all" else "single"
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_MUSIC_LOOP_MODE, clean)
            .apply()
    }

    fun getChimeEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CHIME_ENABLED, true)
    }

    fun setChimeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_CHIME_ENABLED, enabled)
            .apply()
    }

    fun buildStatusJson(context: Context, playing: Boolean): String {
        migrateLegacyIfNeeded(context)
        val tracks = loadTracks(context)
        val activeId = getActiveTrackId(context)
        val arr = JSONArray()
        tracks.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("name", t.name)
            })
        }
        val obj = JSONObject().apply {
            put("tracks", arr)
            put("activeId", activeId)
            put("hasFile", tracks.isNotEmpty())
            put("playing", playing && tracks.isNotEmpty())
            put("volume", getVolume(context))
            put("autoFollow", getAutoFollow(context))
            put("loopMode", getLoopMode(context))
        }
        return obj.toString()
    }
}
