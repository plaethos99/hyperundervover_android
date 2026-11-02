package com.hearopilot.app.assist

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max

/** An image kept in app-private storage. It is deleted with its chat. */
data class StoredImage(val path: String, val mime: String) {
    suspend fun readBase64(): String = withContext(Dispatchers.IO) {
        Base64.encodeToString(File(path).readBytes(), Base64.NO_WRAP)
    }
}

object ImagePrep {
    private const val MAX_SIDE = 2048
    private const val JPEG_QUALITY = 90

    /** Applies the photo's rotation, shrinks it to 2048 px at most and saves it as JPEG. */
    suspend fun fromUri(context: Context, uri: Uri): StoredImage = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > MAX_SIDE) {
                val scale = MAX_SIDE.toFloat() / longest
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
        }
        val file = newFile(context, "jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        bitmap.recycle()
        StoredImage(file.absolutePath, "image/jpeg")
    }

    /** Screenshots stay PNG, as on desktop, which keeps text sharp. */
    suspend fun fromScreen(context: Context, bitmap: Bitmap): StoredImage = withContext(Dispatchers.IO) {
        val file = newFile(context, "png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        StoredImage(file.absolutePath, "image/png")
    }

    private fun newFile(context: Context, extension: String): File {
        val dir = File(context.filesDir, "images").apply { mkdirs() }
        return File(dir, "${UUID.randomUUID()}.$extension")
    }
}
