# Capture factory timeout terminal-identity fix report

Date: 2026-08-13
Branch: `feature/android-sender-core`
Base: `9f17911182ca32b4870d1978796dcbcec09b2783`

## Outcome

The residual capture-construction timeout defect is fixed within the requested
Controller boundary. A user Stop or projection revocation accepted while
`createCapture()` is pending now remains `STOPPED` even when the factory outlives
both configured worker-join windows. Cleanup still closes transport promptly,
defers pool reset and terminal publication until lifecycle exit, owns a late
capture exactly once, and never starts it. A late factory exception cannot
replace the winning normal terminal decision.

Generic nonresponsive lifecycle and worker phases were not suppressed. Existing
blocked-handshake and blocked-capture-start tests still exercise the two-window
timeout path and still require `FAILED` after the lifecycle actually exits.

No Wire protocol, dependency, renderer, JavaFX, WASAPI, discovery, deferred
`TcpConnected`, zero-read, or unrelated implementation change was made.

## Root cause and RED evidence

Cleanup includes the lifecycle job in its bounded joins. When cleanup began
during the non-cancellable capture factory and both join windows expired, the
generic timeout was stored in `StopDecision.cleanupFailure`. After the factory
eventually returned or threw, deferred finalization published that stored
failure and converted the public state from `STOPPING` to `FAILED`.

Two deterministic tests were added before production was changed. Each uses a
50 ms worker-join timeout and a latch-held factory. After Stop/revocation, each
waits for prompt transport close and then gives the controller 200 ms—longer
than both join windows—to prove termination is still pending, state remains
`STOPPING`, and the frame-pool reset marker remains intact. There are no sleeps.

Focused RED command:

```powershell
$env:ANDROID_HOME = 'C:\Users\pengy\AppData\Local\Android\Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
.\gradlew.bat -g C:\Users\pengy\.gradle :android-app:testDebugUnitTest `
  --tests 'io.audiobridge.androidapp.session.SenderControllerTest.userStopRemainsStoppedWhenCaptureFactoryReturnsAfterBothJoinWindows' `
  --tests 'io.audiobridge.androidapp.session.SenderControllerTest.projectionRevocationRemainsStoppedWhenCaptureFactoryThrowsAfterBothJoinWindows' `
  --rerun-tasks --console=plain
```

Result against unchanged production: expected RED, exit 1. Fresh XML reported
2 tests, 2 failures, 0 errors, 0 skipped. Both failures were the intended final
assertion: `expected:<STOPPED> but was:<FAILED>` at test lines 506 and 553.
All assertions before releasing the factory latch had succeeded, proving the tests reached the defect
rather than failing on timing or setup.

## Minimal production correction

`SenderController` now maintains one `resourcesLock`-protected lifecycle phase:
`CAPTURE_CREATION_PENDING` or `OTHER`. The phase becomes pending immediately
before capture-lane dispatch and is cleared under the same lock at the factory
return/register boundary or factory-throw boundary. An outer `finally` also
clears it if dispatch itself fails.

When cleanup begins it captures one immutable snapshot containing its worker
list and whether a `StopDecision` had won while that exact phase was pending.
If both joins expire, only that snapshot skips promotion of the synthetic worker
timeout to a cleanup failure; finalization remains deferred through the same
worker completion callbacks. Capture/sender/metrics workers cannot have launched
at this phase, and any real transport/capture cleanup error is still recorded.
All other lifecycle phases retain the original timeout-to-failure behavior.

Focused GREEN included both new tests plus the existing nonresponsive handshake
and capture-start guards. Result: exit 0, `BUILD SUCCESSFUL`.

## Repeated controller verification

After the final phase-reset logic, the complete `SenderControllerTest` class was
run in three independent `--rerun-tasks` rounds. All three passed (exit 0). Fresh
clean-build XML contains 34 controller tests, 0 failures, 0 errors, 0 skipped.

## Full verification

Every Gradle command used:

```powershell
$env:ANDROID_HOME = 'C:\Users\pengy\AppData\Local\Android\Sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
```

| Command | Fresh result |
|---|---|
| focused new tests RED | expected FAIL: 2/2 final state assertions got `FAILED` instead of `STOPPED` |
| focused new tests + two generic timeout guards GREEN | PASS, exit 0 |
| full `SenderControllerTest`, 3 independent rerun rounds | PASS, exit 0 each |
| `:android-app:testDebugUnitTest --rerun-tasks` | PASS, exit 0 |
| `:android-app:testReleaseUnitTest --rerun-tasks` | PASS, exit 0 |
| `:android-app:lintDebug` | PASS, exit 0; 0 errors / 4 warnings |
| `:android-app:assembleDebug --rerun-tasks` | PASS, exit 0 |
| `:protocol:test --rerun-tasks` | PASS, exit 0 |
| `:protocol-netty:test --rerun-tasks` | PASS, exit 0 |
| `:desktop-app:test --rerun-tasks` | PASS, exit 0 |
| `clean build --rerun-tasks` | PASS, exit 0; 127/127 actionable tasks executed |
| `git diff --check` | PASS, exit 0; only LF-to-CRLF working-copy notices |

Fresh XML totals read after the clean build:

| Task | Suites | Tests | Failures | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| `protocol:test` | 2 | 19 | 0 | 0 | 0 |
| `protocol-netty:test` | 1 | 9 | 0 | 0 | 0 |
| `desktop-app:test` | 27 | 205 | 0 | 0 | 0 |
| `android-app:testDebugUnitTest` | 12 | 105 | 0 | 0 | 0 |
| `android-app:testReleaseUnitTest` | 12 | 105 | 0 | 0 | 0 |

Lint's four warnings are unchanged dependency-update notices (Lifecycle 2.11.0,
coroutines Android/test 1.11.0) and the existing missing application icon. No
lint error was reported.

Fresh debug APK:

- path: `android-app\build\outputs\apk\debug\android-app-debug.apk`
- size: 28,961,760 bytes
- SHA-256: `2d110aa64a8e32669b39e5e44b019310c1add311c065d94ecf79298f8b675c2f`

Read-only `adb devices -l` exited 0 and listed no attached devices. Therefore no
installation, real playback capture, LAN streaming, audible output, teardown,
or other physical-device success is claimed.

## Documentation and workspace scope

Lifecycle claims were synchronized only in:

- `docs/00-project/01-CurrentStatus.md`
- `docs/02-architecture/03-ThreadModel.md`
- `docs/04-android/01-AndroidSenderArchitecture.md`

The generated worktree `.kotlin/` directory was removed after verification.
Root untracked `task_plan.md`, `findings.md`, and `progress.md` were not changed,
deleted, or staged.
