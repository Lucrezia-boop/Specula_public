package com.lucrezia.specula

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Read-only client of Fotolocale's vault bridge. The bridge is a content
 * provider protected by a signature-level permission, so it answers only to
 * apps signed with the same committed key. When the Specula album is locked
 * and hidden inside Fotolocale, its files leave shared storage entirely; this
 * is the one throughway that keeps them reachable from here.
 */
object FotolocaleBridge {
    const val PACKAGE = "com.lucrezia.fotolocale"
    const val ACTIVITY = "com.lucrezia.fotolocale.MainActivity"
    private val ITEMS: Uri = Uri.parse("content://com.lucrezia.fotolocale.vaultbridge/items")

    fun itemUri(lid: Long): Uri =
        Uri.parse("content://com.lucrezia.fotolocale.vaultbridge/item/$lid")

    data class VaultRow(
        val lid: Long,
        val albumId: String,
        val name: String,
        val dateAddedSec: Long
    )

    private val ALBUMS: Uri = Uri.parse("content://com.lucrezia.fotolocale.vaultbridge/albums")

    /**
     * Album ids currently locked in Fotolocale ("bucket:Specula" when our
     * folder is hidden). null when the bridge is unreachable or predates the
     * albums endpoint, in which case callers must not offer the hide flow.
     */
    fun lockedAlbums(ctx: Context): Set<String>? = try {
        ctx.contentResolver.query(ALBUMS, null, null, null, null)?.use { c ->
            val iAlbum = c.getColumnIndexOrThrow("albumId")
            val out = HashSet<String>()
            while (c.moveToNext()) c.getString(iAlbum)?.let { out.add(it) }
            out
        }
    } catch (e: Exception) {
        null
    }

    /** null means the bridge is unreachable: Fotolocale missing or older than 1.4. */
    fun queryVault(ctx: Context): List<VaultRow>? = try {
        ctx.contentResolver.query(ITEMS, null, null, null, null)?.use { c ->
            val iLid = c.getColumnIndexOrThrow("lid")
            val iAlbum = c.getColumnIndexOrThrow("albumId")
            val iName = c.getColumnIndexOrThrow("name")
            val iDate = c.getColumnIndexOrThrow("dateAddedSec")
            val out = ArrayList<VaultRow>()
            while (c.moveToNext()) {
                out.add(
                    VaultRow(
                        lid = c.getLong(iLid),
                        albumId = c.getString(iAlbum) ?: "",
                        name = c.getString(iName) ?: "",
                        dateAddedSec = c.getLong(iDate)
                    )
                )
            }
            out
        }
    } catch (e: Exception) {
        null
    }
}

object SpeculaLibrary {

    data class Entry(
        val id: String,
        val name: String,
        val uri: String,
        val thumbPath: String,
        val dateMs: Long
    )

    /** Where a gallery entry's video currently lives. */
    enum class EntryState {
        /** Normal: reachable in shared storage (Pictures/Specula or moved elsewhere). */
        DIRECT,

        /** Hidden inside Fotolocale's vault; reachable only through the bridge. */
        VAULTED,

        /**
         * Not reachable and not verifiable: the bridge is unavailable, so the
         * video is most likely locked inside a Fotolocale older than 1.4.
         * Entries in this state are never pruned.
         */
        UNKNOWN
    }

    data class ResolvedEntry(val entry: Entry, val state: EntryState, val vaultLid: Long?)

    fun thumbsDir(ctx: Context): File = File(ctx.filesDir, "specula_thumbs").apply { mkdirs() }
    fun tempDir(ctx: Context): File = File(ctx.filesDir, "temp").apply { mkdirs() }
    private fun indexFile(ctx: Context): File = File(ctx.filesDir, "specula_index.json")

