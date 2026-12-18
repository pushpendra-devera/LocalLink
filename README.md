# LocalLink

One Android app that makes a video call between two phones on the same Wi-Fi network or mobile
hotspot. One phone hosts the local signaling server, the other joins and calls. Calls work
without a cloud backend, external signaling, STUN, TURN or internet access.

React Native and strict TypeScript draw the UI. Kotlin runs the server, discovery, network
monitoring, the call state machine and WebRTC.

- [Architecture and signaling diagrams](docs/ARCHITECTURE.md)
- [Testing and two-phone evidence](docs/TESTING.md)

## Install and run

The release APK is self-contained (JavaScript bundle, assets and native libraries), so it needs
no Metro server, USB cable or internet after installing.

```powershell
adb install -r .\android\app\build\outputs\apk\release\app-release.apk
```

1. Put both phones on the same Wi-Fi, or turn on a hotspot on one and join it with the other.
2. Phone A: **Host a room**.
3. Phone B: **Join a room**, then tap the host, or type its address, port and room ID.
4. Phone B: **Call**. Phone A: **Accept**.

Android 8.0 (API 26) or newer. Phone ABIs: `arm64-v8a`, `armeabi-v7a`. The 17 December review build also included `x86_64` for emulator testing; the current APK does not (use the `-PreactNativeArchitectures` argument below if you need it).

## Build

Needs Node 22.13+ or 24.3+, JDK 17 and the Android SDK (`ANDROID_HOME` set, SDK licences
accepted). Gradle downloads SDK platform 37, build tools 37.0.0, NDK 28.2.13676358 and CMake if
they are missing.

```powershell
npm ci
```

```powershell
cd android
.\gradlew.bat assembleRelease "-PreactNativeArchitectures=armeabi-v7a,arm64-v8a,x86_64"
```

Output: `android/app/build/outputs/apk/release/app-release.apk`.

The release build is signed with the public React Native template debug keystore
(`android/app/debug.keystore`). That is for local test installs only; publishing would need a
private key.

For development with hot reload: `npm start` in one terminal and `npm run android` in another.

## Dependencies

Exact versions are locked in `package-lock.json`.

| Dependency | Version | Why |
|---|---|---|
| `react-native` | 0.89.1 | UI, New Architecture (TurboModule and Fabric), Hermes |
| `react` | 19.3.0 | Required by React Native 0.89 |
| `react-native-safe-area-context` | ^5.5.2 | Notches and system bars |
| `io.github.webrtc-sdk:android` | 150.7871.10 | Prebuilt Google WebRTC (`org.webrtc`); arm64 library is 16 KB page aligned |
| `junit`, `org.json` | 4.13.2, 20240303 | JVM tests only |

Toolchain: Gradle 9.4.1 (wrapper), Kotlin 2.3.21, compile SDK 37, target SDK 36, min SDK 26.

**Why native WebRTC rather than `react-native-webrtc`:** the call state, camera, audio route and
peer connection then live in one layer with one owner, only one WebRTC binary is shipped, and
media keeps working regardless of what the JavaScript side is doing.

**Why target SDK 36:** targeting 37 makes Android 17's `ACCESS_LOCAL_NETWORK` runtime permission
mandatory. Raising the target means declaring and requesting it, and testing on Android 17.

## What Kotlin owns

| Area | File |
|---|---|
| Connection and call state (single authority) | `android/app/src/main/java/com/locallink/app/session/SessionController.kt` |
| Message validation and TCP framing | `.../protocol/Message.kt`, `FrameCodec.kt` |
| Server and client sockets | `.../net/TcpTransport.kt` |
| Android NSD register, discover, resolve, lose | `.../net/NsdDiscovery.kt` |
| LAN address, network changes, Wi-Fi socket binding | `.../net/LanMonitor.kt` |
| Camera2 capture, WebRTC audio and video, stats | `.../media/WebRtcMedia.kt` |
| Audio focus and routing | `.../media/AudioRouter.kt` |
| Video surfaces | `.../media/VideoHub.kt`, `.../bridge/VideoViewManager.kt` |
| Typed methods and events | `.../bridge/LocalLinkModule.kt`, `src/native/NativeLocalLink.ts` |

