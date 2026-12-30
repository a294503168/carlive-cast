package com.carlive.cast

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

data class LocalMediaItem(
    val id: String,
    val title: String,
    val uri: Uri,
    val mimeType: String,
    val size: Long,
    val durationSec: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("mimeType", mimeType)
        put("size", size)
        put("duration", durationSec)
        put("streamUrl", "/api/media/stream/$id")
        put("thumbUrl", "/api/media/thumb/$id")
    }
}

class MediaRepository(
    private val context: Context,
    private val settings: CastSettings
) {
    private val appContext = context.applicationContext
    private val thumbCache = LruCache<String, ByteArray>(48)

    @Volatile
    private var cachedMap: Map<String, LocalMediaItem> = emptyMap()

    @Volatile
    private var cachedWallpaperMap: Map<String, LocalMediaItem> = emptyMap()

    fun hasMediaPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun listMedia(): List<LocalMediaItem> {
        val items = mutableListOf<LocalMediaItem>()
        val lookup = linkedMapOf<String, LocalMediaItem>()

        // 1. Manually picked SAF videos (works even without storage permission)
        settings.getManualVideoUris().forEachIndexed { idx, uriStr ->
            val uri = Uri.parse(uriStr)
            val meta = queryDocumentMeta(uri)
            if (meta != null) {
                val id = "saf_$idx"
                val item = LocalMediaItem(
                    id = id,
                    title = meta.first,
                    uri = uri,
                    mimeType = appContext.contentResolver.getType(uri) ?: "video/mp4",
                    size = meta.second,
                    durationSec = 0L
                )
                items.add(item)
                lookup[id] = item
            }
        }

        // 2. MediaStore videos when granted
        if (hasMediaPermission()) {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DURATION
            )
            val sortOrder = "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            try {
                appContext.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    null,
                    null,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                    var count = 0
                    while (cursor.moveToNext() && count < 200) {
                        val msId = cursor.getLong(idCol)
                        val id = "ms_$msId"
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            msId
                        )
                        val title = cursor.getString(nameCol) ?: "视频 $msId"
                        val mime = cursor.getString(mimeCol) ?: "video/mp4"
                        val size = cursor.getLong(sizeCol)
                        val durMs = cursor.getLong(durCol)

                        val item = LocalMediaItem(
                            id = id,
                            title = title,
                            uri = contentUri,
                            mimeType = mime,
                            size = size,
                            durationSec = (durMs / 1000L).coerceAtLeast(0L)
                        )
                        items.add(item)
                        lookup[id] = item
                        count++
                    }
                }
            } catch (_: Exception) {
                // Ignore query errors on restricted OEM ROMs
            }
        }

        cachedMap = lookup
        return items
    }

    fun listMediaJson(): JSONArray {
        val arr = JSONArray()
        listMedia().forEach { arr.put(it.toJson()) }
        return arr
    }

    fun listWallpapers(): List<LocalMediaItem> {
        val items = mutableListOf<LocalMediaItem>()
        val lookup = linkedMapOf<String, LocalMediaItem>()
        settings.getWallpaperMediaUris().forEachIndexed { idx, uriStr ->
            val uri = Uri.parse(uriStr)
            val meta = queryDocumentMeta(uri)
            if (meta != null) {
                val id = "wp_${idx}_${uriStr.hashCode().toUInt()}"
                val mime = appContext.contentResolver.getType(uri) ?: guessMimeFromName(meta.first)
                val item = LocalMediaItem(
                    id = id,
                    title = meta.first,
                    uri = uri,
                    mimeType = mime,
                    size = meta.second,
                    durationSec = 0L
                )
                items.add(item)
                lookup[id] = item
            }
        }
        cachedWallpaperMap = lookup
        return items
    }

    fun listWallpapersJson(): JSONArray {
        val arr = JSONArray()
        listWallpapers().forEach { arr.put(it.toJson()) }
        return arr
    }

    fun findById(id: String): LocalMediaItem? {
        cachedWallpaperMap[id]?.let { return it }
        cachedMap[id]?.let { return it }
        if (id.startsWith("wp_")) {
            listWallpapers()
            return cachedWallpaperMap[id]
        }
        listMedia()
        return cachedMap[id]
    }

    private fun guessMimeFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".webm") -> "video/webm"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            else -> "video/mp4"
        }
    }

    fun getThumbnailJpeg(id: String): ByteArray? {
        thumbCache.get(id)?.let { return it }
        val item = findById(id) ?: return null
        if (item.mimeType.startsWith("image/")) {
            val decoded = decodeSampledImageThumbnail(item.uri, 320, 200)
            if (decoded != null) {
                val out = ByteArrayOutputStream()
                decoded.compress(Bitmap.CompressFormat.JPEG, 78, out)
                decoded.recycle()
                val bytes = out.toByteArray()
                thumbCache.put(id, bytes)
                return bytes
            }
            val raw = try {
                appContext.contentResolver.openInputStream(item.uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
            if (raw != null && raw.size <= 3_000_000) {
                thumbCache.put(id, raw)
                return raw
            }
            return null
        }
        val bmp = extractThumbnail(item.uri) ?: return null
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 74, out)
        bmp.recycle()
        val bytes = out.toByteArray()
        thumbCache.put(id, bytes)
        return bytes
    }

    private fun decodeSampledImageThumbnail(uri: Uri, reqW: Int, reqH: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var inSample = 1
            while ((bounds.outWidth / inSample) > reqW * 2 && (bounds.outHeight / inSample) > reqH * 2) {
                inSample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = inSample }
            appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractThumbnail(uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return appContext.contentResolver.loadThumbnail(uri, Size(240, 150), null)
            } catch (_: Exception) {
                // Fall back to MediaMetadataRetriever
            }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(-1L)
            if (frame != null) {
                val scaled = Bitmap.createScaledBitmap(frame, 240, 150, true)
                if (scaled !== frame) frame.recycle()
                scaled
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {}
        }
    }

    private fun queryDocumentMeta(uri: Uri): Pair<String, Long>? {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0) ?: uri.lastPathSegment ?: "手机视频"
                    val size = if (!c.isNull(1)) c.getLong(1) else 0L
                    Pair(name, size)
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
