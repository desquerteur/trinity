# Roadmap

Rule (Noriel, 5 Dec 2026): **small releases only.** Every step is one focused 0.3.x patch, released as soon as it
compiles and tested right after. No 0.4 without Noriel's word.

## Now: the core works end to end on two real phones

| Release | Content | Status |
|---|---|---|
| 0.3.0 | Google system speech recognition as default (Whisper fallback), models copied between phones, Wi-Fi band warning | released |
| 0.3.1 | Voice output crash fix (TTS on its own thread) | released |
| 0.3.2 | Web chat "aloud" switch / `speak` flag to test voice output without a microphone | built next |
| 0.3.3 | Face rework: smooth eyes, touch and loudness reactions | in progress |
| 0.3.x | Cluster-wide settings sync (one versioned config on the coordinator; only device things stay local) | next |
| 0.3.x | Model choice shared cluster-wide | next |
| 0.3.x | Combined inference: rpc-server on every phone, layers split by RAM/speed, automatic single-vs-cluster speed check, speculative decoding | next |

Done means: pairing, model sharing, Google speech → LLM → voice, leave/reset all work on two real phones.

## Then: the open ecosystem (see [INTEGRATIONS.md](INTEGRATIONS.md))

| Release | Content |
|---|---|
| 0.3.x | Integration manifest + catalog, Integrations tab in the web UI (install, configure, on/off) |
| 0.3.x | Home Assistant through its official MCP server (address + long-lived token) |
| 0.3.x | Reworked dashboard (app + web UI): phones, models, integrations, activity |
| 0.3.x | Custom models: STT/LLM/voice from list, URL or file, shared across the cluster |
| 0.3.x | Built-in Spotify MCP server (Web API, OAuth PKCE, Premium required) |
