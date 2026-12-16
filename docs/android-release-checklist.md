# Android release checklist

Keeping the app working on each new Android version (#76). Go through it every year: Google Play raises
the required target API level each August, about a year after each Android release.

## Target API level

- [ ] Check Google Play's requirement for new apps and updates:
      <https://developer.android.com/google/play/requirements/target-sdk>.
      As of December 2026: since 31 August 2026 (extensions ran to 1 November 2026) new apps and updates must
      target Android 16 (API 36). The app targets 36 (`app/build.gradle.kts`), so it meets that. Expect the
      next step, Android 17 (API 37), around August 2027.
- [ ] Before raising `targetSdk`, read that Android version's "behavior changes: apps targeting" page and
      test every connection type: raising it changes how the app runs, not just a number.
- [ ] Update `compileSdk` with it, and the version in `CLAUDE.md` (Build and run).

## Before each Android release

Run the app on the beta, on the emulator and on a real phone (a Samsung if possible):

- [ ] Connect over Bluetooth Classic, Bluetooth LE, Wi-Fi and USB, and with the demo car.
- [ ] Stay connected in the background with the screen off for 15 minutes or more: the notification stays,
      live data keeps going (lighter), driving alerts still arrive.
- [ ] Notifications: the permission request, driving alerts, the connection notification.
- [ ] Edge-to-edge: nothing hidden behind the status or navigation bar, in light and dark.
- [ ] Back: system back and the back gesture on every screen.
- [ ] The home screen widget, large and small.
- [ ] Auto-connect on launch and reconnect after the adapter drops out.

## After each release

- [ ] Watch Android vitals (crashes, freezes / ANRs) in Play Console for the new version. It's free and needs
      no library.
- [ ] Read new low reviews for "won't connect" or "won't open" on the new version.