## Behaviour

**Connection.** The Host listens on port 47100, or a free port if that is taken, and shows the
one it got. It accepts one Client. A second phone is told the host is busy. A wrong room ID is
refused. Invalid input never opens a socket.

**Local network.** The app never asks whether the network has internet. The Client binds its
socket to the Wi-Fi network whose route matches the Host, so mobile data does not capture the
connection. WebRTC ignores cellular, VPN and loopback adapters and uses no ICE servers.

**Call.** A joined room is not a call. The status becomes live only after ICE connects and
inbound packets increase.

**Background.** Leaving the app pauses the camera and microphone and tells the other phone.
Sockets stay open. Coming back restores the mute and camera choices. There is no foreground
service, so Android may suspend or kill a backgrounded app, and the other phone then reports the
loss after about 8 seconds.

**Audio focus.** When another app takes audio, the call stops sending and playing audio, then
resumes. The mute choice is kept. Calls use the loudspeaker unless a headset is connected when
the call starts.

**Permissions.** Camera and microphone are requested when a call is placed or accepted. A denial
leaves the room intact; after "don't ask again" the app offers Settings.

**Recovery.** When a joined Client loses the Host unexpectedly, the call ends and the Client
retries after 1, 2, 4, 8 and 8 seconds, browsing NSD again in case the address changed, then
offers **Retry now**. A restored network also triggers an immediate retry. The Host keeps the same
room open. **The call is not resumed automatically:** the Client taps **Call again** and the Host
accepts, so the camera never restarts on its own. Intentional leave or stop never reconnects.

**Activity and reload.** Orientation changes do not recreate the Activity. The session lives
outside React components, so remounting screens does not drop it. Destroying the Activity or
reloading JavaScript shuts the session down and releases camera and microphone.

## Limitations

- Guest Wi-Fi, "AP isolation" and some corporate or public networks block phone-to-phone
  traffic. Use a hotspot.
- NSD (multicast DNS) is filtered on some routers and hotspots. Use manual entry.
- Hotspot address detection relies on common interface names (`wlan`, `ap`, `swlan`, `softap`).
- IPv4 only.
- Signaling is unencrypted and unauthenticated on the LAN. The room ID stops accidents, not an
  attacker. Media is encrypted by WebRTC (DTLS-SRTP), but without authenticated signaling a
  hostile device on the LAN could interfere.
- One Client at a time; calls are started by the Client only.
- No foreground service, so calls are not designed to continue in the background.
- Headset changes during a call are not re-routed.

## Verification status

As of 18 December 2026:

- Built, unit tested and linted. Details in [docs/TESTING.md](docs/TESTING.md).
- Two physical phones (Realme RMX2161 Android 12 and itel S681LN Android 13) completed calls with
  video and audio both ways on router Wi-Fi, and on a phone hotspot after a fix to network
  enumeration. Discovery, typed-address join, reject and accept, camera switch, mute, camera off,
  Wi-Fi loss and recovery, backgrounding and call cleanup were checked. See TESTING.md for what was
  and was not repeated on the final build.
- Not tested: operation with no internet at all, a third phone in a busy room, and an incoming
  phone call during a call.

| Release APK | |
|---|---|
| Path | `android/app/build/outputs/apk/release/app-release.apk` |
| Size | 46,997,588 bytes (44.8 MiB), arm64-v8a and armeabi-v7a |
| SHA-256 | `7d0531cf4c08fc4f4bf964fe14a26c3e2d8a6c30f79f2c1373b4622dedee3b7f` |
| Package | `com.locallink.app` 1.0, min SDK 26, target SDK 36 |

A rebuild produces a different hash, because native libraries embed build paths. Record the hash
of the file you actually install.
