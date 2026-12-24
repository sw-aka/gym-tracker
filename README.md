# Gym Tracker

A small Android app for tracking the weight you lift on each exercise. It
keeps a plain list, works offline, and can back itself up to a git
repository you own.

**[Download the latest version](https://github.com/sw-aka/gym-tracker/releases/latest)**
(APK, for Android 13 or later)

<p align="center">
  <img src="docs/screenshots/hero.png" alt="The exercise list, an exercise's page with its chart, and the stats page" width="820">
</p>

## Install

You need a phone with **Android 13 or later**. The app is not on Google Play.

1. On the phone, open the
   [latest release](https://github.com/sw-aka/gym-tracker/releases/latest)
   and download the file ending in `.apk` under Assets.
2. Open the downloaded file. The first time, Android says your browser may
   not install unknown apps: tap **Settings**, turn on **Allow from this
   source** and go back.
3. Tap **Install**, then open Gym Tracker and tap **Add** to enter your
   first exercise.

You can turn "Allow from this source" off again afterwards.

> Version 1.3.2 can also be installed on older phones, but it cannot load or
> save its data properly on Android 8 to 11. It has not been tested on 12.

**Updating.** Download and open the newer APK the same way. It installs
over the old one and keeps your data. To hear about new versions, install
[Obtainium](https://github.com/ImranR98/Obtainium), choose **Add App** and
enter `https://github.com/sw-aka/gym-tracker`. It tells you when there is a
new release and installs it for you.

**Uninstalling** deletes the data on the phone. Android's own cloud backup
does not include it, so set up [Backup](#backup) first if you want to keep it.

<details>
<summary>Verify your download (optional)</summary>

Every release is signed with the same key. With `apksigner` from the
Android SDK build tools:

```sh
apksigner verify --print-certs gym-tracker-1.3.2.apk
```

The certificate's SHA-256 digest must be:

```
45f462369cea11dc93e51dc6540310c4fdeb00f9d5ce45810a2bcea7bab317a1
```

</details>

## What it does

<p align="center">
  <img src="docs/screenshots/log-weight.gif" alt="Tapping Leg press, typing 130 and saving it, then holding the row to open its chart and history" width="300">
</p>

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

1. Add your first exercise in the app, so there is something to back up.
2. Create an empty private repository on any git host.
3. In the app, open Settings and enter its SSH URL, for example
   `git@github.com:you/gym-data.git`.
4. Copy the public key the app shows and add it to the repository as a
   deploy key with write access.
5. Tap **Connect**, and check and confirm the server's fingerprint when
   asked.

To move to a new phone, do the same there with the repository you already
have (skip steps 1 and 2). The app offers to restore the data. Each phone
has its own key.

The data is a folder `gym/` of small JSON files with one record per line
(`exercises.json`, `entries.json`, `renames.json`, `deletions.json`,
`order.json`), so it can be read without the app.

The app is meant for one phone per repository; it does not merge changes
made on two devices.

## Privacy

There are no accounts, ads or analytics. The app only connects to the git
server you enter for backup, and to nothing at all if you do not set one up.
The private SSH key stays on the phone, encrypted with a key from the
Android Keystore.

## Build

You need JDK 21 and the Android SDK (platform 36). Point the build at the
SDK with the `ANDROID_HOME` environment variable or a `local.properties`
file containing `sdk.dir=/path/to/sdk`.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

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

The app contains libraries and the Barlow typeface under their own licences:
see [THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt). The app shows the same
text under Settings > About > Licences.
