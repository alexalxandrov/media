package ru.alexalxandrov.media.speech

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

@UnstableApi
class LiveTranscriptionAudioProcessor : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.channelCount > 0 &&
            inputAudioFormat.sampleRate > 0
        ) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size <= 0) return

        val captured = ByteArray(size)
        inputBuffer.get(captured)

        LiveTranscriber.offerAudio(
            bytes = captured,
            sampleRate = inputAudioFormat.sampleRate,
            channels = inputAudioFormat.channelCount
        )

        val output = replaceOutputBuffer(size)
        output.put(captured)
        output.flip()
    }
}
