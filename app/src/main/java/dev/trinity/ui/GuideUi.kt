package dev.trinity.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import dev.trinity.SetupGuide
import dev.trinity.SetupGuide.Language
import dev.trinity.SetupGuide.Topic
import dev.trinity.TrinityApp
import dev.trinity.voice.EyeState
import dev.trinity.voice.wakeword.WakeWordCatalog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun GuideCaption(
    card: SetupGuide.Card,
    language: Language,
    autoPlay: Boolean = false,
    eyeColor: Color = Accent,
    eyeState: EyeState = EyeState.IDLE,
    onAutoPlay: () -> Unit = {},
    narrationAllowed: Boolean = true,
    practiceSpeaker: GuideSpeaker? = null,
) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val speaker = practiceSpeaker ?: remember(card, language, context) { GuideSpeaker(context) }
    DisposableEffect(speaker, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) speaker.stop()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); speaker.close() }
    }
    LaunchedEffect(speaker, narrationAllowed) { if (!narrationAllowed) speaker.stop() }
    LaunchedEffect(speaker, autoPlay) {
        if (autoPlay) {
            owner.lifecycle.withStarted {
                onAutoPlay()
                speaker.play(language, card.line)
            }
        }
    }

    Eyes(if (speaker.speaking) EyeState.SPEAKING else eyeState, 0f, eyeColor, Modifier.fillMaxWidth().height(104.dp))
    Text(card.line, color = Color.White, fontSize = 16.sp)
    card.example?.let { Text(it, color = Accent, fontSize = 16.sp) }
    SecondaryButton(if (speaker.speaking) language.text("Ansage stoppen", "Stop narration")
        else language.text("Ansage anhören", "Play narration"), enabled = narrationAllowed) {
        if (speaker.speaking) speaker.stop() else speaker.play(language, card.line)
    }
    if (speaker.unavailable) Hint(language.text(
        "Keine lokale Vorlesestimme für diese Sprache verfügbar. Lies oben einfach weiter.",
        "No offline narration voice is available for this language. You can keep reading above.",
    ))
}

@Composable
internal fun VoiceGuide(practice: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val rt = TrinityApp.runtime
    val context = LocalContext.current
    val cfg by rt.store.config.collectAsState()
    val language = Language.from(cfg.system.language)
    val wake = remember(context, cfg.system.wakeWord) {
        WakeWordCatalog.list(context).firstOrNull { it.id == cfg.system.wakeWord }?.phrase
            ?: cfg.system.wakeWord.replace('_', ' ')
    }
    val topics = remember(practice) {
        if (practice) listOf(Topic.FIRST_REPLY, Topic.EXAMPLE, Topic.HELP) else Topic.entries.toList()
    }
    var page by rememberSaveable { mutableStateOf(0) }
    val topic = topics[page]
    val card = SetupGuide.card(topic, language, wake, cfg.system.assistantName, localStt = cfg.system.sttEngine == "whisper")
    val voiceEvents = remember(rt) {
        rt.voice.status.map { Triple(it.state, it.lastAnswer, it.micActive) }.distinctUntilChanged()
    }
    val voice by voiceEvents.collectAsState(initial = Triple(EyeState.IDLE, "", false))
    // Capture a completed turn observed here, never a reply left over from an earlier conversation.
    var heardCue by remember(topic) { mutableStateOf(false) }
    var firstReply by remember(topic) { mutableStateOf<String?>(null) }
    LaunchedEffect(topic, voice) {
        if (topic == Topic.FIRST_REPLY) when (voice.first) {
            EyeState.LISTENING -> heardCue = true
            EyeState.HAPPY -> if (heardCue && voice.second.isNotBlank()) firstReply = voice.second
            EyeState.IDLE, EyeState.ERROR, EyeState.MUTED -> heardCue = false
            else -> Unit
        }
    }
    var speechReady by remember { mutableStateOf(false) }
    var voiceReady by remember { mutableStateOf(false) }
    var hasMic by remember { mutableStateOf(false) }
    LaunchedEffect(topic, context) {
        if (topic == Topic.FIRST_REPLY) while (true) {
            speechReady = rt.sttReadyNow()
            voiceReady = rt.tts.ready
            hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            delay(600)
        }
    }

    val goBack: () -> Unit = { if (page == 0) onBack() else page-- }
    androidx.activity.compose.BackHandler(onBack = goBack)
    key(topic) {
        Page(card.title, onBack = goBack) {
            Hint(language.text("Einführung", "Guide") + " · " + (page + 1) + "/" + topics.size)
            val speaker = remember(card, language, context) { GuideSpeaker(context) }
            GuideCaption(card, language, eyeColor = Color(cfg.system.eyeColor),
                eyeState = if (topic == Topic.FIRST_REPLY) voice.first else EyeState.IDLE,
                narrationAllowed = voice.first in setOf(EyeState.IDLE, EyeState.MUTED, EyeState.ERROR, EyeState.CONFUSED),
                practiceSpeaker = speaker)
            if (topic == Topic.FIRST_REPLY) {
                if (!hasMic || cfg.muted) Hint(language.text(
                    "Das Mikrofon ist aus. Du kannst es in den App- oder Trinity-Einstellungen aktivieren.",
                    "The microphone is off. Enable it in Android or Trinity Settings.",
                ))
                else if (!speechReady) Hint(language.text(
                    "Die Spracherkennung ist noch nicht bereit. Warte auf die Downloads oder mach ohne Sprachtest weiter.",
                    "Speech recognition isn't ready yet. Wait for the downloads or continue without the voice test.",
                ))
                else if (!voiceReady) Hint(language.text(
                    "Die Stimme lädt noch. Meine Antwort erscheint hier auch als Text.",
                    "My voice is still loading. My reply will also appear here as text.",
                ))
                SecondaryButton(language.text("Sprechen statt Weckphrase", "Speak without wake phrase"),
                    enabled = hasMic && voice.third && voice.first in setOf(EyeState.IDLE, EyeState.CONFUSED) && speechReady && !cfg.muted) {
                    speaker.stop()
                    val current = rt.voice.status.value
                    if (current.state in setOf(EyeState.IDLE, EyeState.CONFUSED) && current.micActive && !rt.store.current.muted) {
                        rt.voice.triggerPushToTalk()
                    }
                }
                firstReply?.let { Section(language.text("Antwort auf diesem Gerät", "Reply on this phone")) { Text(it) } }
            }
            PrimaryButton(if (page == topics.lastIndex) language.text("Fertig", "Done") else language.text("Weiter", "Next")) {
                if (page == topics.lastIndex) onDone() else page++
            }
            SecondaryButton(language.text("Einführung beenden", "Leave guide"), onClick = onDone)
        }
    }
}
