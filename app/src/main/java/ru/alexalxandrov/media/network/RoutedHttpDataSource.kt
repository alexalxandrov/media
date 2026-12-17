package ru.alexalxandrov.media.network

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import kotlin.math.min

/**
 * Media3 HTTP data source that routes each playlist and media-segment request
 * directly over a physical Android network first, then falls back to the system route.
 */
@UnstableApi
class RoutedHttpDataSource(
    context: Context
) : BaseDataSource(/* isNetwork= */ true) {
    private val appContext = context.applicationContext
    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var transferStarted = false

    override fun getUri(): Uri? = connection?.url?.toString()?.let(Uri::parse)

    override fun getResponseHeaders(): Map<String, List<String>> {
        val headers = connection?.headerFields ?: return emptyMap()
        return headers.entries
            .filter { !it.key.isNullOrBlank() }
            .associate { it.key!! to it.value }
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        transferInitializing(dataSpec)

        val opened = NetworkRoute.openHttpConnection(appContext, dataSpec.uri.toString()) { request ->
            request.requestMethod = DataSpec.getStringForHttpMethod(dataSpec.httpMethod)
            request.setRequestProperty("Accept-Encoding", "identity")
            request.setRequestProperty("Accept", "*/*")
            dataSpec.httpRequestHeaders.forEach { (name, value) ->
                request.setRequestProperty(name, value)
            }

            if (dataSpec.position > 0 || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                    ""
                } else {
                    (dataSpec.position + dataSpec.length - 1).toString()
                }
                request.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
            }

            val body = dataSpec.httpBody
            if (body != null) {
                request.doOutput = true
                request.outputStream.use { it.write(body) }
            }
        }
        connection = opened

        val code = opened.responseCode
        if (code !in 200..299) {
            val message = "HTTP $code: ${opened.responseMessage.orEmpty()}"
            close()
            throw IOException(message)
        }

        val skip = if (code == HttpURLConnection.HTTP_OK && dataSpec.position > 0) {
            dataSpec.position
        } else {
            0L
        }

        input = opened.inputStream
        if (skip > 0) skipFully(skip)

        val contentLength = opened.contentLengthLong
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLength >= 0 -> (contentLength - skip).coerceAtLeast(0)
            else -> C.LENGTH_UNSET.toLong()
        }

        transferStarted(dataSpec)
        transferStarted = true
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT

        val requested = if (remaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            min(length.toLong(), remaining).toInt()
        }
        val read = input?.read(buffer, offset, requested)
            ?: throw IOException("HTTP-поток не открыт")
        if (read == -1) return C.RESULT_END_OF_INPUT

        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        bytesTransferred(read)
        return read
    }

    override fun close() {
        try {
            input?.close()
        } finally {
            input = null
            connection?.disconnect()
            connection = null
            remaining = C.LENGTH_UNSET.toLong()
            if (transferStarted) {
                transferStarted = false
                transferEnded()
            }
        }
    }

    private fun skipFully(count: Long) {
        var skipped = 0L
        val buffer = ByteArray(8 * 1024)
        while (skipped < count) {
            val read = input?.read(buffer, 0, min(buffer.size.toLong(), count - skipped).toInt())
                ?: throw IOException("HTTP-поток не открыт")
            if (read < 0) throw IOException("Сервер завершил поток до запрошенного диапазона")
            skipped += read
        }
    }
}

@UnstableApi
class RoutedHttpDataSourceFactory(
    private val context: Context
) : DataSource.Factory {
    override fun createDataSource(): DataSource = RoutedHttpDataSource(context)
}
