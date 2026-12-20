package dev.r34v.app

import android.content.Context
import coil.ImageLoader
import java.io.IOException
import okhttp3.OkHttpClient

// Check every redirect and every HLS segment. No account credentials.
internal val streamClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .addInterceptor { chain ->
            var request = chain.request().newBuilder().header("Referer", site()).build()
            for (hop in 0..4) {
                if (!siteMedia(request.url.toString())) throw IOException("Unsupported host")
                val response = chain.proceed(request)
                if (!response.isRedirect) return@addInterceptor response
                response.use {
                    val next =
                        it.header("Location")?.let(request.url::resolve)
                            ?: throw IOException("Missing redirect")
                    request = request.newBuilder().url(next).build()
                }
            }
            throw IOException("Too many redirects")
        }
        .build()
}

internal fun covers(context: Context) =
    ImageLoader.Builder(context.applicationContext)
        .okHttpClient(streamClient)
        .diskCachePolicy(coil.request.CachePolicy.DISABLED)
        .respectCacheHeaders(false)
        .build()
