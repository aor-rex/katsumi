package dev.katsumi.data.sync

/**
 * Maps between the device clock (all Room and outbox timestamps) and AniList's
 * server clock (`MediaList.updatedAt` is server Unix seconds).
 *
 * A wrong device clock used to make newest-change-wins one-sided: a phone set
 * in the future always won, a phone set in the past always lost. The offset
 * (`server − device`) is learned from the HTTP `Date` header of every AniList
 * response ([observeServerTime]); local timestamps are converted to server time
 * before comparing, and remote stamps are converted back to device time before
 * they are written to Room. With no observed header the offset stays 0 (the
 * previous behaviour). Changes within [TOLERANCE_MS] count as a tie.
 */
class SyncClock(private val deviceNow: () -> Long = System::currentTimeMillis) {
    @Volatile
    var offsetMs: Long = 0L
        private set

    fun setOffset(offset: Long) {
        offsetMs = offset
    }

    /** Learns `server − device` from a server timestamp observed now (e.g. an HTTP Date header). */
    fun observeServerTime(serverMs: Long, atDeviceMs: Long = deviceNow()) {
        offsetMs = serverMs - atDeviceMs
    }

    /** A device-clock timestamp (Room / outbox) in server-clock millis. */
    fun deviceToServer(deviceMs: Long): Long = deviceMs + offsetMs

    /** A server-clock timestamp (remote updatedAt) in device-clock millis. */
    fun serverToDevice(serverMs: Long): Long = serverMs - offsetMs

    companion object {
        /**
         * Changes within 5 s of each other count as a tie (HTTP Date has 1 s
         * resolution and response latency adds a little; the offset removes the
         * gross skew).
         */
        const val TOLERANCE_MS = 5_000L

        /**
         * Newest-change-wins comparison in server time: remote wins only when it
         * is newer than the local change (device time + [offsetMs]) by more than
         * [toleranceMs]. Local wins on ties and inside the tolerance window.
         */
        fun remoteWins(
            remoteAtMs: Long,
            localAtDeviceMs: Long,
            offsetMs: Long,
            toleranceMs: Long = TOLERANCE_MS,
        ): Boolean = remoteAtMs > localAtDeviceMs + offsetMs + toleranceMs
    }
}
