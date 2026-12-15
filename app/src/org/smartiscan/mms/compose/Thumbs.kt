package org.smartiscan.mms.compose

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import org.smartiscan.mms.ui.Ui
import java.util.concurrent.Executors

/** Decoded thumbnails of MMS images, LRU cached, decoded off the main thread. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private val io = Executors.newFixedThreadPool(2)

    fun cached(uri: Uri): Bitmap? = cache.get(uri.toString())

    fun load(ctx: Context, uri: Uri, maxSide: Int, done: (Bitmap?) -> Unit) {
        cache.get(uri.toString())?.let { done(it); return }
        val app = ctx.applicationContext
        io.execute {
            val b = try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= maxSide && o.outHeight / (s * 2) >= maxSide) s *= 2
                app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
            } catch (e: Exception) { null }
            if (b != null) cache.put(uri.toString(), b)
            Ui.main.post { done(b) }
        }
    }

    fun videoFrame(ctx: Context, uri: Uri, done: (Bitmap?) -> Unit) {
        cache.get("v:$uri")?.let { done(it); return }
        val app = ctx.applicationContext
        io.execute {
            val b = try {
                val r = android.media.MediaMetadataRetriever(); r.setDataSource(app, uri); val f = r.getFrameAtTime(0); r.release(); f
            } catch (e: Exception) { null }
            if (b != null) cache.put("v:$uri", b)
            Ui.main.post { done(b) }
        }
    }
}
