# Gym Tracker

**An Android app that remembers the weight you lift on each exercise.** It
shows your last and your best weight in one plain list, so you know what to
load next.

- **Simple:** no plans, sets or reps to fill in. Tap an exercise, type the
  weight, done.
- **Private:** no account, no ads, no tracking. It works offline.
- **Yours:** your data stays on your phone. You can back it up to your own
  git repository.

**[Download the latest version](https://github.com/sw-aka/gym-tracker/releases/latest)**
(for Android 13 or later)

<p align="center">
  <img src="docs/screenshots/hero.png" alt="The exercise list, and an exercise's chart and history" width="820">
</p>

## Install

The app is not on Google Play. You install it from this page:

1. On your phone, open the
   [latest release](https://github.com/sw-aka/gym-tracker/releases/latest)
   and download the file ending in `.apk` under **Assets**.
2. Open the downloaded file. If Android says your browser may not install
   apps, tap **Settings**, turn on **Allow from this source** and go back.
3. Tap **Install** and open Gym Tracker.

Then tap **Add** to enter your first exercise.

**Update:** download and open the newer APK the same way. Your data stays.
[Obtainium](https://github.com/ImranR98/Obtainium) can tell you about new
versions: choose **Add App** and enter `https://github.com/sw-aka/gym-tracker`.

**Uninstall:** this deletes the data on the phone. Set up a
[backup](#backup) first if you want to keep it.

**Older phones:** the app also installs on Android 8 to 12, but nobody has
tested it there. Do not use version 1.3.2 or older on Android 8 to 11: it
cannot save your data properly.

## How to use it

<p align="center">
  <img src="docs/screenshots/log-weight.gif" alt="Tapping Leg press, typing 117.5 and saving it, then saving Deadlift's weight again" width="300">
</p>

| To do this | Do that |
|---|---|
| Save a weight | Tap the exercise and type the weight |
| See the chart and every earlier weight | Hold the exercise |
| Correct or delete a weight | Open the exercise's history and tap the weight |
| Add a weight you forgot | Open the exercise's history and tap **Add log** |
| Rename, sort or delete exercises | Tap **Edit** above the list |
| See your visits and progress | Open **Stats** |

In the list, **Last** is your last weight and **Best** is your best. Gold
numbers changed during this visit.

You never start or end a visit. Weights saved less than five hours apart
count as one visit; you can change the five hours in Settings.

Weights have no unit, so use kilograms or pounds as you like.

<table align="center">
  <tr>
    <td align="center"><img src="docs/screenshots/history.png" alt="An exercise's history" width="250"><br>History</td>
    <td align="center"><img src="docs/screenshots/edit-log.png" alt="Changing a log" width="250"><br>Change a weight</td>
    <td align="center"><img src="docs/screenshots/edit-mode.png" alt="Edit mode" width="250"><br>Edit the list</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/list-light.png" alt="The list in the light theme" width="250"><br>Light theme</td>
    <td align="center"><img src="docs/screenshots/stats-light.png" alt="The stats page in the light theme" width="250"><br>Stats, light</td>
    <td></td>
  </tr>
</table>

## Backup

Backup is optional. It needs a git repository of your own, for example a free
private one on GitHub.

1. Create an empty private repository.
2. In the app, open **Settings** and tap **Copy public key**.
3. Add this key to the repository as a deploy key with write access. On
   GitHub: **Settings**, **Deploy keys**, **Add deploy key**, and tick
   **Allow write access**.
4. Enter the repository's SSH address in the app, for example
   `git@github.com:you/gym-data.git`, and tap **Connect**.
5. The app shows the server's fingerprint. Compare it with the one your git
   host publishes and confirm it.

From then on the app backs up every change by itself. The backup is not
encrypted, so keep the repository private.

**New phone?** Do steps 2 to 5 there with the same repository. The app offers
to restore your data.

Use each repository with one phone only. The app cannot merge changes from
two phones.

## Privacy

The app connects only to the git server you enter for backup. Without a
backup it connects to nothing. The key for your backup stays on the phone and
is stored encrypted.

## For developers

<details>
<summary>Verify your download</summary>

Every release is signed with the same key. Check it with `apksigner` from the
Android SDK build tools, using the name of the file you downloaded:

```sh
apksigner verify --print-certs gym-tracker-1.4.1.apk
```

The certificate's SHA-256 digest must be:

```
45f462369cea11dc93e51dc6540310c4fdeb00f9d5ce45810a2bcea7bab317a1
```

</details>

<details>
<summary>How the data is stored</summary>

The data is a git repository on the phone, and every change is one commit, so
the full history is kept. The folder `gym/` holds small JSON files with one
record per line (`exercises.json`, `entries.json`, `renames.json`,
`deletions.json`, `order.json`). You can read them without the app. Deleted
exercises and weights stay in the data, marked as deleted.

</details>

<details>
<summary>Build the app</summary>

You need JDK 21 and the Android SDK (platform 36). Point the build at the SDK
with the `ANDROID_HOME` environment variable or a `local.properties` file
containing `sdk.dir=/path/to/sdk`.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

- `core`: plain Kotlin rules (records, visits, stats). No Android, no git.
- `git`: the local repository and the SSH backup, built on JGit and Apache
  MINA sshd.
- `app`: the Android app, written with Jetpack Compose.

Without further setup, debug builds are signed with the debug key of your
machine and release builds (`assembleRelease`) are not signed at all. To sign
every build with your own key, so that updates install over the app without
losing its data, create `signing/signing.properties` (git ignores the folder):

```properties
storeFile=signing/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

</details>

<details>
<summary>Make a release</summary>

Work happens on the `dev` branch. When `dev` is merged into `main`,
`.github/workflows/release.yml` builds a signed APK and publishes it as a
GitHub release, but only when `version` in `version.properties` is higher than
every release made so far. It needs three repository secrets:

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_BASE64` | the keystore file, base64 encoded |
| `SIGNING_PASSWORD` | the keystore password (also used as the key password) |
| `SIGNING_KEY_ALIAS` | the alias of the key in the keystore |

</details>

## License

Copyright (C) 2026 Samuel

Gym Tracker is free software under the GNU Affero General Public License,
version 3 only (`AGPL-3.0-only`), without any warranty. See
[LICENSE](LICENSE). The bundled libraries and the Barlow typeface keep their
own licenses: see [THIRD-PARTY-NOTICES.txt](THIRD-PARTY-NOTICES.txt), or
Settings > About > Licences in the app.
