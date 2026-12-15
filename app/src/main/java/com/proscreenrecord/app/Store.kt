package com.proscreenrecord.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

object Store {
    fun dir(c: Context): File = File(c.filesDir, "recordings").apply { mkdirs() }

    fun list(c: Context): List<File> =
        (dir(c).listFiles { f -> f.isFile && f.name.endsWith(".mp4") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }

    /** Remove broken leftovers from an interrupted recording. */
    fun cleanParts(c: Context) {
        if (RecState.state != RecState.IDLE) return
        dir(c).listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
    }

    fun sizeText(bytes: Long): String {
        val mb = bytes / 1048576.0
        return if (mb >= 1024) String.format("%.1f GB", mb / 1024) else String.format("%.1f MB", mb)
    }

    fun durationMs(f: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) { 0L } finally { try { r.release() } catch (_: Exception) {} }
    }

    /** Copy into the phone's Movies/ProScreenRecord folder. */
    fun saveToPhone(c: Context, f: File): Boolean {
        val res = c.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, f.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ProScreenRecord")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = res.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: return false
        return try {
            res.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 16) } }
            res.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            Prefs.markSaved(c, f.name, true)
            true
        } catch (e: Exception) {
            try { res.delete(uri, null, null) } catch (_: Exception) {}
            false
        }
    }

    fun share(c: Context, f: File) {
        val uri = FileProvider.getUriForFile(c, c.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        c.startActivity(Intent.createChooser(i, T.t("share")))
    }

    /** Returns the new file, or null if the name is taken / invalid. */
    fun rename(c: Context, f: File, newName: String): File? {
        val clean = newName.trim().replace(Regex("[^\\p{L}\\p{N} ._-]"), "").removeSuffix(".mp4").trim()
        if (clean.isEmpty()) return null
        val target = File(f.parentFile, "$clean.mp4")
        if (target.exists() && target != f) return null
        val wasSaved = Prefs.savedSet(c).contains(f.name)
        if (!f.renameTo(target)) return null
        if (wasSaved) { Prefs.markSaved(c, f.name, false); Prefs.markSaved(c, target.name, true) }
        return target
    }

    fun delete(c: Context, f: File) {
        Prefs.markSaved(c, f.name, false)
        f.delete()
    }
}
