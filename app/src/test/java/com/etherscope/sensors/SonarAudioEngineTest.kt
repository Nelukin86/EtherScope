package com.etherscope.sensors

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

class SonarAudioEngineTest {

    @Test
    fun sweepPulseAndTargetPingWavBuffers_haveValidRiffHeadersAndCleanPcmSignal() {
        val sweepWav = SonarAudioEngine.synthesizeSweepPulseWav(sampleRate = 44_100)
        val pingWav = SonarAudioEngine.synthesizeTargetPingWav(sampleRate = 44_100)

        verifyWavStructureAndSignal(
            wavBytes = sweepWav,
            expectedDurationMs = 140,
            expectedSampleRate = 44_100,
            expectedMinPeak = 4_000,
            expectedMaxPeak = 13_000
        )

        verifyWavStructureAndSignal(
            wavBytes = pingWav,
            expectedDurationMs = 240,
            expectedSampleRate = 44_100,
            expectedMinPeak = 12_000,
            expectedMaxPeak = 32_767
        )

        // Verify secondary +65ms echo presence in target_ping.wav (around sample ~ 0.068s * 44100 = 3000)
        val buf = ByteBuffer.wrap(pingWav, 44, pingWav.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray((pingWav.size - 44) / 2) { buf.short }
        var preEchoPeak = 0
        for (i in 2500..2800) {
            preEchoPeak = maxOf(preEchoPeak, abs(samples[i].toInt()))
        }
        var postEchoPeak = 0
        for (i in 2950..3400) {
            postEchoPeak = maxOf(postEchoPeak, abs(samples[i].toInt()))
        }
        assertTrue(
            "Expected +65ms echo boost ($postEchoPeak > $preEchoPeak)",
            postEchoPeak > preEchoPeak
        )
    }

    @Test
    fun stereoPanoramaAndRateScaling_reflectBearingAndDistance() {
        val (leftL, rightL) = SonarAudioEngine.computeStereoVolumes(
            distanceM = 2.0f,
            maxRangeM = 15.0f,
            bearingDeg = -55.0f
        )
        assertTrue("Left target should pan strongly to left channel ($leftL > $rightL)", leftL > rightL * 2.5f)

        val (leftR, rightR) = SonarAudioEngine.computeStereoVolumes(
            distanceM = 2.0f,
            maxRangeM = 15.0f,
            bearingDeg = +55.0f
        )
        assertTrue("Right target should pan strongly to right channel ($rightR > $leftR)", rightR > leftR * 2.5f)

        val nearRate = SonarAudioEngine.computePlaybackRate(distanceM = 0.5f, maxRangeM = 30.0f)
        val farRate = SonarAudioEngine.computePlaybackRate(distanceM = 28.0f, maxRangeM = 30.0f)
        assertTrue("Near rate ($nearRate) must exceed far rate ($farRate)", nearRate > farRate)
        assertTrue(nearRate in 0.96f..1.12f && farRate in 0.96f..1.12f)
    }

    private fun verifyWavStructureAndSignal(
        wavBytes: ByteArray,
        expectedDurationMs: Int,
        expectedSampleRate: Int,
        expectedMinPeak: Int,
        expectedMaxPeak: Int
    ) {
        assertTrue("WAV must be larger than 44-byte header", wavBytes.size > 44)

        val header = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        val riffTag = String(wavBytes, 0, 4, StandardCharsets.US_ASCII)
        val riffChunkSize = header.getInt(4)
        val waveTag = String(wavBytes, 8, 4, StandardCharsets.US_ASCII)
        val fmtTag = String(wavBytes, 12, 4, StandardCharsets.US_ASCII)
        val fmtChunkSize = header.getInt(16)
        val audioFormat = header.getShort(20).toInt()
        val numChannels = header.getShort(22).toInt()
        val sampleRate = header.getInt(24)
        val byteRate = header.getInt(28)
        val blockAlign = header.getShort(32).toInt()
        val bitsPerSample = header.getShort(34).toInt()
        val dataTag = String(wavBytes, 36, 4, StandardCharsets.US_ASCII)
        val dataChunkSize = header.getInt(40)

        assertEquals("RIFF", riffTag)
        assertEquals(wavBytes.size - 8, riffChunkSize)
        assertEquals("WAVE", waveTag)
        assertEquals("fmt ", fmtTag)
        assertEquals(16, fmtChunkSize)
        assertEquals(1, audioFormat)
        assertEquals(1, numChannels)
        assertEquals(expectedSampleRate, sampleRate)
        assertEquals(expectedSampleRate * 2, byteRate)
        assertEquals(2, blockAlign)
        assertEquals(16, bitsPerSample)
        assertEquals("data", dataTag)

        val expectedSamples = (expectedSampleRate * expectedDurationMs) / 1000
        assertEquals(expectedSamples * 2, dataChunkSize)
        assertEquals(44 + dataChunkSize, wavBytes.size)

        // Verify zero click at boundary & valid finite dynamic range without overflow
        val firstSample = header.getShort(44).toInt()
        val lastSample = header.getShort(wavBytes.size - 2).toInt()
        assertEquals("Start sample should begin at 0 (click-free attack)", 0, firstSample)
        assertTrue("End sample should fade cleanly near 0, got $lastSample", abs(lastSample) <= 25)

        var peakAbs = 0
        var offset = 44
        while (offset + 1 < wavBytes.size) {
            val s = header.getShort(offset).toInt()
            val a = abs(s)
            assertTrue("16-bit PCM sample out of range: $s", s in -32767..32767)
            if (a > peakAbs) peakAbs = a
            offset += 2
        }
        assertTrue(
            "Peak amplitude $peakAbs outside expected range [$expectedMinPeak..$expectedMaxPeak]",
            peakAbs in expectedMinPeak..expectedMaxPeak
        )
    }
}
