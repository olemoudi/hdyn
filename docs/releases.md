# Releases, channels and the self-updater

HDYN is distributed only as releases of the **private** repository `olemoudi/hdyn`; the app updates itself
(`update/`, from the oleskills `android-update-channels` skill, as in znhr/rwilco/walcott). The owner is the
only user: the default channel is **alpha**.

## Bootstrapping (once)

1. Release key outside the repo: `~/.hdyn-signing/release.jks` + `~/.hdyn-signing/keystore.properties`
   (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; `chmod 600`). Back the folder up off this PC:
   losing it ends the update chain. Never echo or log the passwords.
2. Build a release once (`./gradlew :app:assembleRelease`) and read the certificate digest:
   `~/Android/Sdk/build-tools/35.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk`
   → the `SHA-256 digest:` line (lowercase hex).
3. Repository secrets (outside an identity folder: `ssk run olemoudi -- gh …`):
   ```sh
   base64 -w0 ~/.hdyn-signing/release.jks | gh secret set HDYN_KEYSTORE_B64
   gh secret set HDYN_STORE_PASSWORD      # prompts; never pass secrets on the command line
   gh secret set HDYN_KEY_ALIAS
   gh secret set HDYN_KEY_PASSWORD
   gh secret set HDYN_CERT_SHA256
   ```
4. If `main` is protected, allow `github-actions[bot]` to push to it (the channel commit).
5. On the phone: Settings → GitHub token = a fine-grained PAT with **Contents: read-only on olemoudi/hdyn**
   (plus read/write on the backup repository if the same token is used for backups).
6. First release `v0.1.0-alpha` installed by hand; then `v0.1.1-alpha` must arrive and install by itself.

## Rules

- Two channels, chosen by the tag: `vX.Y.Z-alpha` → **alpha** (GitHub pre-release) and `vX.Y.Z-beta` →
  **beta** (normal release). Any other tag fails the Release workflow. Phones follow one channel
  (Settings → Updates) and read `channels/<channel>.json`, which CI commits after each release.
- **Every release is an alpha.** Cut a beta only when the owner says so in words ("promote the alpha to
  beta"). Never offer beta as an option when asking what to cut.
- To cut an alpha: raise `versionCode` by 1 and set `versionName = "X.Y.Z-alpha"` in `app/build.gradle.kts`
  (exactly one line each — CI greps them; never write the pattern in a comment); optionally write
  `release-notes/X.Y.Z-alpha.json` (`{"es": "...", "en": "..."}`, short, for a user; `es` is the release body);
  run `./gradlew :core:test :app:testDebugUnitTest`; commit on `main` as `X.Y.Z-alpha: <what changed>`;
  `git tag vX.Y.Z-alpha`; `git push origin main vX.Y.Z-alpha` (as `ssk run olemoudi -- git push …`).
- A promotion is a rebuild, not a re-tag: `versionCode + 1`, `versionName = "X.Y.Z-beta"`, notes summarising
  the alphas since the last beta, commit `X.Y.Z-beta: the alpha channel, promoted`, tag `vX.Y.Z-beta`.
- Never hand-edit `channels/*.json`. Never mark a beta as pre-release. Never put `[skip ci]` in a commit you
  write, and never tag a commit made by a bot (channel pointer): the tag would not start the Release workflow.
- Verify a release with `gh run list --workflow release.yml`, `gh release view vX.Y.Z-alpha` and
  `git fetch && git log origin/main -1` (expect `chore: point the alpha channel at X.Y.Z-alpha [skip ci]`).
  Then `git pull` before the next change (the bot committed to main).
- No rollback on Android: a bad release is fixed only by a newer versionCode.
- The release key lives in `~/.hdyn-signing/` and in CI secrets. Never commit it, print it, or re-sign with a
  different key.
- The updater is the one part that cannot be fixed remotely: any change to `update/` needs its JVM tests green
  and a real-phone check that the NEXT release still installs.
- Debug builds (`es.makensi.hdyn.debug`) never self-update (`Updates.init` / `Updater.attempt` guard).

## CI

- `.github/workflows/release.yml` (tag `v*`): `test` (guards: suffix, tag == `v$versionName`, on main; then
  `:core:test :app:testDebugUnitTest`, no secrets) → `build` (the key exists only in its one step; the APK's
  certificate must equal `HDYN_CERT_SHA256`) → `publish` (`contents: write`: release + `hdyn.apk` +
  `mapping.txt`, verifies the uploaded asset, then commits `channels/<channel>.json` forward-only).
- `.github/workflows/ci.yml`: tests + debug build on pushes to main and PRs.
- `scripts/gradle_retry.sh` retries Gradle only on dependency-resolution failures (Maven Central 429s).
