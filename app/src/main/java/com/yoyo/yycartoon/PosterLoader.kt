package com.yoyo.yycartoon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class PosterLoader(context: Context) {
    private val contentResolver = context.applicationContext.contentResolver
    private val executor: ExecutorService = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(POSTER_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun load(posterUri: Uri?, imageView: ImageView, fallback: Int) {
        if (posterUri == null) {
            imageView.tag = null
            imageView.setImageResource(fallback)
            return
        }
        val key = posterUri.toString()
        imageView.tag = key
        cache.get(key)?.let { bitmap ->
            imageView.setImageBitmap(bitmap)
            return
        }
        imageView.setImageResource(fallback)
        executor.execute {
            val bitmap = runCatching {
                contentResolver.openInputStream(posterUri)?.use { inputStream ->
                    BitmapFactory.decodeStream(inputStream)
                }
            }.getOrNull()
            if (bitmap != null) cache.put(key, bitmap)
            mainHandler.post {
                if (imageView.tag == key) {
                    if (bitmap == null) {
                        imageView.setImageResource(fallback)
                    } else {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    fun shutdown() {
        executor.shutdownNow()
        cache.evictAll()
    }

    private companion object {
        private const val POSTER_CACHE_BYTES = 6 * 1024 * 1024
    }
}
