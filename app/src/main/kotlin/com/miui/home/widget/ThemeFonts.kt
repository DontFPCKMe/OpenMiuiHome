package com.miui.home.widget

import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.util.LruCache
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipFile

/** Resolve the typefaces carried by a theme without installing them system-wide. */
internal class ThemeFonts(private val archive: File, private val bundled: Map<String, ByteArray> = emptyMap()) {
    private val faces = LruCache<Pair<String, Int>, Typeface>(8)

    fun resolve(path: String, weight: Int): Typeface? {
        if (path.isEmpty()) return null
        val key = path to weight
        faces[key]?.let { return it }
        val face = runCatching {
            val builder = if (path.startsWith('/')) {
                val font = File(path).canonicalFile
                val roots = listOf("/system/fonts/", "/product/fonts/", "/system/product/fonts/")
                if (roots.none { font.path.startsWith(it) } || !font.isFile) return null
                Font.Builder(font)
            } else {
                val data = bundled[path] ?: read(path) ?: return null
                val buffer = ByteBuffer.allocateDirect(data.size)
                buffer.put(data)
                buffer.flip()
                Font.Builder(buffer)
            }
            if (weight in 1..1000) {
                builder.setFontVariationSettings("'wght' $weight").setWeight(weight)
            }
            val font = builder.build()
            Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setStyle(font.style).build()
        }.getOrNull() ?: return null
        faces.put(key, face)
        return face
    }

    private fun read(name: String): ByteArray? = ZipFile(archive).use { file ->
        val entry = file.getEntry(name) ?: return null
        if (entry.size !in 1..4L * 1024 * 1024) return null
        file.getInputStream(entry).use { it.readNBytes(entry.size.toInt()) }
    }
}
