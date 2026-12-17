# Architecture

## Components

```mermaid
flowchart TB
  subgraph JS["React Native + TypeScript (UI and user actions)"]
    App["App.tsx + src/screens"]
    Hook["src/useSnapshot.ts"]
    Video["LocalLinkVideo (Fabric view)"]
  end
  subgraph Bridge["bridge/ (codegen TurboModule)"]
    Module["LocalLinkModule"]
    View["VideoViewManager"]
  end
  subgraph Core["Kotlin, one 'locallink' thread"]
    Controller["session/SessionController<br/>only owner of connection and call state"]
    Tcp["net/TcpTransport<br/>framed JSON over TCP"]
    Nsd["net/NsdDiscovery"]
    Lan["net/LanMonitor"]
    Media["media/WebRtcMedia"]
    Audio["media/AudioRouter"]
    Hub["media/VideoHub"]
  end
  App -- actions --> Module
  Module -- "onSnapshot events" --> Hook --> App
  Module --> Controller
  Controller --> Tcp
  Controller --> Nsd
  Lan -- "address changes" --> Controller
  Controller --> Media
  Media --> Audio
  Media --> Hub
  Video --> View --> Hub
  Tcp <-- "signaling over LAN" --> Peer[("Other phone")]
  Media <-- "SRTP audio/video, direct" --> Peer
```

`SessionController` has no Android or WebRTC imports. It talks to the interfaces in
`session/Model.kt`, which is why the call rules can be unit tested on the JVM.

## Signaling

Each TCP frame is a 4-byte big-endian length (1 to 65536) followed by UTF-8 JSON.
Every message has `v` (1), `type`, `room` and `id`; call messages also have `call`.

| Type | Direction | Purpose |
|---|---|---|
| `join` / `join_ok` | C→H / H→C | Join the room (`join` carries a per-install-session `client` id) |
| `error` | H→C | `wrong_room`, `busy`, `expected_join` |
| `call_request`, `call_cancel` | C→H | Invite, withdraw |
| `call_accept`, `call_reject` | H→C | Answer the invitation (`busy`, `timeout`) |
| `offer` / `answer` | C→H / H→C | SDP |
| `ice` | both | Trickled host candidates |
| `media_state` | both | Mic, camera and background flags |
| `hangup` | both | End the current call only |
| `bye` | both | Intentional disconnect; no reconnect |
| `ping` / `pong` | both | Every 2 s; 8 s of silence means the link is dead |

```mermaid
sequenceDiagram
  participant C as Client phone
  participant H as Host phone
  H->>H: listen on TCP 47100 (or a free port), register NSD
  C->>H: discover via NSD (or manual IP), TCP connect
  C->>H: join(room, client)
  H-->>C: join_ok
  C->>H: call_request(call A)
  H-->>C: call_reject(call A)
  Note over C,H: room stays open, redial at once
  C->>H: call_request(call B)
  H->>H: user accepts, open camera and mic
  H-->>C: call_accept(call B)
  C->>C: open camera and mic
  C->>H: offer(call B)
  H-->>C: answer(call B)
  par trickle
    C->>H: ice(call B)
  and
    H-->>C: ice(call B)
  end
  Note over C,H: ICE candidates that arrive early wait for the remote description
  C-->>H: audio and video, directly (SRTP)
  H-->>C: audio and video, directly (SRTP)
  Note over C,H: ACTIVE only after ICE connects AND inbound packets increase
  C->>H: hangup(call B)
  C->>H: bye (only when leaving the room)
```

## State

| Connection state | Meaning |
|---|---|
| `IDLE` | No role |
| `STARTING`, `LISTENING` | Host server starting, waiting |
| `CONNECTING`, `JOINING`, `JOINED` | TCP connect, room join, in the room |
| `RECONNECTING` | Client retrying after an unexpected loss |
| `FAILED` | Needs a user action (retry or leave) |

| Call state | Meaning |
|---|---|
| `IDLE` | No call |
| `OUTGOING` / `INCOMING` | Ringing (30 s; the Host waits 2 s longer) |
| `CONNECTING` | Accepted, negotiating (fails after 20 s without media) |
| `ACTIVE` | ICE connected and packets arriving |
| `RECOVERING` | ICE disconnected (ends after 10 s) |

## Stale events

- Socket callbacks are ignored unless they come from the current `Link` instance.
- Call messages and media callbacks are ignored unless their call id is the current one.
- Message ids are remembered (last 512) so a repeated message acts once.
- A connect result that arrives after the attempt was abandoned is closed (`generation`).
- Every timer is cancelled when the thing it guards ends.

## Cleanup order

Per call (`WebRtcMedia.Session.close`): stop the stats timer and camera, detach video
sinks, dispose the peer connection, then tracks, capturer, sources and texture helper,
and restore audio focus, route and mode.

Per room (`SessionController.shutdown`): hang up, `bye`, cancel connect/retry/join
timers, close sockets, stop the server, unregister NSD and stop browsing.

The EGL context, peer connection factory and network callback live as long as the process.
