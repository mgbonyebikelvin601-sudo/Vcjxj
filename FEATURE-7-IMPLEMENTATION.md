# Kita Feature 7 — App-triggered website automation

Feature 7 adds Admin-managed independent task records at `apppilot/devices/{deviceId}/feature7/tasks/{taskId}` and a device master switch at `feature7Enabled`. Each task supports name, installed package, HTTP(S) URL, `app_active` or `text` trigger mode, newline/comma/semicolon-separated phrases, exact/contains matching, case sensitivity, delay seconds (0–3600), close phrases, and an enabled flag.

The Accessibility service evaluates foreground package changes and exposed event text. Pending launches are cancelled when another package becomes foreground. A launch opens `Feature7Activity`, a separate Kita-branded WebView with JavaScript, DOM storage, cookies, page progress, Back and Close. The prior target app is relaunched after closing when Android permits. Admin can issue `FEATURE7_CLOSE`. Per-task status and a rolling UI-visible recent-history list are written under `feature7/status` and `feature7/history`.

Important platform limits: Android can restrict background activity launches; the selected app may not expose all UI text; relaunching an app does not guarantee restoration of its exact previous screen. WebView is initialized when the task launches (not pre-warmed). Only one Feature 7 WebView is allowed at a time.

Feature 1's existing Activity and detection settings are not modified. Original vitRemote HTTPS/PIN and MediaProjection/WebRTC code paths are retained.

## Verification
- Source ZIP integrity verified.
- AndroidManifest.xml parses as XML.
- Admin module JavaScript passes `node --check`.
- Full Gradle build was attempted but could not run because this environment could not download Gradle 9.5.0 (`UnknownHostException: services.gradle.org`). No APK/device test is claimed.
