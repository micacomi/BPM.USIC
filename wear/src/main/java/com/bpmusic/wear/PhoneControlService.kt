package com.bpmusic.wear

import com.bpmusic.core.Protocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

/** Lets the phone start and stop the sensor, and mirror session state back. */
class PhoneControlService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            Protocol.PATH_CONTROL -> when (String(event.data)) {
                "start" -> HeartRateService.start(this)
                "stop" -> HeartRateService.stop(this)
            }
            Protocol.PATH_SESSION_STATE -> {
                // Positional fields, and getOrNull everywhere, so a phone that
                // sends more than this build understands does no harm.
                val parts = String(event.data).split(";")
                HeartRateService.State.musicBpm.value = parts.getOrNull(0)?.toDoubleOrNull()
                HeartRateService.State.safety.value = parts.getOrNull(1) ?: "OK"
                HeartRateService.State.mode.value = parts.getOrNull(2).orEmpty()
                HeartRateService.State.intensity.value =
                    parts.getOrNull(3)?.toDoubleOrNull() ?: 0.0
                HeartRateService.State.trackTitle.value = parts.getOrNull(4).orEmpty()
            }
        }
    }
}
