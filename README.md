# Gym Tracker

A small Android app for tracking the weight you lift on each exercise. It
keeps a plain list, works offline, and can back itself up to a git
repository you own.

<p align="center">
  <img src="docs/screenshots/hero.png" alt="The exercise list, an exercise's page with its chart, and the stats page" width="820">
</p>

## What it does

- **A list of exercises** with the last weight and the best weight for each.
  Tap a row to log a new weight.
- **Visits are worked out for you.** Logs with less than five hours between
  them (changeable in Settings) are one visit, counted on the day it
  started. Nothing has to be started or saved. Anything that changed in the
  current visit is shown in gold.
- **History per exercise.** Hold a row to see a chart and every log. Logs
  can be corrected, deleted, or added afterwards for a visit you missed.
- **Stats.** Visits this week, a six week calendar, and how much each
  exercise changed over a period you choose.
- **Edit mode** to rename, reorder and delete exercises. Deleted exercises
  and logs stay in the data, marked as deleted.
- **Dark and light themes.**
- **No units.** A weight is just a number.

<table align="center">
  <tr>
    <td align="center"><img src="docs/screenshots/history.png" alt="An exercise's history" width="250"><br>History</td>
    <td align="center"><img src="docs/screenshots/edit-log.png" alt="Changing a log" width="250"><br>Change a log</td>
    <td align="center"><img src="docs/screenshots/edit-mode.png" alt="Edit mode" width="250"><br>Edit mode</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/list-light.png" alt="The list in the light theme" width="250"><br>Light theme</td>
    <td align="center"><img src="docs/screenshots/stats-light.png" alt="The stats page in the light theme" width="250"><br>Stats, light</td>
    <td></td>
  </tr>
</table>

## Backup

The app stores its data as a git repository on the phone and can push it to
a remote over SSH. Every change is one commit, so the full history of your
data is kept.

1. Create an empty private repository on any git host.
2. In the app, open Settings and enter its SSH URL, for example
   `git@github.com:you/gym-data.git`.
3. Copy the public key the app shows and add it to the repository as a
   deploy key with write access.
4. Confirm the server's fingerprint when asked.

The data is a folder `gym/` of small JSON files with one record per line
(`exercises.json`, `entries.json`, `renames.json`, `deletions.json`,
`order.json`), so it can be read without the app.

The app is meant for one phone per repository; it does not merge changes
made on two devices.

## Build

You need JDK 21 and the Android SDK (platform 36). Point the build at the
SDK with the `ANDROID_HOME` environment variable or a `local.properties`
file containing `sdk.dir=/path/to/sdk`.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. It runs on Android
8.0 (API 26) and later.

### Signing

Without further setup, debug builds are signed with the debug key of your
machine and release builds (`assembleRelease`) are not signed at all. To
sign every build with your own key, so that updates install over the app
without losing its data, create `signing/signing.properties` (the folder is
ignored by git):

```properties
storeFile=signing/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

### Releases

Work happens on the `dev` branch. When `dev` is merged into `main`,
`.github/workflows/release.yml` builds a signed APK and publishes it as a
GitHub release, but only when `version` in `version.properties` is higher
than every release made so far. It needs three repository secrets:

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | the keystore file, base64 encoded |
| `SIGNING_PASSWORD` | the keystore password (also used as the key password) |
| `SIGNING_KEY_ALIAS` | the alias of the key in the keystore |

## Project layout

- `core`: plain Kotlin rules (records, visits, stats). No Android, no git.
- `git`: the local repository and the SSH backup, built on JGit and Apache
  MINA sshd.
- `app`: the Android app, written with Jetpack Compose.

## Licence

Copyright (C) 2026 Samuel

This program is free software: you can redistribute it and/or modify it
under the terms of the GNU Affero General Public License as published by
the Free Software Foundation, version 3. See [LICENSE](LICENSE).

The Barlow typeface is included under the SIL Open Font License; see
[docs/BARLOW-OFL.txt](docs/BARLOW-OFL.txt).
