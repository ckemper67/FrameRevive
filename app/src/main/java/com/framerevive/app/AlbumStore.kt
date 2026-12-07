package com.framerevive.app

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * One shared album as the frame keeps it, in memory and on disk. [id] names its file ([AlbumStore.fileName]) and never changes, so removing
 * another album does not rename this one. [itemCount] is the size Google gave at the last read (-1 when unknown): a check that sees another
 * size starts a read. [sourceId] is the album id the retired signed-in reader needs; a shared link carries "shared". [weight] is how much
 * more often its photos are drawn than another album's (see [AlbumWeights]).
 */
data class SavedAlbum(val id: String, val link: String, val title: String, val photos: List<FramePhoto>, val share: ShareLink? = null,
                      val itemCount: Int = -1, val syncedAt: Long = 0, val weight: Double = 1.0, val sourceId: String = "shared")

/**
 * Where the albums are kept: one JSON file each. The album the frame had before there were several keeps its old file, `album.json`, and its old
 * contents, so an update needs no copy and no new read, and an older build still reads it. Others are `album-<id>.json`.
 */
object AlbumStore {
    /** The id of the album kept in `album.json`. */
    const val LEGACY = "legacy"
    private val FILE = Regex("album-([A-Za-z0-9]+)\\.json")

    fun fileName(id: String) = if (id == LEGACY) "album.json" else "album-$id.json"

    /** The album id a file name stands for, or null when it is not an album file. */
    fun idOf(fileName: String): String? = if (fileName == "album.json") LEGACY else FILE.matchEntire(fileName)?.groupValues?.get(1)

    /**
     * The albums to play, in order, given the album files found ([files], as ids) and the saved order ([indexed], null when there is none yet).
     * The saved order wins; a file it does not mention comes after, the legacy album first and the others by id, so nothing found on disk is
     * ever dropped; an id with no file is left out.
     */
    fun order(files: Set<String>, indexed: List<String>?): List<String> {
        val listed = indexed.orEmpty().filter { it in files }.distinct()
        val rest = files.filter { it !in listed }.sortedWith(compareBy({ it != LEGACY }, { it }))
        return listed + rest
    }

    /** The play order as the file that keeps it holds it: one album id per line. */
    fun orderText(ids: List<String>): String = ids.joinToString("") { "$it\n" }
    fun parseOrder(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Reads an album file. A file written before sizes were kept has no `itemCount`: it falls back to [recordedCount] (the size the old build kept
     * in its preferences), then to the number of photos, so the first start after an update sees no change and reads nothing.
     */
    fun parse(text: String, id: String, recordedCount: Int? = null): SavedAlbum {
        val json = JSONObject(text)
        val rows = json.getJSONArray("photos")
        val photos = (0 until rows.length()).map { PhotoJson.read(rows.getJSONObject(it)) }
        val count = if (json.has("itemCount")) json.getInt("itemCount") else recordedCount ?: photos.size
        return SavedAlbum(id, json.optString("sharedLink"), json.optString("title", "Your photo frame"), photos,
            json.optString("shareBase").takeIf { it.isNotBlank() }?.let { ShareLink(it, json.optString("shareKey")) },
            count, json.optLong("syncedAt"), json.optDouble("weight", 1.0), json.optString("albumId", "shared"))
    }

    /** The file's contents. The old fields keep their old names and meaning, so a build before this one can still read the legacy album. */
    fun toJson(album: SavedAlbum): JSONObject {
        val rows = JSONArray()
        album.photos.forEach { rows.put(PhotoJson.write(it, withDiscovered = true)) }
        return JSONObject().put("albumId", album.sourceId).put("title", album.title).put("sharedLink", album.link).put("photos", rows)
            .put("syncedAt", album.syncedAt).put("shareBase", album.share?.base.orEmpty()).put("shareKey", album.share?.key.orEmpty())
            .put("itemCount", album.itemCount).put("weight", album.weight)
    }

    /** Every album file in [dir] that reads, in the order of [order]. A file that does not read is skipped and left where it is. */
    fun loadAll(dir: File, indexed: List<String>?, recordedCount: (String) -> Int?): List<SavedAlbum> {
        val files = dir.list().orEmpty().mapNotNull { idOf(it) }.toSet()
        return order(files, indexed).mapNotNull { id -> runCatching { parse(File(dir, fileName(id)).readText(), id, recordedCount(id)) }.getOrNull() }
    }
}
