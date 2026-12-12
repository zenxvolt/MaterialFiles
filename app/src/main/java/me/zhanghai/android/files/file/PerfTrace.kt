package me.zhanghai.android.files.file

import java.util.concurrent.atomic.AtomicLong

// TEMPORARY: timing for diagnosing slow directory loads. Remove before merging.
object PerfTrace {
    const val TAG = "MFPerf"
    val collationNanos = AtomicLong()
    val attributesNanos = AtomicLong()
    val mimeTypeNanos = AtomicLong()
    val symlinkNanos = AtomicLong()

    fun reset() {
        collationNanos.set(0)
        attributesNanos.set(0)
        mimeTypeNanos.set(0)
        symlinkNanos.set(0)
    }

    fun ms(nanos: Long): Long = nanos / 1_000_000
}
