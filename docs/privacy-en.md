# Camera Streaming Service (CamStream) Privacy Policy

Last updated: 2026-12-21　Applies to: version 1.7.01 and later

| Item | Detail |
|---|---|
| App name | CamStream (Camera Streaming Service) |
| Package | com.xxjsynjd.remotecam |
| Developer | Shen Shichun (GitHub: xxjsynjd) |
| Project | https://github.com/xxjsynjd/CamStream |
| Contact | https://github.com/xxjsynjd/CamStream/issues |
| Data deletion | Open an issue titled "Data deletion" |

## 1. Summary

CamStream turns your own device's camera and microphone into a video stream on your local network,
so that **your own** browser or OBS on the same network can pick it up.
**There is no cloud, no account server, and no audio/video is ever uploaded to the Internet.**

## 2. What the app does and where data goes

1. When you tap "Start service", the app opens a local HTTP/HTTPS port on your device.
2. Camera (Camera2) and microphone data is sent **only** to clients on the same LAN that **you** have approved
   one by one — for example, the browser on your PC, or the OBS plugin on your PC.
3. Transfers are peer-to-peer: your phone → your computer. They never pass through any server of ours; we do not operate any.
4. When you stop the service or close the app, the port closes and streaming ends.

## 3. Permissions and the data they touch

| Permission | Data | Purpose | Leaves your device? |
|---|---|---|---|
| CAMERA | Camera frames | Core function: capture and stream | Only to LAN clients you approved |
| RECORD_AUDIO | Microphone audio | Stream audio with video (optional) | Same as above |
| INTERNET / ACCESS_NETWORK_STATE / ACCESS_WIFI_STATE | Local IP, network type | Bind the LAN listener, show the URL | No (no outbound connection, see §5) |
| FOREGROUND_SERVICE (CAMERA / MICROPHONE / DATA_SYNC) | Service state | Keep streaming alive; persistent notification | No |
| POST_NOTIFICATIONS | — | Show running state and approval prompts | No |
| SYSTEM_ALERT_WINDOW | — | Floating indicator so you always see "streaming" | No |
| WRITE_EXTERNAL_STORAGE / MANAGE_EXTERNAL_STORAGE | Snapshots, recordings, logs you create | Written to the `CamStream` folder only when you tap capture/record | No |

We do not request any permission unrelated to these functions.

## 4. Data stored locally (all on your device)

| Data | Location | Content | Retention |
|---|---|---|---|
| Accounts | `files/users.json` (app-private) | Local user name + `PBKDF2(salt, password)` hex digest | Removed when you delete the account or uninstall. **No plaintext passwords** |
| Access list | app-private | Client identifiers and allow/deny results | Removed when you delete the entry or uninstall |
| Pairing data | app-private | Pair-code derived key, TLS certificate fingerprint | Removed on re-pair or uninstall |
| Runtime log | `CamStream/camstream.log` | Start/stop, errors, client IP and User-Agent, approval results | Clear manually or uninstall |
| Snapshots / recordings | `CamStream/shot`, `CamStream/rec` | Files you explicitly captured | You manage them |
| Settings | app-private | Port, encoding parameters, UI language | Removed on uninstall |

None of this is uploaded, synced, or sent to any cloud backup service (unless you enable device-wide system backup yourself; that is OS behaviour outside this app's control).

## 5. The only outbound connection: update check

On launch the app may check for a newer release by sending one HTTPS GET to each of four hosting platforms:
`https://api.github.com/repos/xxjsynjd/CamStream/releases/latest`,
`https://gitee.com/api/v5/repos/xxjsynjd01/camstream/releases/latest`,
`https://jihulab.com/api/v4/projects/xxjsynjd%2Fcamstream/releases`,
`https://gitcode.com/api/v5/repos/xxjsynjd01/camstream/releases/latest`.

- The request carries only a fixed `User-Agent: CameraStreamingService`. It contains **no** device identifier,
  account, location, log, or any audio/video data.
- Those platforms, as recipients, may log the request IP under their own privacy policies. We cannot read those
  logs and cannot link them to you.
- You can set `api.github.com:443`, `gitee.com:443`, `jihulab.com:443` or `gitcode.com:443` to **DENY** in the app's
  outbound rules; that source's check then stops and all other features keep working.

Beyond this, the app contains **no** code path that sends data to the Internet.

## 6. What we never collect

- No IMEI / OAID / Android ID / MAC address for profiling, advertising or risk scoring
- No contacts, SMS, call logs, photo library or calendar
- No precise or coarse location
- No third-party advertising, analytics, tracking, push or crash-reporting SDK
- No cloud account; no phone number, email or real-name verification required
- No user profiling, automated decision-making or behavioural targeting

## 7. Security measures

A camera feed is highly sensitive, so the pipeline uses five independent checks. Any mismatch returns
`No Signal` instead of a picture:

1. **Manifest ciphertext** — a client must hold the key matching the manifest to learn the stream URL.
2. **Pairing code** — the first connection must be confirmed by the device holder on the device itself.
3. **Request signing** — every stream request is signed, so a leaked URL cannot be reused by others.
4. **TLS with certificate fingerprint pinning** — a man-in-the-middle cannot impersonate the server.
5. **Application-layer identity** — passwords are stored only as PBKDF2 digests and verified locally.

Before sensitive changes (changing the config password, resetting an account) the app requires your device
screen lock (PIN/pattern/password, or fingerprint/face). Biometrics are handled by Android's `BiometricPrompt`;
**biometric templates never reach this app** — it only receives a pass/fail result.

## 8. Sharing, transfer and disclosure

- We do not share, sell or rent your data to any third party.
- We do not transfer your data for commercial purposes.
- We do not disclose data except where legally compelled through due process — and since we hold none of it,
  there is nothing for us to disclose.

## 9. Your rights

| Right | How |
|---|---|
| Be informed | This page, plus the in-app "Privacy policy" entry |
| Withdraw consent | Tap "Stop service" anytime, or revoke camera/microphone permission in system settings |
| Delete data | Remove entries in "Access control"; delete the `CamStream` folder; uninstall the app (wipes all local data) |
| Export | Snapshots, recordings and logs are ordinary files you can copy |
| Complain | Use the issue tracker above, or your local data-protection authority |

## 10. Children

The app is intended for users who manage their own device and network. Users under 14 should use it under
guardian supervision and should not stream continuously without their guardian's knowledge.

## 11. International transfers

None. All traffic stays on your local network.

## 12. Changes to this policy

- Updates ship with releases and are reflected on this page (`docs/privacy.md`, web version `docs/privacy.html`).
- Material changes (new permission, new data type, new outbound connection) are stated in the release notes and
  surfaced in the app.
- Continued use of a new version constitutes acceptance; if you disagree, stop using and uninstall the app.

## 13. Contact

- Issues: https://github.com/xxjsynjd/CamStream/issues
- Project: https://github.com/xxjsynjd/CamStream

Effective from 2026-12-21.
