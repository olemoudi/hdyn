# Diagnostics (always on)

- `diag/DiagLog` keeps an always-on log: two rotating 256 KB files in `filesDir/diag`, levels I/W/E/F,
  per-minute caps, repeat folding, a crash handler, and Android's record of how earlier processes ended
  (`ApplicationExitInfo`: crashes, ANRs, low-memory kills, force-stops) logged at start (`diag/ExitReasons`).
- Settings → Diagnostics copies `diag/DiagReport`: header (version + channel, versionCode, git sha, device,
  API, zone, process uptime) + `## Phone` (`diag/DeviceHealth`: notifications, battery optimisation,
  background restriction, standby bucket, hibernation, location fine/background + services, activity
  recognition, Play Services, network, WorkManager) + app state sections (the tracker, places, backup) +
  the log tail, ending `== end ==`.
- **Privacy is strict**: HDYN's data is where the owner lives and goes. The log and the report never carry
  coordinates (not even `Redactor.coarse` unless a problem cannot be debugged without it), place names,
  trip contents, the backup repository's name, tokens or the passphrase. Places and trips appear as
  8-char ids (`Redactor.shortId`) or 4-hex tags (`Redactor.tag`); distances and durations are fine.
- **When adding code**: every background entry point (worker, receiver, service, geofence/activity event)
  logs start and outcome with `DiagLog.i(tag, "…")`; every branch that decides *not* to do something the
  user expects (a trip not started, a trip discarded, a backup skipped) logs why, with its inputs
  (`key=value`); every swallowed exception is `DiagLog.w(tag, "what failed", e)`. One short line; reuse the
  subsystem's tag (`App`, `Track`, `Fence`, `Activity`, `Work`, `Backup`, `Net`, `Update`, …). Use
  `runCatchingCancellable` around suspend code.
- **New feature with state** → add a section to the report (its settings, last run, next run, errors,
  back-off; entities the log mentions always included) and extend `DiagReportTest`, privacy assertions included.

## Reading a pasted diagnostics report

1. Check it arrived whole (`== end ==` last) and which build it is (`app <versionName> (<code>) … git <sha>`).
2. `now` + zone and `process up`: a short uptime around the incident means the process died — look for
   `Exit:`, `Crash` (level F) and `ANR` lines. A force-stop removes geofences, activity transitions and jobs
   until the app is opened.
3. `## Phone` first: notifications OFF, battery optimised, background restricted, bucket RARE/RESTRICTED,
   hibernation, location services OFF or no `+background`, activityRecognition=n, Play Services unavailable,
   work NOT SCHEDULED explain most "it did not detect my trip" reports before any code is read.
4. Find the decision line nearest the reported time; follow its id into the state section.
5. `N lines dropped` or `repeated N more times` near the incident: something was flooding; find what.
6. If the report could not answer the question, say exactly what was missing and add that log line or
   report field in the same change.
7. Don't ask the user for `adb logcat`; ask for a fresh report after reproducing the problem.
