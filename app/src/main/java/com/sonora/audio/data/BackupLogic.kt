package com.sonora.audio.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup / restore (Phase 8): playlists, favorites and EQ presets as
 * one JSON document, exported / imported via SAF. Pure org.json work —
 * unit-tested with a round-trip on the JVM (real org.json jar) and on
 * Android (framework org.json).
 */
object BackupLogic {

    data class BackupPlaylist(val name: String, val trackIds: List<String>)

    data class BackupData(
        val playlists: List<BackupPlaylist> = emptyList(),
        val favoriteIds: List<String> = emptyList(),
        val eqPresets: List<EqPreset> = emptyList(),
        val currentEq: EqPreset? = null,
    )

    fun buildBackup(data: BackupData): String {
        val root = JSONObject()
        root.put("app", "sonora-pro")
        root.put("version", 1)
        val pls = JSONArray()
        data.playlists.forEach { p ->
            pls.put(JSONObject().apply {
                put("name", p.name)
                put("trackIds", JSONArray(p.trackIds))
            })
        }
        root.put("playlists", pls)
        root.put("favorites", JSONArray(data.favoriteIds))
        val presets = JSONArray()
        data.eqPresets.forEach { presets.put(eqPresetToJson(it)) }
        root.put("eqPresets", presets)
        data.currentEq?.let { root.put("currentEq", eqPresetToJson(it)) }
        return root.toString(2)
    }

    /** Parses a backup document; returns null for anything that is not a Sonora backup. */
    fun parseBackup(text: String): BackupData? {
        return try {
            val root = JSONObject(text)
            val app = root.optString("app")
            if (app != "sonora-pro" && app != "sonora-audio") return null
            val playlists = ArrayList<BackupPlaylist>()
            val pls = root.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until pls.length()) {
                val p = pls.getJSONObject(i)
                val ids = ArrayList<String>()
                val arr = p.optJSONArray("trackIds") ?: JSONArray()
                for (j in 0 until arr.length()) ids += arr.getString(j)
                playlists += BackupPlaylist(p.optString("name"), ids)
            }
            val favorites = ArrayList<String>()
            val favs = root.optJSONArray("favorites") ?: JSONArray()
            for (i in 0 until favs.length()) favorites += favs.getString(i)
            val presets = ArrayList<EqPreset>()
            val parr = root.optJSONArray("eqPresets") ?: JSONArray()
            for (i in 0 until parr.length()) {
                eqPresetFromJson(parr.getJSONObject(i))?.let { presets += it }
            }
            val currentEq = root.optJSONObject("currentEq")?.let { eqPresetFromJson(it) }
            BackupData(playlists, favorites, presets, currentEq)
        } catch (_: Throwable) {
            null
        }
    }

    fun eqPresetToJson(p: EqPreset): JSONObject = JSONObject().apply {
        put("name", p.name)
        put("isBuiltIn", p.isBuiltIn)
        put("bandGainsDb", JSONArray(p.bandGainsDb.map { it.toDouble() }))
        put("preampDb", p.preampDb.toDouble())
        put("bassBoost", p.bassBoost)
        put("virtualizer", p.virtualizer)
    }

    fun eqPresetFromJson(j: JSONObject): EqPreset? {
        val name = j.optString("name")
        if (name.isBlank()) return null
        val gains = ArrayList<Float>()
        val arr = j.optJSONArray("bandGainsDb") ?: JSONArray()
        for (i in 0 until arr.length()) gains += arr.optDouble(i, 0.0).toFloat()
        while (gains.size < 10) gains += 0f
        return EqPreset(
            id = 0L,
            name = name,
            isBuiltIn = false,
            bandGainsDb = gains.take(10).map { it.coerceIn(DspLogic.MIN_GAIN_DB, DspLogic.MAX_GAIN_DB) },
            preampDb = j.optDouble("preampDb", 0.0).toFloat(),
            bassBoost = j.optInt("bassBoost", 0).coerceIn(0, 100),
            virtualizer = j.optInt("virtualizer", 0).coerceIn(0, 100),
        )
    }
}
