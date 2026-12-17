# Testing

Automated tests, emulator results and the two-phone checklist are recorded separately.

## Automated

| Command (from the project root) | Covers |
|---|---|
| `npm run typecheck` | Strict TypeScript |
| `npm run lint` | ESLint |
| `npm test` | View logic, and the real `App` against a mocked native module |
| `cd android; .\gradlew.bat testDebugUnitTest` | Framing, message validation, Host and Client state machines, loopback sockets |
| `cd android; .\gradlew.bat lintRelease` | Android lint |

Results on 17 December 2026 (Windows 11, JDK 17, Node 24):

| Check | Result |
|---|---|
| TypeScript, ESLint | No errors |
| Jest | 7 of 7 passed |
| Kotlin unit and loopback tests | 48 of 48 passed |
| Android lint (release) | 0 errors, 16 warnings (version suggestions, drawable and icon resources, manifest style) |
| `assembleRelease`, `assembleDebug` | Built |
| Earlier baseline clean copy, `npm ci` then release build and tests | Passed |
| APK signature (v2) and 16 KB `zipalign` check | Verified |

## Android 14 emulator check, 17 December 2026

Installed the exact test APK below on a fresh x86_64 AOSP emulator with no Metro server.
The installed package hash matched the release. A temporary local WebRTC test peer provided synthetic video and silent audio. It is external test equipment only and is not shipped with the app.

- **Host** accepted a manual TCP join, rejected the first invitation, then accepted a second one. The local preview and remote surface rendered concurrently. The peer decoded 279 video frames and 1,428 audio frames during the test. Mute, camera switching, camera off/on, background/return and local hang-up were exercised.
- **Client** joined by address, negotiated an outgoing call and rejoined the room automatically after forced TCP loss. Manual redial produced another WebRTC connection. The peer decoded 465 video frames and 2,096 audio frames on that redial. A separate remote hang-up returned the app to the joined room. Leaving sent a BYE.
- Four calls produced four cleanup log entries and no Android crash entries. The first test used ADB forwarding for signaling into the emulator. The client test used the emulator's host alias. These routes do not verify LAN discovery or actual Wi-Fi loss.
- Camera and mic grants were preconfigured on the isolated emulator. Real-world voice, camera, NSD, permission prompts, audio focus and hotspot results remain pending.

## One phone and an emulator, 17 December 2026

A rehearsal with the APK below: a physical Android 12 phone as Host on Wi-Fi, and an Android 14
emulator as Client on a PC in the same subnet. **This is not two-phone evidence.**

- The emulator listed the Host through discovery and joined by typed address.
- The call was accepted on the phone. Video was seen on both sides (phone camera and the emulator's
  synthetic camera). Audio was not checked: the emulator microphone was off.
- The phone's Wi-Fi was turned off for 17 s during a live call. The phone ended the call, showed
  "No local network" and released the camera; the Client showed "Reconnecting". After Wi-Fi returned
  the Client rejoined the same room by itself in about 7 s.
