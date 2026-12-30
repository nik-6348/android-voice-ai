package com.nik.voiceassistant.audio

import java.util.concurrent.atomic.AtomicInteger

/**
 * Fixed-slot PCM ring pool that eliminates per-frame ByteArray allocations (~30 frames/sec) during
 * continuous voice capture and in-call audio bridging while keeping a shared immutable silence frame
 * for noise-gate idle windows.
 */
class PcmRingPool(
    val chunkSizeBytes: Int = 1024,
    slotCount: Int = 48
) {
    private val slots: Array<ByteArray> = Array(slotCount.coerceAtLeast(1)) { ByteArray(chunkSizeBytes) }
    private val cursor = AtomicInteger(0)
    private val sharedSilence = ByteArray(chunkSizeBytes)

    /** Returns a zeroed PCM frame of [chunkSizeBytes] with zero heap allocation. */
    fun silenceFrame(): ByteArray = sharedSilence

    /** Returns the next ring slot [ByteArray] of [chunkSizeBytes] without allocating on the heap. */
    fun nextSlot(): ByteArray {
        val idx = (cursor.getAndIncrement() and 0x7FFF_FFFF) % slots.size
        return slots[idx]
    }

    /** Copies [len] bytes from [src] starting at [offset] into a pooled [ByteArray] if length matches. */
    fun copyChunk(src: ByteArray, offset: Int = 0, len: Int = src.size - offset): ByteArray {
        if (len != chunkSizeBytes) {
            return src.copyOfRange(offset, offset + len)
        }
        val dst = nextSlot()
        System.arraycopy(src, offset, dst, 0, len)
        return dst
    }
}
