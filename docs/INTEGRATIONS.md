# Integrations

Trinity should work like Alexa, but stay open: you can add integrations later **without a new APK**.
This document describes how. Status: design (5 Dec 2026). The MCP client parts exist since 0.2.0; everything
marked *planned* does not exist yet.

## Principle: every integration is an MCP server

An integration is a [Model Context Protocol](https://modelcontextprotocol.io) server, reachable over HTTP
(Streamable HTTP, JSON-RPC `initialize` / `tools/list` / `tools/call`). Trinity is the MCP **client**:

```
voice → STT → Brain (llama-server, tool calling) ──tools/call──▶ MCP server (Home Assistant, Spotify bridge, …)
                    ▲                                                  │
                    └──────────────── tool result ◀────────────────────┘
```

- `intelligence/McpClient.kt` lists the tools of every enabled server and passes them to the LLM as OpenAI
  `tools` (names prefixed per server so two servers never clash). The LLM decides when to call one; the result
  goes back into the conversation and the spoken answer.
- Servers are part of `SystemConfig.mcpServers`, so they are **cluster-wide**: configured once, every phone
  uses them. Tokens are stored encrypted with the cluster secret (`tokenEnc`).
- Configured from the web UI (`/api/mcp`, Integrations tab) or the app's Settings.

Why MCP and not our own plugin API: thousands of servers already exist, Home Assistant ships one, and the same
servers work with Claude, ChatGPT and others. Adding an integration means adding a URL, not writing Kotlin.

## Integration manifest (*planned*, 0.3.x)

A raw MCP URL is enough for power users. For a one-click catalog in the web UI, an integration also has a small
manifest (JSON, shipped in the app's catalog or loaded from a URL):

```json
{
  "id": "home-assistant",
  "name": "Home Assistant",
  "description": "Control lights, switches, climate and everything else exposed to voice assistants.",
  "transport": "http",
  "url": "{base_url}/api/mcp/assist",
  "auth": { "type": "bearer", "field": "token" },
  "settings": [
    { "key": "base_url", "label": "Home Assistant address", "example": "http://homeassistant.local:8123" },
    { "key": "token", "label": "Long-lived access token", "secret": true,
      "help": "Home Assistant › Profile › Security › Long-lived access tokens" }
  ],
  "examples": ["Turn on the living room light", "How warm is it in the bedroom?"],
  "prompt": "Use the Home Assistant tools for anything about devices, lights, rooms or temperatures."
}
```

- `settings` renders a form in the web UI; `secret` fields are stored like MCP tokens and never shown again.
- `prompt` is appended to the system prompt only while the integration is enabled.
- `examples` appear in the dashboard so people see what to say.
- An integration can be switched off without losing its settings.

## Planned integrations

### Smart home: Home Assistant (first)

Home Assistant has an official MCP server integration. Its URL `/api/mcp/assist` exposes only the *Device
control* tools, i.e. only the entities the user exposed to voice assistants, and needs no administrator account.
So Trinity needs no Home Assistant-specific code:

1. In Home Assistant: add the *Model Context Protocol* integration, expose devices to voice assistants.
2. Create a long-lived access token (Profile › Security).
3. In Trinity's web UI: Integrations › Home Assistant › address + token.

To verify on the first real Home Assistant: that the long-lived token works as `Authorization: Bearer` on
`/api/mcp/assist` (Home Assistant also supports OAuth with PKCE for MCP clients; fall back to that if needed).
Matter/Thread directly from the phones comes later, only if people without Home Assistant ask for it.

### Spotify (second)

Spotify has no official MCP server, so Trinity gets a small built-in one (*planned*): an MCP server inside the
app (served by the cluster's HTTP server under `/mcp/spotify`) that wraps the Spotify Web API:
`play(query)`, `pause`, `resume`, `next`, `previous`, `volume(percent)`, `now_playing`, `devices`,
`transfer(device)`. Because it speaks MCP like any external server, it uses the same tool path.

- Login: OAuth **Authorization Code with PKCE** in the web UI (no client secret needed). The redirect goes back
  to the phone's web UI. Spotify requires HTTPS or a loopback redirect URI, so the exact redirect setup is the
  first thing to settle.
- The user creates their own Spotify app at developer.spotify.com and enters its Client ID in Trinity's settings.
  The Client ID is never committed to this repository.
- Spotify's rules since February 2026: a Development Mode app needs its owner to have **Spotify Premium**, allows
  up to 5 authorized users per Client ID, and has a reduced set of endpoints. Playback control needs Premium anyway.
  Before building it, check that the player endpoints are in the Development Mode set.
- Playback happens on a Spotify Connect device (a phone with the Spotify app, a speaker). Trinity controls it;
  it doesn't play music itself.

## What the dashboard shows (*planned*)

App and web UI at one address (`http://trinity.local:47800/`, the coordinator):
phones (online, role, battery, speed), models, **integrations** (catalog, install, configure, on/off, last tool
call and error), activity (what was asked, which tool ran), settings.
