# Setup guide

On a new installation, Luna introduces Trinity using the animated eyes and captions. Choose
Deutsch or English on the welcome page; new systems default to Luna and **Hey Luna**. The guide
follows the existing Wi-Fi, create/join, device, model, and permission paths. The final setup page
keeps the web address and model downloads available. Skipping the guide keeps all of setup usable;
pairing does not replace the existing system's identity or wake phrase.

After setup, try the current wake phrase, wait for the cue, and ask for the time. This uses the
actual microphone and the local clock, without waiting for a language model. The push-to-talk
button is an alternative. Speech recognition must be ready; if Piper is still downloading, the
reply on this phone appears as text. Another linked phone may win wake arbitration and answer
there instead. The timer example is display-only, and the last page shows **Hey Luna, Hilfe**
(**Hey Luna, help** in English), or the configured wake phrase. Help is a deterministic Brain
command: no LLM, timer, web request, or saved conversation turn.

Setup narration can use an installed offline Android TTS voice before Piper is ready. If none is
installed for the selected language, all directions are still readable. The introduction only
autoplays once per installation; Android backgrounding stops narration. **Settings → Replay setup
guide** opens the guide without replaying speech automatically or changing any setup settings.
Optional name training and device administration stay optional.

Before granting the microphone, a new system can select Android speech recognition (default)
or local Whisper. Joining phones retain the system choice. The Android service, often Google,
may send command audio to its servers. Wake detection runs on the phone. Whisper transcribes
on the phone after its model downloads. The guide's offline narration voice is not the
recognition service. See the [privacy notes](../README.md#privacy) for other network use.
