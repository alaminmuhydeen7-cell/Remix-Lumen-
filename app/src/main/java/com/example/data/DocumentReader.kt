package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

private const val MAX_DOCUMENT_CHARS = 24_000
private const val MAX_READ_BYTES = 200_000

data class LoadedDocument(
    val uri: Uri,
    val name: String,
    val text: String,
    val wasTruncated: Boolean,
)

suspend fun readTextDocument(context: Context, uri: Uri): Result<LoadedDocument> =
    withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val displayName = resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }?.take(120)?.ifBlank { null } ?: "Document.txt"

            val mimeType = resolver.getType(uri).orEmpty().lowercase()
            val lowerName = displayName.lowercase()
            val isTextLike = mimeType.startsWith("text/") ||
                mimeType.contains("json") ||
                mimeType.contains("xml") ||
                mimeType.contains("csv") ||
                mimeType.contains("yaml") ||
                mimeType.contains("javascript") ||
                mimeType.isEmpty() ||
                listOf(
                    ".txt", ".md", ".csv", ".json", ".xml", ".html", ".htm",
                    ".kt", ".java", ".py", ".js", ".ts", ".tsx", ".jsx",
                    ".css", ".sql", ".yaml", ".yml", ".ini", ".log", ".srt", ".vtt",
                ).any { lowerName.endsWith(it) }

            if (!isTextLike) {
                return@withContext Result.failure(
                    IllegalArgumentException("Unsupported file type. Please choose a text, Markdown, CSV, JSON, or code document."),
                )
            }

            val builder = StringBuilder()
            var totalChars = 0
            var truncated = false
            resolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8)).use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read == -1) break
                        if (totalChars + read > MAX_DOCUMENT_CHARS || totalChars + read > MAX_READ_BYTES) {
                            val remaining = (MAX_DOCUMENT_CHARS - totalChars).coerceAtLeast(0)
                            if (remaining > 0) {
                                builder.append(buffer, 0, remaining)
                            }
                            truncated = true
                            break
                        }
                        builder.append(buffer, 0, read)
                        totalChars += read
                    }
                }
            } ?: return@withContext Result.failure(IllegalStateException("Could not open the selected document."))

            val text = builder.toString().replace("\u0000", "").trim()
            if (text.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("The selected document appears to be empty."))
            }

            Result.success(
                LoadedDocument(
                    uri = uri,
                    name = displayName,
                    text = text,
                    wasTruncated = truncated,
                ),
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
