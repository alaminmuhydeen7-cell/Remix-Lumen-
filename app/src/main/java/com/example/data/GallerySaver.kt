package com.example.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun saveBitmapToGallery(
    context: Context,
    bitmap: Bitmap,
    title: String,
): Result<String> = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return@withContext Result.failure(
            UnsupportedOperationException("Saving images directly requires Android 10 or newer."),
        )
    }
    try {
        val cleanName = title
            .replace(Regex("[^a-zA-Z0-9]+"), "_")
            .trim('_')
            .take(36)
            .ifEmpty { "lumen_creation" }
        val fileName = "${cleanName}_${System.currentTimeMillis()}.png"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Lumen")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext Result.failure(IllegalStateException("Could not create gallery entry."))

        resolver.openOutputStream(uri)?.use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                resolver.delete(uri, null, null)
                return@withContext Result.failure(IllegalStateException("Could not write image data."))
            }
        } ?: run {
            resolver.delete(uri, null, null)
            return@withContext Result.failure(IllegalStateException("Could not open image output stream."))
        }

        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        Result.success(fileName)
    } catch (e: Exception) {
        Result.failure(e)
    }
}