- Redial: ICE connected (`prflx` to `host`, from the emulator's address translation) and inbound and
  outbound audio and video packet counts rose.
- After hang-up the camera was released, audio mode was normal and no crash was logged.

## Two-phone evidence

Phone A hosts, phone B joins.

| Run detail | Value |
|---|---|
| Phone A model / Android version | _pending_ |
| Phone B model / Android version | _pending_ |
| LAN type (router Wi-Fi or which phone's hotspot) | _pending_ |
| Internet on that LAN / mobile data | _pending_ |
| APK SHA-256 | _pending_ (tested build of 17 Dec: `410952b70c8188cbb6ea55284830888bfd9517d687285326502716f7713a94b4`) |

| ID | Scenario and steps | Expected result | Observed | Status | Clip |
|---|---|---|---|---|---|
| 01 | A: **Host a room** | Room ID, IP address, port and "Waiting for the other phone" | | Pending | |
| 02 | B: **Join a room**, tap the discovered host. Leave, then join by typing address, port and room | Both routes join; A shows "Other phone connected"; no live call shown | | Pending | |
| 03 | B: **Call**, allow camera and mic | B shows "Calling…", A shows "Incoming video call" | | Pending | |
| 04 | A: **Reject**. B: **Call** again. A: **Accept** | Rejection shown on B; second call connects without restarting either app | | Pending | |
| 05 | Each person says a different phrase and moves | Both see changing video and hear the other phrase; timer runs; status "Live" | | Pending | |
| 06 | **Switch camera** on each phone in turn | The other phone sees the other camera; own preview mirrors only for front | | Pending | |
| 07 | **Mute**, speak, **Unmute**, speak | Silence then speech at the far end; "Other phone is muted" while muted | | Pending | |
| 08 | **Camera off**, keep talking, **Camera on** | Far end shows "Other camera is off", audio continues, camera indicator off | | Pending | |
| 09 | A: **Hang up**. B: **Call again**, A accepts. B: **Hang up** | Both return to their room screens each time | | Pending | |
| 10 | Turn off the router Wi-Fi (or B's Wi-Fi) mid-call | Both drop the call within about 8 s; A waits, B shows "Reconnecting" | | Pending | |
| 11 | Restore Wi-Fi, then **Retry now** if B gave up (after about 25 s), then **Call again** | B rejoins the same room; two-way media returns. Note that redial was needed | | Pending | |
| 12 | Home button on A for 10 s during a call, return. Repeat on B | Camera and mic pause while away; far end says so; both resume with the earlier mute choice | | Pending | |
| 13 | Revoke camera only, try a call, allow. Repeat for microphone | Clear message; "Open Settings" after a permanent denial; call works after regrant | | Pending | |
| 14 | Hang up, check the green indicators and speaker, then make three more calls | Indicators off, normal audio restored, one "Call media released" log per call | | Pending | |

### Additional checks

| Check | Expected | Status |
|---|---|---|
| Incoming phone call or another app takes audio during a call | "Audio paused by another app", resumes with the mute choice | Pending |
| Stop hosting while joined, then host again | B shows "The host closed the room"; new room ID works | Pending |
| Wrong room ID by manual entry | "Wrong room ID for this host." | Pending |
| Cold start with no internet, mobile data off | App opens and works with no computer or Metro | Pending |
| One phone provides the hotspot, the other joins | Discovery or manual join works; video flows | Pending |
| Third phone joins a busy room (if available) | "The host is busy with another phone." | Pending |

## ADB commands

Replace `<A>` and `<B>` with serials from `adb devices`. Do not paste serials or IP addresses into
shared reports.

```powershell
adb devices
adb -s <A> install -r .\android\app\build\outputs\apk\release\app-release.apk
adb -s <B> install -r .\android\app\build\outputs\apk\release\app-release.apk
adb -s <A> shell getprop ro.product.model
adb -s <A> shell getprop ro.build.version.release
adb -s <A> logcat -c
adb -s <A> logcat -s LocalLink AndroidRuntime ReactNativeJS
adb -s <A> shell pm revoke com.locallink.app android.permission.CAMERA
adb -s <A> shell pm revoke com.locallink.app android.permission.RECORD_AUDIO
adb -s <A> shell dumpsys media.camera | Select-String com.locallink.app
adb -s <A> shell dumpsys audio | Select-String "Audio mode"
adb -s <A> shell svc wifi disable
adb -s <A> shell svc wifi enable
```

Get the APK hash on the computer:

```powershell
Get-FileHash .\android\app\build\outputs\apk\release\app-release.apk -Algorithm SHA256
```

The in-call **Details** link shows ICE state, candidate types (normally `host` on one LAN, sometimes `prflx` with address translation) and inbound and
outbound packet counts, which should keep rising.
