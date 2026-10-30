package io.github.bogdanr.polyorama.core.telemetry

/** Reconcile only one storage volume. Reject incomplete/inconsistent measurements. */
object StorageBreakdown {
    data class Parts(val polyorama: Long, val otherApps: Long, val osOther: Long, val free: Long)
    fun split(total: Long, free: Long, polyorama: Long, allApps: Long): Parts? {
        if (total <= 0 || free !in 0..total || polyorama < 0 || allApps < polyorama) return null
        val used = total - free
        if (allApps > used) return null
        return Parts(polyorama, allApps - polyorama, used - allApps, free)
    }
}
