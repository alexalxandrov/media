package ru.alexalxandrov.media.speech

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.max
import java.util.Locale
import ru.alexalxandrov.media.network.NetworkRoute
import ru.alexalxandrov.media.logging.AppLog

enum class TranscriptionStatus {
    STOPPED,
    NEEDS_MODEL,
    DOWNLOADING,
    LOADING,
    LISTENING,
    ERROR
}

data class LiveTranscriptState(
    val status: TranscriptionStatus = TranscriptionStatus.STOPPED,
    val progress: Int = 0,
    val text: String = "",
    val partial: String = "",
    val error: String? = null,
    val droppedAudioChunks: Int = 0,
    val speakerModelInstalled: Boolean = false,
    val speakerModelInstalling: Boolean = false,
    val speakerModelProgress: Int = 0,
    val speakerModelError: String? = null
) {
    val statusLabel: String
        get() = when (status) {
            TranscriptionStatus.STOPPED -> "Распознавание выключено"
            TranscriptionStatus.NEEDS_MODEL -> "Нужна русская модель распознавания"
            TranscriptionStatus.DOWNLOADING -> "Загрузка модели · $progress%"
            TranscriptionStatus.LOADING -> "Загрузка модели в память"
            TranscriptionStatus.LISTENING -> "Распознавание речи в реальном времени"
            TranscriptionStatus.ERROR -> "Ошибка распознавания"
        }
}

/**
 * Offline speech-to-text for PCM decoded by Media3.
 *
 * Audio is tapped before it reaches AudioTrack. No microphone permission is required,
 * and the audio is never uploaded or written to disk.
 */
object LiveTranscriber {
    private data class PcmChunk(
        val bytes: ByteArray,
        val sampleRate: Int,
        val channels: Int
    )

    private const val MODEL_NAME = "vosk-model-small-ru-0.22"
    private const val MODEL_URL =
        "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
    private const val MODEL_FALLBACK_URL =
        "https://huggingface.co/localstack/vosk-models/resolve/main/vosk-model-small-ru-0.22.zip"
    private const val SPEAKER_MODEL_NAME = "vosk-model-spk-0.4"
    private const val SPEAKER_MODEL_URL =
        "https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip"
    private const val MAX_ARCHIVE_BYTES = 120L * 1024L * 1024L
    private const val MAX_EXTRACTED_BYTES = 360L * 1024L * 1024L
    private const val TARGET_SAMPLE_RATE = 16_000
    private const val MAX_TRANSCRIPT_CHARS = 120_000
    private const val QUEUE_CAPACITY = 72

    private val queue = ArrayBlockingQueue<PcmChunk>(QUEUE_CAPACITY)
    private val lock = Any()
    private val mutableState = MutableStateFlow(LiveTranscriptState())
    val state: StateFlow<LiveTranscriptState> = mutableState

    @Volatile
    private var requested = false

    @Volatile
    private var sessionId: String? = null

    @Volatile
    private var droppedChunks = 0

    private var worker: Thread? = null
    private var downloading = false
    private var downloadingSpeakerModel = false

    fun start(context: Context, newSessionId: String) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (sessionId != newSessionId) {
                sessionId = newSessionId
                queue.clear()
                droppedChunks = 0
                mutableState.value = LiveTranscriptState(
                    speakerModelInstalled = isSpeakerModelInstalled(appContext)
                )
            }

            requested = true
            currentModelPath = modelDirectory(appContext).absolutePath
            mutableState.value = mutableState.value.copy(
                speakerModelInstalled = isSpeakerModelInstalled(appContext)
            )
            if (!isModelInstalled(appContext)) {
                mutableState.value = mutableState.value.copy(
                    status = TranscriptionStatus.NEEDS_MODEL,
                    error = null
                )
                return
            }

