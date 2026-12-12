package me.zhanghai.android.files.file

import java.util.concurrent.atomic.AtomicLong

// TEMPORARY: timing for diagnosing slow directory loads. Remove before merging.
object PerfTrace {
    const val TAG = "MFPerf"
    val collationNanos = AtomicLong()
    val attributesNanos = AtomicLong()
    val mimeTypeNanos = AtomicLong()
    val symlinkNanos = AtomicLong()
    val isHiddenNanos = AtomicLong()
    val rootCheckNanos = AtomicLong()
    val statNanos = AtomicLong()
    val ownerNanos = AtomicLong()
    val seLinuxNanos = AtomicLong()
    val iterationNanos = AtomicLong()

    fun detail(): String =
        "isHidden ${ms(isHiddenNanos.get())}, rootCheck ${ms(rootCheckNanos.get())}, " +
            "stat ${ms(statNanos.get())}, owner+group ${ms(ownerNanos.get())}, " +
            "selinux ${ms(seLinuxNanos.get())}, iteration ${ms(iterationNanos.get())}"

    fun reset() {
        collationNanos.set(0)
        attributesNanos.set(0)
        mimeTypeNanos.set(0)
        symlinkNanos.set(0)
        isHiddenNanos.set(0)
        rootCheckNanos.set(0)
        statNanos.set(0)
        ownerNanos.set(0)
        seLinuxNanos.set(0)
        iterationNanos.set(0)
    }

    fun ms(nanos: Long): Long = nanos / 1_000_000
}
