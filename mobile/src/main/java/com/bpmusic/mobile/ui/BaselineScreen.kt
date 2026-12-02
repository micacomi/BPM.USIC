package com.bpmusic.mobile.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.bpmusic.mobile.App
import com.bpmusic.mobile.session.BaselineProgress

/**
 * Three minutes sitting still. Everything downstream (Karvonen intensity, the
 * safety ceiling, the tempo mapping) is calibrated off this number, so it is
 * worth actually measuring rather than typing a guess.
 */
@Composable
fun BaselineScreen(onDone: () -> Unit, onSkip: () -> Unit) {
    val profile by App.components.profileStore.profile.collectAsStateCompat()
    var progress by remember { mutableStateOf<BaselineProgress?>(null) }
    var running by remember { mutableStateOf(false) }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        val components = App.components
        components.wearSource.start()
        components.baselineRecorder.record(components.wearSource).collect { p ->
            progress = p
            p.result?.let { rhr ->
                components.profileStore.update { it.copy(restingHrBpm = rhr) }
                running = false
            }
        }
    }

    val p = progress
    Page(
        dock = {
            when {
                p?.result != null -> PrimaryAction("Use this value", onClick = onDone)
                running -> SecondaryAction("Cancel", onClick = { running = false; progress = null })
                else -> {
                    PrimaryAction("Start measuring", onClick = { running = true })
                    Gap(8)
                    SecondaryAction("Keep ${profile.restingHrBpm.toInt()} bpm", onClick = onSkip)
                }
            }
        },
    ) {
        Lead(
            "Sit down, wear the watch snugly and stay still and quiet for three minutes. " +
                "Every effort level in the app is measured from this number."
        )
        Gap(20)

        Panel(accent = if (running) Bpm.Pulse.copy(alpha = 0.6f) else null) {
            Reading(
                value = p?.result ?: p?.currentHr ?: profile.restingHrBpm.takeIf { p == null },
                label = when {
                    p?.result != null -> "Your resting heart rate"
                    running -> "Heart, measuring"
                    else -> "Current resting value"
                },
                colour = Bpm.Pulse,
                trailing = { BeatDot(p?.currentHr?.takeIf { running }, size = 8) },
            )
            if (p != null && p.result == null) {
                Gap(8)
                JobProgress(
                    if (p.currentHr == null) "Waiting for the watch" else "${p.secondsElapsed} of ${p.secondsTotal} seconds",
                    p.secondsElapsed.toFloat() / p.secondsTotal.coerceAtLeast(1),
                )
            }
        }

    }
}
