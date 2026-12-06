package dev.trinity.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import dev.trinity.TrinityApp
import kotlinx.coroutines.launch

/** Settings section: guided training of the assistant's name (10 takes + room noise). */
@Composable
fun NameTrainingSection() {
    val rt = TrinityApp.runtime
    val cfg by rt.store.config.collectAsState()
    val st by rt.nameTraining.state.collectAsState()
    val sys = cfg.system
    val scope = rememberCoroutineScope()
    val de = sys.language != "en"
    var step by remember { mutableIntStateOf(-1) } // -1 idle, 0..n-1 takes, n room, n+1 done
    var note by remember { mutableStateOf("") }
    val prompts = rt.nameTraining.prompts
    val name = sys.assistantName

    Section("Name training (all devices)") {
        Hint(if (de) "$name reagiert dann auch einfach auf ihren Namen – trainiert mit deiner Stimme. „Hey Luna“ bleibt zusätzlich aktiv." else "$name then also reacts to just her name – trained with your voice. The wake word keeps working too.")
        if (sys.nameTemplates.isNotEmpty() && step < 0) {
            SwitchRow(if (de) "Auf „${sys.nameWord}“ reagieren" else "React to \"${sys.nameWord}\"", sys.nameEnabled) { v -> scope.launch { rt.cluster.updateSystemConfig { it.copy(nameEnabled = v) } } }
            SliderRow(if (de) "Empfindlichkeit" else "Sensitivity", sys.nameSensitivity, -0.05f..0.05f, { if (it > 0.005f) "higher" else if (it < -0.005f) "lower" else "calibrated" }) { v ->
                scope.launch { rt.cluster.updateSystemConfig { it.copy(nameSensitivity = v) } }
            }
            Hint((if (de) "Trainiert" else "Trained") + ": ${sys.nameTemplates.size} templates · threshold ${"%.2f".format(sys.nameThreshold)}")
        }
        when {
            step < 0 -> {
                PrimaryButton(if (sys.nameTemplates.isEmpty()) (if (de) "Namen trainieren" else "Train the name") else (if (de) "Neu trainieren" else "Train again")) {
                    rt.nameTraining.clear(); note = ""; step = 0
                }
                if (sys.nameTemplates.isNotEmpty()) SecondaryButton(if (de) "Training löschen" else "Delete training") { scope.launch { rt.nameTraining.forget() } }
                if (note.isNotEmpty()) Hint(note)
            }
            step < prompts.size -> {
                val p = prompts[step]
                Text("${step + 1}/${prompts.size}: " + (if (de) p.de else p.en) + " – „$name“", color = Color.White, fontSize = 18.sp)
                if (st.busy == "take") Hint(if (de) "Ich höre zu … (Pegel ${st.lastLevelDb.toInt()} dB)" else "Listening … (level ${st.lastLevelDb.toInt()} dB)")
                else PrimaryButton(if (de) "Aufnehmen" else "Record") {
                    scope.launch {
                        val ok = runCatching { rt.nameTraining.recordTake() != null }.getOrDefault(false)
                        if (ok) { note = ""; step++ } else note = if (de) "Nichts gehört – bitte nochmal." else "Nothing heard – please again."
                    }
                }
                if (note.isNotEmpty()) Hint(note)
                SecondaryButton(if (de) "Abbrechen" else "Cancel") { rt.nameTraining.clear(); step = -1 }
            }
            step == prompts.size -> {
                Text(if (de) "Zum Schluss 4 Sekunden ganz still sein (Raumgeräusch)." else "Finally, stay quiet for 4 seconds (room noise).", color = Color.White, fontSize = 18.sp)
                if (st.busy.isNotEmpty()) Hint(if (st.busy == "training") (if (de) "Trainiere …" else "Training …") else (if (de) "Messe Raumgeräusch …" else "Measuring room noise …"))
                else PrimaryButton(if (de) "Messen & trainieren" else "Measure & train") {
                    scope.launch {
                        note = runCatching {
                            rt.nameTraining.recordRoom()
                            val r = rt.nameTraining.train(name)
                            (if (de) "Fertig: ${r.takes} Aufnahmen gelernt" else "Done: learned ${r.takes} takes") + (if (r.rejected > 0) " (${r.rejected} unclear skipped)" else "")
                        }.getOrElse { (if (de) "Training fehlgeschlagen: " else "Training failed: ") + it.message }
                        step = -1
                    }
                }
            }
        }
    }
}
