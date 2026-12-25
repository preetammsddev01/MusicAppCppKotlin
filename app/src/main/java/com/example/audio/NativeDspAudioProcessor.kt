package com.example.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.example.data.model.EqualizerState
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
class NativeDspAudioProcessor(
    private val onStateChanged: (isConfigured: Boolean, isProcessingActive: Boolean) -> Unit
) : BaseAudioProcessor() {

    private var nativeHandle: Long = NativeDspBridge.create()
    private var encodingType: Int = ENCODING_PCM_16
    @Volatile
    private var processingActiveCached: Boolean = false
    @Volatile
    private var lastReportedConfigured: Boolean? = null
    @Volatile
    private var lastReportedActive: Boolean? = null

    private fun emitStateIfChanged(isConfigured: Boolean, isProcessingActive: Boolean) {
        if (lastReportedConfigured == isConfigured && lastReportedActive == isProcessingActive) {
            return
        }
        lastReportedConfigured = isConfigured
        lastReportedActive = isProcessingActive
        onStateChanged(isConfigured, isProcessingActive)
    }

    @Synchronized
    fun updateDspState(state: EqualizerState) {
        ensureHandle()
        val gains = FloatArray(10) { idx -> state.bandLevelsDb.getOrElse(idx) { 0f } }
        NativeDspBridge.updateParameters(
            handle = nativeHandle,
            enabled = state.isDspEnabled,
            bandGainsDb = gains,
            bassBoostStrength = state.bassBoostStrength,
            virtualizerStrength = state.virtualizerStrength,
            hiResClarityStrength = state.hiResClarityStrength
        )
        val active = isProcessingActiveNow()
        processingActiveCached = active
        emitStateIfChanged(outputAudioFormat != AudioFormat.NOT_SET, active)
    }

    fun isProcessingActiveNow(): Boolean {
        return NativeDspBridge.isProcessingActive(nativeHandle)
    }

    override fun isActive(): Boolean {
        return NativeDspBridge.isNativeLoaded && super.isActive()
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (!NativeDspBridge.isNativeLoaded) {
            processingActiveCached = false
            emitStateIfChanged(false, false)
            return AudioFormat.NOT_SET
        }
        val mappedEncoding = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> ENCODING_PCM_16
            C.ENCODING_PCM_24BIT -> ENCODING_PCM_24
            C.ENCODING_PCM_32BIT -> ENCODING_PCM_32
            C.ENCODING_PCM_FLOAT -> ENCODING_PCM_FLOAT
            else -> throw UnhandledAudioFormatException(inputAudioFormat)
        }
        if (inputAudioFormat.channelCount !in 1..8) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }

        encodingType = mappedEncoding
        ensureHandle()
        NativeDspBridge.configure(
            handle = nativeHandle,
            sampleRateHz = inputAudioFormat.sampleRate,
            channelCount = inputAudioFormat.channelCount,
            encodingType = encodingType
        )
        val active = isProcessingActiveNow()
        processingActiveCached = active
        emitStateIfChanged(true, active)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val frameBytes = inputAudioFormat.bytesPerFrame.coerceAtLeast(1)
        val frameCount = remaining / frameBytes
        if (frameCount <= 0) return

        val byteCount = frameCount * frameBytes
        val outBuffer = replaceOutputBuffer(byteCount)

        if (!processingActiveCached) {
            // Bit-exact zero-modification bypass copy (strictly frame-aligned)
            val origLimit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + byteCount)
            outBuffer.put(inputBuffer)
            inputBuffer.limit(origLimit)
            outBuffer.flip()
            return
        }

        if (inputBuffer.isDirect && outBuffer.isDirect) {
            val processed = NativeDspBridge.processDirectBuffer(
                handle = nativeHandle,
                inputBuffer = inputBuffer,
                inputOffsetBytes = inputBuffer.position(),
                outputBuffer = outBuffer,
                frameCount = frameCount
            )
            if (processed) {
                inputBuffer.position(inputBuffer.position() + byteCount)
                outBuffer.position(0)
                outBuffer.limit(byteCount)
                return
            }
        }

        // Safe fallback if upstream buffer was heap-backed: copy into direct outBuffer, process in-place
        val origLimit = inputBuffer.limit()
        inputBuffer.limit(inputBuffer.position() + byteCount)
        outBuffer.put(inputBuffer)
        inputBuffer.limit(origLimit)
        outBuffer.position(0)
        outBuffer.limit(byteCount)
        if (outBuffer.isDirect) {
            NativeDspBridge.processDirectBuffer(
                handle = nativeHandle,
                inputBuffer = outBuffer,
                inputOffsetBytes = 0,
                outputBuffer = outBuffer,
                frameCount = frameCount
            )
        }
    }

    override fun onFlush() {
        NativeDspBridge.resetState(nativeHandle)
    }

    override fun onReset() {
        NativeDspBridge.resetState(nativeHandle)
        emitStateIfChanged(false, isProcessingActiveNow())
    }

    @Synchronized
    fun releaseNative() {
        if (nativeHandle != 0L) {
            NativeDspBridge.destroy(nativeHandle)
            nativeHandle = 0L
        }
    }

    @Synchronized
    private fun ensureHandle() {
        if (nativeHandle == 0L && NativeDspBridge.isNativeLoaded) {
            nativeHandle = NativeDspBridge.create()
        }
    }

    companion object {
        private const val ENCODING_PCM_16 = 0
        private const val ENCODING_PCM_24 = 1
        private const val ENCODING_PCM_32 = 2
        private const val ENCODING_PCM_FLOAT = 3
    }
}
