# AudioBridge

AudioBridge is an open-source LAN audio bridge that sends eligible Android
playback-capture audio to a Windows receiver as lossless PCM.

## Implemented scope

The repository now contains the first Android Sender Core path:

- `common`: platform-neutral Java 17 shared utilities;
- `protocol`: platform-neutral Java 17 packet models and `ByteBuffer` Wire codec;
- `protocol-netty`: Java 21 Netty adapters used by Desktop;
- `desktop-app`: Java 21 headless Netty receiver and strict shared-mode WASAPI output;
- `android-app`: Android 10+ Compose sender using MediaProjection playback capture
  and a manually entered TCP host/port.

Android does not depend on Netty, JNA, JavaFX, or Desktop code. The sender uses
PCM 48,000 Hz, stereo, signed 16-bit little-endian, packages exact 20 ms / 3,840
byte PCM chunks, and waits for an independent 15-byte
`HANDSHAKE_RESPONSE(ACCEPTED)` before capture starts or AUDIO is sent. Transport
is TCP; UDP Discovery and automatic reconnection are not implemented.

Desktop treats any post-handshake AUDIO frame that is not exactly 20 ms and
3,840 PCM bytes as a session protocol error and closes that client. The shared
`PacketCodec` remains a structural Wire codec: it validates framing and internal
length consistency without redefining every structurally valid v1 AUDIO frame
as this current sender cadence.

The Windows production composition opens the default `eRender` / `eMultimedia`
endpoint only after a legal handshake. It is a strict 48 kHz stereo shared-mode
WASAPI path with no resampling, conversion, endpoint fallback, or retry. An
endpoint configured at 44.1 kHz or otherwise incompatible may reject startup,
causing the Desktop to return `SERVER_ERROR`; that is not successful playback.

## Requirements

- Android 10 or later (`minSdk 29`)
- Windows 10 or later for production WASAPI output
- Windows default multimedia playback endpoint configured for 48,000 Hz,
  stereo shared mode
- JDK 21 and the checked-in Gradle wrapper
- Android SDK for building/installing the Android app
- Android device and Windows PC on the same LAN, with TCP port `28766` (or the
  selected port) reachable through the Windows firewall

Playback capture is controlled by Android and by the source application. The
source must allow playback capture, use a capturable usage, and run in the same
Android user profile as AudioBridge. DRM, secure-content, work-profile, device
policy, or application policy can prevent capture. AudioBridge therefore does
not claim to capture every system sound.

## Build and test

From Windows PowerShell:

```powershell
# Standard Android Studio SDK location. Replace this value for a nonstandard install.
$env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
.\gradlew.bat clean build
.\gradlew.bat :protocol:test
.\gradlew.bat :protocol-netty:test
.\gradlew.bat :desktop-app:test
.\gradlew.bat :android-app:testDebugUnitTest
.\gradlew.bat :android-app:assembleDebug
.\gradlew.bat :android-app:lintDebug
```

The debug APK is generated at
`android-app\build\outputs\apk\debug\android-app-debug.apk`. Ordinary tests use
fake or simulated capture/render resources and do not prove real-device
capture, audible WASAPI output, or end-to-end latency.

## Run Android to Windows

1. In Windows Sound settings, set the default multimedia output endpoint to a
   48,000 Hz stereo shared format. AudioBridge does not change this setting.
2. Start the receiver from the repository root:

   ```powershell
   .\gradlew.bat :desktop-app:run
   # Or select a port:
   .\gradlew.bat :desktop-app:run --args="30123"
   ```

   The default TCP port is `28766`. Keep this process running.
3. Put the Android device and PC on the same LAN. Determine the PC's LAN IP and
   ensure the selected TCP port is allowed through the Windows firewall.
4. Build the debug APK, verify that exactly one authorized device is listed,
   then install it (or run it from Android Studio):

   ```powershell
   # Standard Android Studio SDK location. Replace this value for a nonstandard install.
   $env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
   $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
   $adb = Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe'
   $apk = Join-Path (Get-Location) 'android-app\build\outputs\apk\debug\android-app-debug.apk'

   .\gradlew.bat :android-app:assembleDebug --rerun-tasks
   & $adb devices -l
   # Continue only when the listing contains exactly one authorized `device`.
   & $adb install -r $apk
   ```
5. Open AudioBridge on Android. Enter the PC LAN IPv4 address/hostname and the
   matching port, then tap **Start**.
6. Grant audio-recording and, when requested, notification permission. Approve
   the system screen/playback-capture consent prompt. The one-time projection
   token is neither persisted nor replayed.
7. Play media from an application that permits playback capture. `STREAMING`
   means the correlated Desktop handshake was accepted; verify audible output
   separately because the UI state alone is not listening evidence.
8. Tap **Stop** in the app or the foreground-service notification. Stop also
   closes the socket, stops/releases capture and projection, removes the
   notification, and terminates the service after workers have actually exited.

The UI currently uses manual addressing only. Host/port persistence, device
picker, JavaFX UI, UDP Discovery, automatic reconnect, heartbeat timeout/ACK,
and `DISCONNECT` are still absent. The Desktop stable prebuffer is 60 ms, and no
Android-to-Windows latency measurement has been completed, so the target below
50 ms is not currently claimed.

See [Current Status](docs/00-project/01-CurrentStatus.md),
[Android Sender Architecture](docs/04-android/01-AndroidSenderArchitecture.md),
and [Android Device Verification](docs/04-android/02-AndroidDeviceVerification.md)
for audited evidence and limitations.