    fun hasReadPermission(ctx: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun readPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    /** Recordings that were finished but not yet reviewed (kept or deleted). */
    fun pendingTemps(ctx: Context): List<File> =
        tempDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".mp4") && f.length() > 0L }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun load(ctx: Context): List<Entry> {
        val f = indexFile(ctx)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    uri = o.getString("uri"),
                    thumbPath = o.getString("thumb"),
                    dateMs = o.optLong("date")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(ctx: Context, list: List<Entry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("name", e.name)
                put("uri", e.uri)
                put("thumb", e.thumbPath)
                put("date", e.dateMs)
            })
        }
        indexFile(ctx).writeText(arr.toString())
    }

    private data class MsVideo(val id: Long, val uri: Uri, val dateAddedSec: Long)

    /** All videos currently sitting in shared storage under Pictures/Specula. */
    private fun scanSpeculaFolder(ctx: Context): Map<String, MsVideo> {
        val out = HashMap<String, MsVideo>()
        try {
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            ctx.contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DATE_ADDED
                ),
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("Pictures/Specula%"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val iDate = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                while (c.moveToNext()) {
                    val name = c.getString(iName) ?: continue
                    if (name !in out) {
                        val id = c.getLong(iId)
                        out[name] = MsVideo(
                            id = id,
                            uri = ContentUris.withAppendedId(collection, id),
                            dateAddedSec = c.getLong(iDate)
                        )
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun uriOpens(ctx: Context, uri: String): Boolean = try {
        ctx.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.close()
        true
    } catch (e: Exception) {
        false
    }

    private fun makeThumb(ctx: Context, uri: Uri, thumbFile: File): Boolean = try {
        val mmr = MediaMetadataRetriever()
        mmr.setDataSource(ctx, uri)
        val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        val atUs = (minOf(1000L, durMs / 2)) * 1000L
        val bmp = mmr.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        mmr.release()
        if (bmp != null) {
            thumbFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            true
        } else {
            false
        }
    } catch (e: Exception) {
        false
    }

    /**
     * Reconciles the gallery with reality. Blocking; call on Dispatchers.IO.
     *
     * Per entry, in order: still reachable at its stored uri (DIRECT); back in
     * Pictures/Specula under a new MediaStore id after a vault round trip
     * (relinked, DIRECT); present in Fotolocale's vault (VAULTED); provably
     * gone (dropped, thumbnail deleted). Entries are only ever dropped when
     * both shared storage and a reachable bridge deny knowing them; if the
     * bridge is unreachable the entry survives as UNKNOWN, because destroying
     * a thumbnail on missing evidence is how a gallery loses history.
     *
     * Videos found in Pictures/Specula with no entry (for example after a
     * reinstall wiped the private index) are adopted: the filename becomes
     * the title and a frame is regenerated as the thumbnail.
     */
    fun resolve(ctx: Context): List<ResolvedEntry> {
        val canRead = hasReadPermission(ctx)
        val entries = load(ctx).toMutableList()
        val folder = if (canRead) scanSpeculaFolder(ctx) else emptyMap()
        val vaultRows = FotolocaleBridge.queryVault(ctx)
        val speculaVault = vaultRows
            ?.filter { it.albumId == "bucket:Specula" }
            ?.groupBy { it.name }
        val anyVault = vaultRows?.groupBy { it.name }

        fun vaultMatch(fileName: String): FotolocaleBridge.VaultRow? =
            (speculaVault?.get(fileName) ?: anyVault?.get(fileName))
                ?.maxByOrNull { it.dateAddedSec }

        var dirty = false
        val resolved = ArrayList<ResolvedEntry>()
        val iter = entries.listIterator()
        while (iter.hasNext()) {
            val e = iter.next()
            val fileName = "${e.name}.mp4"
            when {
                uriOpens(ctx, e.uri) -> resolved.add(ResolvedEntry(e, EntryState.DIRECT, null))
                folder.containsKey(fileName) -> {
                    val relinked = e.copy(uri = folder.getValue(fileName).uri.toString())
                    iter.set(relinked)
                    dirty = true
                    resolved.add(ResolvedEntry(relinked, EntryState.DIRECT, null))
                }
                else -> {
                    val vaultRow = vaultMatch(fileName)
                    when {
                        vaultRow != null ->
                            resolved.add(ResolvedEntry(e, EntryState.VAULTED, vaultRow.lid))
                        vaultRows != null && canRead -> {
                            // Bridge reachable, folder readable, item nowhere:
                            // genuinely deleted.
                            runCatching { File(e.thumbPath).delete() }
                            iter.remove()
                            dirty = true
                        }
                        else -> resolved.add(ResolvedEntry(e, EntryState.UNKNOWN, null))
                    }
                }
            }
        }

        // Adoption of unindexed Specula-folder videos.
        val claimed = entries.map { "${it.name}.mp4" }.toHashSet()
        folder.forEach { (fileName, ms) ->
            if (fileName in claimed || !fileName.endsWith(".mp4")) return@forEach
            val name = fileName.removeSuffix(".mp4")
            val id = "adopt${ms.id}"
            val thumbFile = File(thumbsDir(ctx), "$id.jpg")
            makeThumb(ctx, ms.uri, thumbFile)
            val entry = Entry(
                id = id,
                name = name,
                uri = ms.uri.toString(),
                thumbPath = thumbFile.absolutePath,
                dateMs = ms.dateAddedSec * 1000L
            )
            entries.add(entry)
            resolved.add(ResolvedEntry(entry, EntryState.DIRECT, null))
            dirty = true
        }

        if (dirty) save(ctx, entries)
        return resolved.sortedByDescending { it.entry.dateMs }
    }

    fun sanitize(raw: String): String {
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        return if (cleaned.isEmpty()) "Specula recording" else cleaned.take(80)
    }

    /**
     * Moves an approved temp recording into shared storage as
     * Pictures/Specula/<name>.mp4 and stores the chosen frame + title
     * privately. Returns null on failure (temp file is preserved).
     */
    fun saveToSpecula(ctx: Context, temp: File, rawName: String, framePosMs: Long): Entry? {
        if (!temp.exists() || temp.length() == 0L) return null
        val name = sanitize(rawName)
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Pictures/Specula")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                temp.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("no output stream")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }

        // Representative frame, stored privately (never visible to Fotolocale).
        val id = System.currentTimeMillis().toString()
        val thumbFile = File(thumbsDir(ctx), "$id.jpg")
        try {
            val mmr = MediaMetadataRetriever()
            mmr.setDataSource(temp.absolutePath)
            val bmp = mmr.getFrameAtTime(framePosMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: mmr.getFrameAtTime(framePosMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            mmr.release()
            if (bmp != null) {
                thumbFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            }
        } catch (e: Exception) {
            // Thumbnail is best-effort; the video is already safe.
        }

        val entry = Entry(id, name, uri.toString(), thumbFile.absolutePath, System.currentTimeMillis())
        save(ctx, load(ctx) + entry)
        temp.delete()
        return entry
    }
}
