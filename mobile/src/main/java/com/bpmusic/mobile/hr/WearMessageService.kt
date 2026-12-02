package com.bpmusic.mobile.hr

import android.util.Log
import com.bpmusic.core.Protocol
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class WearMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        Log.d("BPMusic", "got message path=${event.path}")
        // Like and skip pressed on the watch do what the phone's buttons do.
        if (event.path == Protocol.PATH_ACTION) {
            val engine = com.bpmusic.mobile.App.components.sessionEngine
            when (String(event.data)) {
                Protocol.ACTION_LIKE -> engine.toggleLike()
                Protocol.ACTION_SKIP -> engine.skip()
            }
            return
        }
        if (event.path == Protocol.PATH_CADENCE) {
            String(event.data).split(";").firstOrNull()?.toDoubleOrNull()?.let { spm ->
                WearHeartRateSource.Cadence.latest.value = spm to System.currentTimeMillis()
            }
            return
        }
        if (event.path != Protocol.PATH_HEART_RATE) return
        val decoded = Protocol.decodeHeartRate(event.data)
        if (decoded == null) {
            Log.e("BPMusic", "decode failed")
            return
        }
        val (bpm, _, accuracy) = decoded
        Log.d("BPMusic", "hr=$bpm")
        // Stamped with the phone's clock, not the watch's. The two can
        // disagree, and what matters downstream is how long ago the reading
        // arrived here.
        WearHeartRateSource.Bus.emit(HeartRateSample(bpm, System.currentTimeMillis(), accuracy))
    }
}