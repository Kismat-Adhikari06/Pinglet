package dev.pinglet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream

/** Small launcher icons, kept in memory and sent only to a paired peer. */
internal class AppIcons(context: Context) {
    private val packages = context.applicationContext.packageManager
    private val cache = LruCache<String, String>(64)

    fun get(packageName: String): String? {
        cache.get(packageName)?.let { return it }
        val encoded = runCatching {
            val drawable = packages.getApplicationIcon(packageName)
            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            try {
                drawable.setBounds(0, 0, 48, 48)
                drawable.draw(Canvas(bitmap))
                val bytes = ByteArrayOutputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                    out.toByteArray()
                }
                if (bytes.size > 12_288) return null
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            } finally { bitmap.recycle() }
        }.getOrNull() ?: return null
        cache.put(packageName, encoded)
        return encoded
    }
}
