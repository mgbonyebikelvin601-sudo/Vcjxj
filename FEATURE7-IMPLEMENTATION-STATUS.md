# Feature 7 implementation status

This source package is the branding and launcher-recovery correction milestone. It does **not** claim Feature 7 is implemented.

The agreed Feature 7 design includes automatic cross-app triggers based on foreground-package changes or Accessibility text appearing in another app, followed by a WebView launch over that app. This package does not add that cross-app overlay behavior. A safe implementation can provide independently configured tasks, URLs, phrase matching, timers, preloaded WebViews, close controls, and history inside a clearly visible Kita task screen, opened by the device owner.

## Branding and launcher recovery changes
- App display name: `Kita — earnings`.
- Android Accessibility service label: `Libreng hanggang ₱30,000`.
- The AccessibilityService now also applies a previously owner-approved auto-hide setting when it connects, reducing reliance on the MainActivity polling loop.
- Hiding still requires prior explicit owner opt-in and a working persistent Restore icon notification. If notification recovery is unavailable, the launcher icon remains visible.
- Admin Show Icon and the notification Restore icon remain available.

No Gradle build or physical-device test is claimed in this delivery.
