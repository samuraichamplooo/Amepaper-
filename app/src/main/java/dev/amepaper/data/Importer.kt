package dev.amepaper.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * Copies a picked photo into the app's own storage, upright (EXIF applied) and at most
 * [MAX] px on its long side. Wallpapers then keep working even if the original is moved.
 */
object Importer {
    private const val TAG = "AmeImporter"
    private const val MAX = 3200

    fun import(ctx: Context, uri: Uri): WallImage? {
        return try {
            importOrThrow(ctx, uri)
        } catch (t: Throwable) {
            Log.e(TAG, "Import failed for $uri", t)
            null
        }
    }

    private fun importOrThrow(ctx: Context, uri: Uri): WallImage? {
        val cr = ctx.contentResolver
        val mime = cr.getType(uri) ?: ""
        if (mime.startsWith("video/")) return importVideo(ctx, uri)
        if (mime == "image/gif") importGif(ctx, uri)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val probe = cr.openInputStream(uri) ?: return null
        probe.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null

        val orientation = try {
            cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
        }
        val longSide = max(bmp.width, bmp.height)
        if (longSide > MAX) {
            val s = MAX.toFloat() / longSide
            m.postScale(s, s)
        }
        if (!m.isIdentity) {
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = r
        }

        val id = UUID.randomUUID().toString()
        val rel = "img/$id.jpg"
        val out = File(Library.imageDir(), "$id.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val w = bmp.width
        val h = bmp.height
        bmp.recycle()
        return WallImage(id = id, file = rel, w = w, h = h)
    }

    /** Copies a video and saves a poster frame for thumbnails, framing and palettes. */
    private fun importVideo(ctx: Context, uri: Uri): WallImage? {
        val id = UUID.randomUUID().toString()
        val ext = when (ctx.contentResolver.getType(uri)) {
            "video/webm" -> "webm"
            "video/3gpp" -> "3gp"
            "video/x-matroska" -> "mkv"
            else -> "mp4"
        }
        val rel = "img/$id.$ext"
        val dst = File(Library.imageDir(), "$id.$ext")
        ctx.contentResolver.openInputStream(uri)?.use { input -> dst.outputStream().use { input.copyTo(it, 256 * 1024) } }
            ?: return null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(dst.absolutePath)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (vw <= 0 || vh <= 0) {
                dst.delete()
                return null
            }
            // displayed size (rotation applied)
            val (dw, dh) = if (rot == 90 || rot == 270) Pair(vh, vw) else Pair(vw, vh)
            val at = min(1_000_000L, dur * 1000L / 3)
            var frame = mmr.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(0)
                ?: run { dst.delete(); return null }
            // some devices hand back the frame unrotated
            if ((frame.width > frame.height) != (dw > dh) && frame.width != frame.height) {
                val m = Matrix().apply { postRotate(rot.toFloat().takeIf { it != 0f } ?: 90f) }
                val r = Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, m, true)
                if (r !== frame) frame.recycle()
                frame = r
            }
            val poster = savePoster(id, frame)
            return WallImage(
                id = id, file = poster.first, w = poster.second, h = poster.third,
                motion = rel, loop = Loop(durMs = dur),
            )
        } catch (t: Throwable) {
            dst.delete()
            throw t
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** Copies an animated GIF and saves its first frame as the poster. Null if it isn't animated. */
    private fun importGif(ctx: Context, uri: Uri): WallImage? {
        val id = UUID.randomUUID().toString()
        val dst = File(Library.imageDir(), "$id.gif")
        ctx.contentResolver.openInputStream(uri)?.use { input -> dst.outputStream().use { input.copyTo(it) } }
            ?: return null
        @Suppress("DEPRECATION")
        val movie = runCatching { android.graphics.Movie.decodeFile(dst.absolutePath) }.getOrNull()
        if (movie == null || movie.duration() <= 0 || movie.width() <= 0) {
            dst.delete()
            return null
        }
        val first = BitmapFactory.decodeFile(dst.absolutePath) ?: run { dst.delete(); return null }
        val poster = savePoster(id, first)
        return WallImage(
            id = id, file = poster.first, w = poster.second, h = poster.third,
            motion = "img/$id.gif", loop = Loop(durMs = movie.duration().toLong()),
        )
    }

    private fun savePoster(id: String, frame: Bitmap): Triple<String, Int, Int> {
        var b = frame
        val long = max(b.width, b.height)
        if (long > MAX) {
            val s = MAX.toFloat() / long
            val r = Bitmap.createScaledBitmap(b, max(1, (b.width * s).toInt()), max(1, (b.height * s).toInt()), true)
            if (r !== b) b.recycle()
            b = r
        }
        val out = File(Library.imageDir(), "$id-poster.jpg")
        FileOutputStream(out).use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        val res = Triple("img/$id-poster.jpg", b.width, b.height)
        b.recycle()
        return res
    }

    /** Decodes a library image for on-screen editing, at most [maxDim] px on its long side. */
    fun decodeForEditor(file: File, maxDim: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (t: Throwable) {
            null
        }
    }
}
