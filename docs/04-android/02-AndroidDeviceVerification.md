# Android Device Verification

> Last audited: 2026-08-13

This checklist intentionally separates automated build evidence, ADB device
presence, Android capture consent, capturable media, Desktop endpoint behavior,
audible output, and service teardown. Do not infer one from another.

## Prerequisites

- one authorized Android 10+ device visible through ADB;
- device and Windows PC on the same LAN;
- Windows default multimedia playback endpoint configured for 48,000 Hz stereo
  shared mode;
- TCP port `28766` (or selected port) allowed through the Windows firewall;
- a source application known to permit Android playback capture;
- an installed Android SDK. The commands below derive the standard Android
  Studio location from `LOCALAPPDATA`; replace it for a nonstandard install.

Playback capture is limited by Android and source policy. The source must allow
capture, use a capturable usage/profile, and run in the same user profile.
DRM/secure media, work-profile separation, device policy, or app opt-out may
prevent capture and must not be reported as successful audio.

## Build and device admission

From repository-root PowerShell:

```powershell
$env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
$adb = Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe'
$apk = Join-Path (Get-Location) 'android-app\build\outputs\apk\debug\android-app-debug.apk'

.\gradlew.bat :android-app:assembleDebug --rerun-tasks
& $adb devices -l
```

Proceed only if exactly one non-header line has state `device`. `unauthorized`,
`offline`, no device, or multiple authorized devices does not identify a safe
single installation target. With exactly one authorized device:

```powershell
& $adb install -r $apk
```

## Positive Android-to-Windows smoke test

1. Configure the Windows default multimedia endpoint for 48,000 Hz stereo.
2. Start the receiver (default TCP `28766`):

   ```powershell
   .\gradlew.bat :desktop-app:run
   ```

3. Open AudioBridge on Android, enter the PC LAN address and matching port, and
   tap **Start**.
4. Grant audio-recording/notification permissions as prompted and approve the
   MediaProjection screen/playback-capture consent.
5. Play capturable media. Record separately:

   - whether the Android UI reaches `STREAMING`;
   - whether the source is known to allow capture;
   - whether the Desktop stays connected without `SERVER_ERROR`;
   - whether audio is actually audible and intelligible;
   - endpoint format and any rejection HRESULT/message.

`STREAMING` is handshake/state evidence only; it is not by itself audible-output
evidence. Likewise, an endpoint `SERVER_ERROR` is a rejected startup, not a
successful end-to-end run.

6. Tap **Stop** and wait for the foreground notification to disappear. Confirm
   the service is absent:

   ```powershell
   & $adb shell dumpsys activity services io.audiobridge.androidapp
   ```

Record the raw relevant output. Also confirm the Desktop channel closes and the
Android UI becomes `STOPPED` (or honestly record the observed failure state).

## Negative-path checks

Repeat independently and record the exact observed state/error and service
cleanup:

1. deny/cancel MediaProjection consent — no sender service should stream;
2. use an unavailable Desktop host/port — connection failure, no retry;
3. use a Desktop whose endpoint rejects strict 48 kHz shared mode — no AUDIO
   before acceptance and a visible handshake rejection;
4. interrupt LAN connectivity during STREAMING — terminal transport failure,
   no automatic reconnect;
5. revoke/stop projection — idempotent terminal cleanup;
6. use notification Stop and screen Stop — both remove the service after worker
   exit.

After each started-service case, run the `dumpsys` command above. Do not mark a
case passed from unit tests or UI text alone.

## Evidence from the 2026-08-13 automated review environment

The latest final-fix device admission output and any consequent device/manual
results are recorded in `docs/00-project/01-CurrentStatus.md` and the private
final-fix report. If no single authorized device was present, APK installation,
consent, capturable-media playback, real network/audio behavior, audible output,
negative paths, and service teardown remain explicitly unexecuted acceptance
items; the commands above are the reproduction path.