            val running = worker
            if (running?.isAlive == true) {
                mutableState.value = mutableState.value.copy(
                    status = TranscriptionStatus.LISTENING,
                    error = null
                )
            } else {
                mutableState.value = mutableState.value.copy(
                    status = TranscriptionStatus.LOADING,
                    error = null
                )
                worker = Thread({ recognitionLoop(appContext) }, "Media-Vosk-ASR").apply {
                    isDaemon = true
                    start()
                }
            }
        }
    }

    fun hasRussianModel(context: Context): Boolean = isModelInstalled(context.applicationContext)

    fun hasSpeakerModel(context: Context): Boolean =
        isSpeakerModelInstalled(context.applicationContext)

    suspend fun downloadSpeakerModel(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (downloadingSpeakerModel || isSpeakerModelInstalled(appContext)) {
                mutableState.value = mutableState.value.copy(
                    speakerModelInstalled = isSpeakerModelInstalled(appContext),
                    speakerModelError = null
                )
                return
            }
            downloadingSpeakerModel = true
            mutableState.value = mutableState.value.copy(
                speakerModelInstalling = true,
                speakerModelProgress = 0,
                speakerModelError = null
            )
        }

        AppLog.info("Распознавание говорящих", "Начата загрузка модели определения говорящих Vosk (около 13 МБ).")
        try {
            withContext(Dispatchers.IO) {
                val archive = File(appContext.cacheDir, SPEAKER_MODEL_NAME + ".zip.part")
                val staging = File(appContext.filesDir, SPEAKER_MODEL_NAME + ".extracting")
                val target = speakerModelDirectory(appContext)
                archive.delete()
                deleteRecursively(staging)
                staging.mkdirs()

                try {
                    downloadArchive(appContext, SPEAKER_MODEL_URL, archive)
                    extractModelArchive(archive, staging)
                    val modelRoot = staging.walkTopDown().firstOrNull { candidate ->
                        candidate.isDirectory &&
                            File(candidate, "mfcc.conf").isFile &&
                            File(candidate, "final.ext.raw").isFile &&
                            File(candidate, "mean.vec").isFile &&
                            File(candidate, "transform.mat").isFile
                    } ?: throw IllegalStateException("В архиве не найдена полная модель говорящих")

                    deleteRecursively(target)
                    target.parentFile?.mkdirs()
                    if (!modelRoot.renameTo(target)) copyDirectory(modelRoot, target)
                    require(isSpeakerModelInstalled(appContext)) {
                        "Модель говорящих не прошла проверку файлов"
                    }
                } finally {
                    archive.delete()
                    deleteRecursively(staging)
                }
            }

            mutableState.value = mutableState.value.copy(
                speakerModelInstalled = true,
                speakerModelInstalling = false,
                speakerModelProgress = 100,
                speakerModelError = null
            )
            AppLog.info("Распознавание говорящих", "Модель говорящих установлена.")
            restartRecognizerWithSpeakerModel(appContext)
        } catch (error: Exception) {
            val message = error.localizedMessage ?: "Не удалось установить модель говорящих"
            mutableState.value = mutableState.value.copy(
                speakerModelInstalling = false,
                speakerModelError = message
            )
            AppLog.error("Распознавание говорящих", "Не удалось установить модель: " + message)
        } finally {
            synchronized(lock) { downloadingSpeakerModel = false }
        }
    }

    private suspend fun restartRecognizerWithSpeakerModel(context: Context) {
        val activeSession = sessionId ?: return
        if (!requested) return
        val oldWorker = synchronized(lock) {
            requested = false
            queue.clear()
            worker
        }
        oldWorker?.interrupt()
        withContext(Dispatchers.IO) { oldWorker?.join(6_000) }
        synchronized(lock) {
            if (worker === oldWorker && oldWorker?.isAlive != true) worker = null
        }
        start(context, activeSession)
        AppLog.info("Распознавание говорящих", "Распознаватель перезапущен с разделением по голосам.")
    }

    fun stop() {
        requested = false
        queue.clear()
        mutableState.value = mutableState.value.copy(
            status = if (isCurrentModelInstalled()) TranscriptionStatus.STOPPED
                else TranscriptionStatus.NEEDS_MODEL,
            partial = "",
            error = null
        )
        AppLog.info("Расшифровка", "Расшифровка остановлена.")
    }

    fun offerAudio(bytes: ByteArray, sampleRate: Int, channels: Int) {
        if (!requested || bytes.isEmpty() || sampleRate <= 0 || channels <= 0) return
        val chunk = PcmChunk(bytes, sampleRate, channels)
        if (!queue.offer(chunk)) {
            queue.poll()
            droppedChunks++
            queue.offer(chunk)
            mutableState.value = mutableState.value.copy(droppedAudioChunks = droppedChunks)
        }
    }

    suspend fun downloadRussianModel(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (downloading) return
            if (isModelInstalled(appContext)) {
                mutableState.value = mutableState.value.copy(
                    status = if (requested) TranscriptionStatus.LOADING else TranscriptionStatus.STOPPED,
                    progress = 100,
                    error = null
                )
                return
            }
            downloading = true
            mutableState.value = mutableState.value.copy(
                status = TranscriptionStatus.DOWNLOADING,
                progress = 0,
                error = null
            )
        }

        try {
            withContext(Dispatchers.IO) {
                val archive = File(appContext.cacheDir, "$MODEL_NAME.zip.part")
                val staging = File(appContext.filesDir, "$MODEL_NAME.extracting")
                val target = modelDirectory(appContext)
                archive.delete()
                deleteRecursively(staging)
                staging.mkdirs()

                val urls = listOf(MODEL_URL, MODEL_FALLBACK_URL)
                var lastError: Throwable? = null
                var downloaded = false

                for (url in urls) {
                    try {
                        archive.delete()
                        downloadArchive(appContext, url, archive)
                        downloaded = true
                        break
                    } catch (error: Throwable) {
                        lastError = error
                    }
                }

                if (!downloaded) {
                    throw IllegalStateException(
                        "Не удалось скачать модель: " +
                            (lastError?.localizedMessage ?: "нет соединения")
                    )
                }

                try {
                    extractModelArchive(archive, staging)
                    val modelRoot = staging.walkTopDown().firstOrNull { candidate ->
                        candidate.isDirectory &&
                            File(candidate, "am/final.mdl").isFile &&
                            File(candidate, "conf/mfcc.conf").isFile
                    } ?: throw IllegalStateException("В архиве нет полной русской модели Vosk")

                    deleteRecursively(target)
                    target.parentFile?.mkdirs()
                    if (!modelRoot.renameTo(target)) {
                        copyDirectory(modelRoot, target)
                    }
                    require(isModelInstalled(appContext)) {
                        "Распакованная модель не прошла проверку"
                    }
                    currentModelPath = target.absolutePath
                } finally {
                    archive.delete()
                    deleteRecursively(staging)
                }
            }

            mutableState.value = mutableState.value.copy(
                status = TranscriptionStatus.STOPPED,
                progress = 100,
                error = null
            )
        } catch (error: Exception) {
            mutableState.value = mutableState.value.copy(
                status = TranscriptionStatus.ERROR,
                error = error.localizedMessage ?: "Ошибка установки модели"
            )
        } finally {
            synchronized(lock) { downloading = false }
        }
    }

    private fun downloadArchive(context: Context, url: String, destination: File) {
        val connection = NetworkRoute.openHttpConnection(context, url)

        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code при загрузке модели")
            val expectedLength = connection.contentLengthLong
            if (expectedLength > MAX_ARCHIVE_BYTES) {
                throw IllegalStateException("Архив модели неожиданно большой")
            }

            var total = 0L
            BufferedInputStream(connection.inputStream).use { input ->
                BufferedOutputStream(FileOutputStream(destination)).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    var lastPercent = -1
                    while (input.read(buffer).also { read = it } != -1) {
                        total += read
                        if (total > MAX_ARCHIVE_BYTES) {
                            throw IllegalStateException("Превышен допустимый размер архива")
                        }
                        output.write(buffer, 0, read)
                        if (expectedLength > 0) {
                            val percent = ((total * 100) / expectedLength).toInt().coerceIn(0, 99)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                mutableState.value = if (mutableState.value.speakerModelInstalling) {
                                    mutableState.value.copy(speakerModelProgress = percent)
                                } else {
                                    mutableState.value.copy(progress = percent)
                                }
                            }
                        }
                    }
                }
            }
            if (total < 10L * 1024L * 1024L) {
                throw IllegalStateException("Архив модели загружен не полностью")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun extractModelArchive(archive: File, destination: File) {
        var extracted = 0L
        val canonicalRoot = destination.canonicalFile
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val output = File(destination, entry.name).canonicalFile
                require(output.path.startsWith(canonicalRoot.path + File.separator) ||
                    output == canonicalRoot) {
                    "Недопустимый путь внутри архива"
                }

                if (entry.isDirectory) {
                    output.mkdirs()
                } else {
                    output.parentFile?.mkdirs()
                    FileOutputStream(output).use { fileOut ->
                        val buffer = ByteArray(64 * 1024)
                        var count: Int
                        while (zip.read(buffer).also { count = it } != -1) {
                            extracted += count
                            if (extracted > MAX_EXTRACTED_BYTES) {
                                throw IllegalStateException("Распакованная модель слишком велика")
                            }
                            fileOut.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun recognitionLoop(context: Context) {
        var model: Model? = null
        var recognizer: Recognizer? = null
        var speakerModel: SpeakerModel? = null
        val speakerClusters = SpeakerClusterer()
        val resampler = Pcm16Resampler()
        var idleSince = System.currentTimeMillis()

        try {
            model = Model(modelDirectory(context).absolutePath)
            speakerModel = if (isSpeakerModelInstalled(context)) {
                SpeakerModel(speakerModelDirectory(context).absolutePath)
            } else null
            recognizer = if (speakerModel != null) {
                Recognizer(model, TARGET_SAMPLE_RATE.toFloat(), speakerModel)
            } else {
                Recognizer(model, TARGET_SAMPLE_RATE.toFloat())
            }
            recognizer.setWords(true)
            mutableState.value = mutableState.value.copy(
                status = if (requested) TranscriptionStatus.LISTENING else TranscriptionStatus.STOPPED,
                speakerModelInstalled = speakerModel != null,
                error = null
            )
            AppLog.info("Расшифровка", if (speakerModel != null) "Vosk запущен: русский язык, разделение по голосам включено." else "Vosk запущен: русский язык. Модель говорящих не установлена.")

            while (true) {
                if (!requested) {
                    if (System.currentTimeMillis() - idleSince > 5_000) break
                    Thread.sleep(150)
                    continue
                }

                val chunk = queue.poll(500, TimeUnit.MILLISECONDS)
                if (chunk == null) continue
                idleSince = System.currentTimeMillis()

                val pcm = resampler.convert(chunk.bytes, chunk.sampleRate, chunk.channels)
                if (pcm.isEmpty()) continue

                if (recognizer.acceptWaveForm(pcm, pcm.size)) {
                    val resultJson = recognizer.result
                    val finalText = parseText(resultJson)
                    val speaker = speakerClusters.assign(parseSpeakerVector(resultJson))
                    if (finalText.isNotBlank()) appendFinal(finalText, speaker)
                    mutableState.value = mutableState.value.copy(partial = "")
                } else {
                    val partialText = parseText(recognizer.partialResult, "partial")
                    if (partialText.isNotBlank()) {
                        mutableState.value = mutableState.value.copy(partial = partialText)
                    }
                }
            }

            val tail = recognizer.finalResult
            val tailText = parseText(tail)
            val tailSpeaker = speakerClusters.assign(parseSpeakerVector(tail))
            if (tailText.isNotBlank()) appendFinal(tailText, tailSpeaker)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (requested) {
                val message = error.localizedMessage ?: "Не удалось распознать звук"
                mutableState.value = mutableState.value.copy(
                    status = TranscriptionStatus.ERROR,
                    error = message
                )
                AppLog.error("Расшифровка", "Ошибка Vosk: " + message)
            }
        } finally {
            runCatching { recognizer?.close() }
            runCatching { speakerModel?.close() }
            runCatching { model?.close() }
            synchronized(lock) {
                if (worker === Thread.currentThread()) worker = null
                if (requested && mutableState.value.status != TranscriptionStatus.ERROR) {
                    mutableState.value = mutableState.value.copy(status = TranscriptionStatus.STOPPED)
                }
            }
        }
    }

    private fun appendFinal(segment: String, speaker: String? = null) {
        val cleaned = formatRussianSegment(segment)
        if (cleaned.isBlank()) return
        val current = mutableState.value
        if (current.text.trimEnd().endsWith(cleaned)) return
        val prefix = if (speaker.isNullOrBlank()) {
            if (current.text.isBlank()) "" else " "
        } else if (current.text.isBlank()) {
            speaker + ":\n"
        } else {
            val previousSpeaker = current.text.substringAfterLast("\n\n").substringBefore(":\n")
            if (previousSpeaker == speaker) "\n" else "\n\n" + speaker + ":\n"
        }
        val combined = (current.text.trimEnd() + prefix + cleaned).trim().takeLast(MAX_TRANSCRIPT_CHARS)
        mutableState.value = current.copy(text = combined, partial = "")
        AppLog.info("Расшифровка", (speaker?.let { it + ": " } ?: "") + cleaned.take(220))
    }

    fun formatRussianSegment(raw: String): String {
        var text = raw.replace(Regex("\\s+"), " ").trim()
        if (text.isBlank()) return ""
        text = text.replace(Regex("\\s+([,.;:!?])")) { it.groupValues[1] }
        text = text.replace(Regex("([,;:])(?=\\S)")) { it.value + " " }
        val commaBefore = Regex("\\s+(но|однако|зато|поэтому|хотя|который|которая|которые|когда|если|потому что)\\s+", RegexOption.IGNORE_CASE)
        text = commaBefore.replace(text) { match -> ", " + match.groupValues[1] + " " }
        text = text.replace(Regex("\\s+"), " ").trim()
        text = text.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("ru", "RU")) else it.toString() }
        if (!text.endsWith(".") && !text.endsWith("!") && !text.endsWith("?") && !text.endsWith("…")) {
            val questionEnd = Regex(".*\\b(кто|что|где|когда|почему|зачем|как|сколько|какой|какая|какие|куда|откуда|ли)$", RegexOption.IGNORE_CASE)
            text += if (questionEnd.matches(text)) "?" else "."
        }
        return text
    }

    private fun parseSpeakerVector(json: String): FloatArray? = runCatching {
        val array = JSONObject(json).optJSONArray("spk") ?: return@runCatching null
        if (array.length() < 8) return@runCatching null
        FloatArray(array.length()) { index -> array.optDouble(index).toFloat() }
    }.getOrNull()

    private class SpeakerClusterer {
        private val centers = mutableListOf<FloatArray>()

        fun assign(vector: FloatArray?): String? {
            if (vector == null || vector.isEmpty()) return null
            var bestIndex = -1
            var bestScore = -1f
            centers.forEachIndexed { index, center ->
                if (center.size != vector.size) return@forEachIndexed
                var dot = 0.0
                var left = 0.0
                var right = 0.0
                for (i in vector.indices) {
                    dot += vector[i] * center[i]
                    left += vector[i] * vector[i]
                    right += center[i] * center[i]
                }
                val score = if (left > 0.0 && right > 0.0) (dot / kotlin.math.sqrt(left * right)).toFloat() else -1f
                if (score > bestScore) { bestScore = score; bestIndex = index }
            }
            if (bestIndex >= 0 && bestScore >= 0.72f) {
                val center = centers[bestIndex]
                for (i in center.indices) center[i] = center[i] * 0.8f + vector[i] * 0.2f
                return "Спикер " + (bestIndex + 1)
            }
            centers += vector.copyOf()
            return "Спикер " + centers.size
        }
    }

    fun clearTranscript() {
        mutableState.value = mutableState.value.copy(text = "", partial = "")
    }

    private fun parseText(json: String, field: String = "text"): String =
        runCatching { JSONObject(json).optString(field).trim() }.getOrDefault("")

    private fun modelDirectory(context: Context): File =
        File(context.filesDir, "speech-model/$MODEL_NAME")

    private fun speakerModelDirectory(context: Context): File =
        File(context.filesDir, "speech-model/$SPEAKER_MODEL_NAME")

    private fun isSpeakerModelInstalled(context: Context): Boolean {
        val directory = speakerModelDirectory(context)
        return File(directory, "mfcc.conf").isFile &&
            File(directory, "final.ext.raw").isFile &&
            File(directory, "mean.vec").isFile &&
            File(directory, "transform.mat").isFile
    }

    private fun isModelInstalled(context: Context): Boolean {
        val directory = modelDirectory(context)
        return File(directory, "am/final.mdl").isFile &&
            File(directory, "conf/mfcc.conf").isFile
    }

    private fun isCurrentModelInstalled(): Boolean {
        val contextPath = currentModelPath ?: return false
        return File(contextPath, "am/final.mdl").isFile
    }

    @Volatile
    private var currentModelPath: String? = null

    private fun copyDirectory(source: File, destination: File) {
        source.walkTopDown().forEach { file ->
            val relative = file.relativeTo(source).path
            val output = if (relative == ".") destination else File(destination, relative)
            if (file.isDirectory) {
                output.mkdirs()
            } else {
                output.parentFile?.mkdirs()
                file.copyTo(output, overwrite = true)
            }
        }
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) file.listFiles()?.forEach(::deleteRecursively)
        file.delete()
    }

    private class Pcm16Resampler {
        private var sourceRate = 0
        private var accumulator = 0L

        fun convert(bytes: ByteArray, sampleRate: Int, channels: Int): ByteArray {
            if (sampleRate <= 0 || channels <= 0) return ByteArray(0)
            if (sampleRate != sourceRate) {
                sourceRate = sampleRate
                accumulator = 0
            }

            val frameSize = channels * 2
            val frames = bytes.size / frameSize
            if (frames == 0) return ByteArray(0)

            val output = ByteArrayOutputStream(max(64, frames * 2 * TARGET_SAMPLE_RATE / sampleRate))
            for (frame in 0 until frames) {
                var sum = 0
                val frameOffset = frame * frameSize
                for (channel in 0 until channels) {
                    val offset = frameOffset + channel * 2
                    val low = bytes[offset].toInt() and 0xff
                    val high = bytes[offset + 1].toInt()
                    sum += ((high shl 8) or low).toShort().toInt()
                }
                val monoSample = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

                accumulator += TARGET_SAMPLE_RATE
                while (accumulator >= sampleRate) {
                    output.write(monoSample and 0xff)
                    output.write((monoSample shr 8) and 0xff)
                    accumulator -= sampleRate.toLong()
                }
            }
            return output.toByteArray()
        }
    }
}
