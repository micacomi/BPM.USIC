package com.bpmusic.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bpmusic.mobile.App
import kotlinx.coroutines.launch

/**
 * PAR-Q+ style pre-participation screening. This is not a formality. The app is
 * about to change how hard someone works based on their heart rate, and a
 * person with an undiagnosed cardiac issue is exactly who should not be pushed
 * by a phone.
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val profile by App.components.profileStore.profile.collectAsStateCompat()

    var age by remember { mutableStateOf(profile.age.toString()) }
    var weight by remember { mutableStateOf(profile.weightKg?.toInt()?.toString().orEmpty()) }
    var screening by remember { mutableStateOf(profile.screening) }
    var accepted by remember { mutableStateOf(false) }
    var confirmErase by remember { mutableStateOf(false) }

    Page(
        dock = {
            PrimaryAction(
                "Continue",
                enabled = accepted && age.toIntOrNull() != null,
                onClick = {
                    scope.launch {
                        App.components.profileStore.update {
                            it.copy(
                                age = age.toIntOrNull()?.coerceIn(12, 100) ?: 30,
                                weightKg = weight.toIntOrNull()?.takeIf { it in 30..250 }?.toDouble(),
                                screening = screening.copy(acknowledgedDisclaimer = true),
                                onboardingComplete = true,
                            )
                        }
                        onDone()
                    }
                },
            )
        },
    ) {
        Gap(12)
        Text("Before we start", style = MaterialTheme.typography.headlineLarge, color = Bpm.Text)
        Gap(6)
        Lead(
            "BPM:USIC changes your music to match your heart. To do that safely it needs " +
                "to know a little about you. Nothing here leaves your phone."
        )

        Gap(22)
        OutlinedTextField(
            value = age,
            onValueChange = { age = it.filter(Char::isDigit).take(3) },
            label = { Text("Your age") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        )
        Text(
            "Used to estimate your maximum heart rate.",
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = Bpm.Muted,
        )

        Gap(16)
        OutlinedTextField(
            value = weight,
            onValueChange = { weight = it.filter(Char::isDigit).take(3) },
            label = { Text("Your weight in kg (optional)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
        )
        Text(
            "Only used to estimate calories after a session. Leave it empty to skip.",
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            color = Bpm.Muted,
        )

        Gap(22)
        SectionLabel("Health questions")
        Panel {
            ScreeningQuestion(
                "Has a doctor ever said you have a heart condition?",
                screening.diagnosedHeartCondition,
            ) { screening = screening.copy(diagnosedHeartCondition = it) }
            ScreeningQuestion(
                "Do you get chest pain during physical activity?",
                screening.chestPainWithActivity,
            ) { screening = screening.copy(chestPainWithActivity = it) }
            ScreeningQuestion(
                "Do you lose balance from dizziness, or ever lose consciousness?",
                screening.dizzinessOrFainting,
            ) { screening = screening.copy(dizzinessOrFainting = it) }
            ScreeningQuestion(
                "Do you take medication for blood pressure or a heart condition?",
                screening.bloodPressureOrHeartMedication,
            ) { screening = screening.copy(bloodPressureOrHeartMedication = it) }
            ScreeningQuestion(
                "Do you have a pacemaker or ICD?",
                screening.pacemakerOrIcd,
            ) { screening = screening.copy(pacemakerOrIcd = it) }
            ScreeningQuestion(
                "Are you pregnant?",
                screening.pregnant,
            ) { screening = screening.copy(pregnant = it) }
            ScreeningQuestion(
                "Any other reason you should not do physical activity?",
                screening.otherReasonNotToExercise,
            ) { screening = screening.copy(otherReasonNotToExercise = it) }
        }

        if (screening.anyFlag) {
            Gap(14)
            Notice(
                "Please talk to a doctor before using adaptive workouts. " +
                    if (screening.blockAdaptiveMode) {
                        "Optical sensors do not read paced rhythms reliably, so adaptive tempo stays " +
                            "switched off. You can still play your music normally."
                    } else {
                        "The app will run with a much lower intensity ceiling."
                    },
                Tone.CAUTION,
            )
        }

        Gap(22)
        SectionLabel("Disclaimer")
        Panel(accent = if (accepted) Bpm.Tempo else null, onClick = { accepted = !accepted }) {
            Text(
                "BPM:USIC is an entertainment and fitness app, not a medical device. It does not " +
                    "diagnose, monitor or treat any condition. Heart rate from a consumer wearable " +
                    "is an estimate and can be wrong. If you feel unwell, stop immediately.",
                style = MaterialTheme.typography.bodySmall,
                color = Bpm.Muted,
            )
            Gap(10)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = accepted,
                    onCheckedChange = { accepted = it },
                    colors = CheckboxDefaults.colors(checkedColor = Bpm.Tempo, checkmarkColor = Bpm.OnTempo),
                )
                Text("I understand", style = MaterialTheme.typography.titleSmall, color = Bpm.Text)
            }
        }

        // Right to erasure. Only offered once there is something to erase.
        if (profile.onboardingComplete) {
            Gap(28)
            SectionLabel("Your data")
            Text(
                "Your health answers, heart rates, session history and what you like are kept only " +
                    "on this phone. You can delete all of it here. Your music library and Spotify " +
                    "connection stay.",
                style = MaterialTheme.typography.bodySmall,
                color = Bpm.Muted,
            )
            Gap(10)
            SecondaryAction("Delete my data", onClick = { confirmErase = true })
        }

        Gap(12)
    }

    if (confirmErase) {
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            containerColor = Bpm.Panel,
            title = { Text("Delete all your data?", color = Bpm.Text) },
            text = {
                Text(
                    "Your profile, health answers, every saved session and everything the app has " +
                        "learned about what you like will be deleted from this phone. This cannot be undone.",
                    color = Bpm.Muted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmErase = false
                    scope.launch { App.components.eraseMyData() }
                }) { Text("Delete", color = Bpm.Stop) }
            },
            dismissButton = {
                TextButton(onClick = { confirmErase = false }) { Text("Keep", color = Bpm.Text) }
            },
        )
    }
}

@Composable
private fun ScreeningQuestion(
    question: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(question, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = Bpm.Text)
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Bpm.Ink,
                checkedTrackColor = Bpm.Caution,
                uncheckedThumbColor = Bpm.Muted,
                uncheckedTrackColor = Bpm.PanelRaised,
                uncheckedBorderColor = Bpm.Line,
            ),
        )
    }
}
