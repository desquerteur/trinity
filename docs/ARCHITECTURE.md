# Trinity architecture (v0.1)

One APK on every phone. Each phone runs the same engines; what it does depends on its **roles**,
which change at runtime (portable mode).

```
┌──────────────────────────── Trinity App (Compose UI: eyes, onboarding, settings, dashboard) ────┐
│                                                                                                   │
│  TrinityRuntime (Application scope, kept alive by TrinityService - foreground, mic + specialUse)  │
│   ├─ Core            ConfigStore (DataStore) · SecretBox (Android Keystore) · DeviceProbe ·       │
│   │                  PowerMonitor · RolePolicy (portable mode)                                    │
│   ├─ Voice Engine    AudioInput (AEC/NS) → microWakeWord (Ava) → Arbitration → Endpointer →       │
│   │                  whisper-server (127.0.0.1:18081) → Brain → SentenceSplitter → Piper TTS      │
│   ├─ Intelligence    Brain: prompt = shared identity + shared conversation; source = local         │
│   │                  llama-server (127.0.0.1:18080) | cluster | user-configured OpenAI endpoint     │
│   ├─ Memory          ConversationStore (replica of the shared conversation)                       │
│   ├─ Cluster Engine  ClusterNode: Ktor server :47800 (/link WebSocket, /pair, /info) + client,     │
│   │                  NSD discovery, pairing, heartbeats, election, hand-over, routing             │
│   └─ Models          ModelCatalog (pinned SHA-256) · Downloader (resume, verify, extract)         │
└───────────────────────────────────────────────────────────────────────────────────────────────────┘
```

## Roles

| Role | Meaning |
|---|---|
| Voice satellite | listens for the wake word, records, transcribes and speaks locally |
| Inference worker | runs `llama-server` with the system's model and serves requests the coordinator routes to it |
| Coordinator | holds the member list, shared settings and conversation, arbitrates wake words, routes inference |
| API host | (v0.2) exposes the OpenAI-compatible gateway with API keys |
| Standalone assistant | can answer on its own if nothing else is reachable |

`RolePolicy.effectiveRoles()` derives the roles from the wanted roles and the power state:

* **Docked (charging) or portable mode off** → all wanted roles.
* **Portable mode, on battery** → voice satellite (+ standalone). The phone gives up the coordinator
  role (planned hand-over to the best docked device, new term) and stops being an inference worker:
  it first reports `draining`, the coordinator moves its running requests to other nodes
  (`ChatReset` + re-dispatch), then `llama-server` is stopped. Answers come from the docked phones.
* **Portable mode, on battery, alone** (no other inference node reachable, battery ≥ threshold,
  default 40 %) → keeps local inference so Trinity still answers outside the house. Below the
  threshold the model is loaded on demand for a single question and unloaded after 2 minutes.
* **Docked again** → roles come back automatically; `llama-server` restarts.
* Battery < 15 % or temperature ≥ 45 °C → no inference.

Outside the home Wi-Fi a carried phone stays connected if both sides are reachable through a VPN
(Tailscale/WireGuard): members advertise all their IPv4 addresses (incl. `100.x` Tailscale), and
extra addresses can be entered under *Settings → Portable mode → Remote addresses*.

## Cluster link

* Transport: WebSocket `ws://<device>:47800/link`, star topology around the coordinator.
* Security: every frame is AES-256-GCM sealed with the 256-bit **system key** (AAD = system id +
  protocol version). Only paired devices hold the key (in the Android Keystore-protected config).
  The first frame (`Hello`) authenticates the device; anything that does not decrypt is dropped.
* Inference servers listen on **127.0.0.1 only**; other devices reach them only through the link.
  `ggml-rpc-server` (sharding) is bundled but not started in 0.1 because its protocol has no
  authentication.
* Discovery: Android NSD, service `_trinity._tcp`, TXT: `did`, `name`, `sys` (8-hex tag of the
  system id), `coord`, `term`. No secrets in TXT.

## Pairing

The device in the system opens a pairing window (10 min, one device, 5 wrong tries max) and shows a
QR code with a random 128-bit token and its addresses, plus a 6-digit code. The new device sends an
ephemeral ECDH P-256 public key with `HMAC(secret, key)`. The answer carries the system identity and
key, encrypted under `HKDF(ECDH, secret)` and authenticated with the secret. A passive listener learns
nothing; QR pairing resists active attackers, the 6-digit code is meant for a trusted LAN.

## Coordinator election and failover

* Rank: eligible (COORDINATOR role) > charging > user priority > RAM > lower device id.
* Members send heartbeats every 2 s; silence for 8 s = failure.
* A member that lost the coordinator first reconnects (NSD, last known addresses, remote addresses).
  If none answers, it checks whether any better-ranked member is alive; if not, it becomes
  coordinator with `term + 1` and advertises `coord=1, term` over NSD.
* Split brain: coordinators watch NSD; the one with the lower `(term, rank)` steps down and joins the
  other.
* Planned hand-over (portable mode): `Handover(to, term+1)` to all members.

## Device arbitration

Each device that hears the wake word sends `WakeEvent(confidence, level, SNR, time, session,
priority)`. The coordinator collects events for the coordination window (default 400 ms), scores
them (`Arbitration.score`: confidence and SNR dominate; loudness is a weak term because it is not a
distance measure), and answers every participant with the winner. Losers drop their audio and return
to standby; late events within 1.5 s are refused, so one utterance cannot cause two answers. If the
coordinator is unreachable a device answers locally.

## Inference routing (load balancing)

`InferenceRouter.pick` chooses among online inference workers with a loaded model that are not
draining: measured tokens/s divided by load, bonus for charging, penalty above 40 °C. If the node
disconnects or starts draining, the coordinator tells the requester (`ChatReset`) and re-dispatches
(max. 3 nodes).

## Shared identity and memory

* `SystemConfig` (name, personality, language, voice, wake word, model) is owned by the coordinator,
  versioned, and pushed with every `ClusterState`.
* Conversation turns are appended at the coordinator and broadcast; every device keeps a replica
  (`conversation.json`), so a question can be continued on another phone. Memory can be switched off
  and deleted.

## Process model

Native runtimes are separate processes started from `nativeLibraryDir` (`lib<name>_<variant>.so`).
The variant is chosen from `/proc/cpuinfo` (`v86`: i8mm, `v82`: dotprod+fp16, else `v8`).
The Activity only renders state; rotation does not recreate it (`configChanges`), and the voice
pipeline, inference and cluster link run in the Application/Service.

## Not yet implemented (next iterations)

Model sharding across phones (rpc-server needs an authenticated tunnel first), OpenAI-compatible
API gateway with per-app keys, Home Assistant tool calls, long-term memory, custom "Hey Trinity"
wake-word model, VoiceInteractionService/kiosk mode, model transfer between phones, 24 h stability
test. See `docs/TESTING.md` for what has and has not been verified on hardware.
