# SilcoNG signing

Every published SilcoNG APK must be signed with **one persistent keystore**.
Android only installs an update over an existing app when the signing
certificate is identical; a different certificate forces an uninstall
(and loses app data).

Until v1.0.2 there was no `signingConfigs` block and CI published the
`assemblePlaystoreDebug` variant, so AGP generated a fresh debug keystore
on each ephemeral GitHub runner. Every release therefore had a different
certificate, and those keys are unrecoverable — the runners are gone and
no fingerprint was recorded. Users on v1.0.2 or older must uninstall
**once** when moving to the first persistently signed release. From that
release on, updates install in place.

## GitHub secrets (required for any release)

Create these in the repository under
**Settings → Secrets and variables → Actions → New repository secret**.
Values are entered only there (or via a secure form) — never in chat,
never committed, never in workflow YAML.

| Secret | Value |
|---|---|
| `SILCONG_KEYSTORE_BASE64` | The keystore file, base64-encoded as one line |
| `SILCONG_KEYSTORE_PASSWORD` | Keystore (store) password |
| `SILCONG_KEY_ALIAS` | Key alias inside the keystore (e.g. `silcong`) |
| `SILCONG_KEY_PASSWORD` | Password of that key entry |

`.github/workflows/build.yml` decodes the keystore into `$RUNNER_TEMP`,
checks it opens with the store password and alias, passes the path plus
passwords to Gradle as `SILCONG_KEYSTORE_PATH` / `SILCONG_KEYSTORE_PASSWORD`
/ `SILCONG_KEY_ALIAS` / `SILCONG_KEY_PASSWORD`, deletes the decoded file
after the build, and prints the signer certificate SHA-256 fingerprint of
every APK (public information, also inside each APK). That fingerprint
must be identical across all APKs and across every future release; if it
ever changes, stop and investigate before publishing.

## Generating the keystore (one time only)

Generate it **once**, back it up somewhere durable and private together
with both passwords and the alias, and never regenerate it. Losing it
means every user must uninstall again; there is no recovery and no
Android key-rotation lineage is set up.

```sh
keytool -genkeypair -v \
  -keystore silcong-release.jks -storetype PKCS12 \
  -alias silcong \
  -keyalg RSA -keysize 4096 \
  -validity 10000 \
  -dname "CN=SilcoNG, O=HashtagAlireza, C=IR"
# enter a strong store password and key password when prompted

# base64 for the SILCONG_KEYSTORE_BASE64 secret (Linux/macOS):
base64 -w0 silcong-release.jks   # macOS: base64 -i silcong-release.jks
```

`*.jks`, `*.keystore`, `*.p12` and `signing.properties` are git-ignored;
keep it that way.

## Fallback behaviour (no secrets)

- **Release runs** (a `v*` tag, or manual dispatch with `release_tag`):
  the workflow **fails before building** if any of the four secrets is
  missing. It will never publish an ephemerally signed release again.
- **Non-release CI / local builds / `test.yml`** with none of the env vars
  set: a workflow warning is printed and the `release` build type is left
  unsigned instead of using a throwaway key. The `debug` build type always
  uses AGP's default debug keystore (ephemeral on CI), whether or not the
  env vars are set. Debug APKs are for testing only — they will not install
  over a published release.
- **Partial configuration** (some but not all of the four values) is a
  hard error in both the workflow and `V2rayNG/app/build.gradle.kts`,
  naming the missing variables, so a typo cannot silently downgrade
  signing.

Only the `release` build type uses the persistent `silcong` signing
config when the env vars are present; CI publishes the playstore release
variant (`assemblePlaystoreRelease`). The `debug` build type is never
production-signed, so a debug APK can never be mistaken for — or installed
over — a published release.
