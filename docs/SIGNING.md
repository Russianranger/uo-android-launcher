# Release signing

UO Memento Mobile 0.3.0 and later (`io.github.russianranger.uomemento.mobile`) are signed with one permanent key. Android installs an update only if it is signed with the same key, so this key must never change or be lost.

| Property | Value |
| --- | --- |
| Certificate SHA-256 | `3dfc6aa844f1d274d7ccddcfdae0497bf094be497e59514034ad01d5443b6ed4` (also in `signing/release-certificate.sha256`) |
| Subject | `CN=UO Memento Mobile, O=Russianranger` |
| Key | RSA 4096 in a PKCS12 keystore, alias `memento-mobile`, valid until 2126 |

## Where the key lives

- **GitHub repository secrets:** `MEMENTO_RELEASE_KEYSTORE_BASE64` holds the keystore file encoded as base64, and `MEMENTO_RELEASE_KEYSTORE_PASSWORD` holds its password. Secrets remain until someone deletes them.
- **The owner's offline copies:** `UO-Memento-Mobile-release-key.p12` and its password, kept in a password manager and one more safe place. GitHub never shows a secret again, so these copies are the only way to restore it.
- **Never the repository:** `.gitignore` excludes `*.p12`, `*.jks` and `*.keystore`.

## What CI does

- Builds of `main` decode the secrets and compare the key with `signing/release-certificate.sha256` before building. They sign the APK, then check its certificate against the same value before publishing.
- If a secret is missing or holds another key, the build stops before signing. CI never generates, caches or substitutes a key.
- Branch builds use a throwaway debug key and cannot update the released app.

Earlier releases kept a CI-generated key only in the GitHub Actions cache. GitHub deletes cache entries that go unused for 7 days, which is how the 0.2.22 key was lost.

## Restoring the secrets

On GitHub, open **Settings → Secrets and variables → Actions → New repository secret**. Add both names with the values from your offline copy. With the GitHub CLI:

```
base64 -w0 UO-Memento-Mobile-release-key.p12 | gh secret set MEMENTO_RELEASE_KEYSTORE_BASE64 -R Russianranger/uo-android-launcher
gh secret set MEMENTO_RELEASE_KEYSTORE_PASSWORD -R Russianranger/uo-android-launcher
```

Then re-run the failed workflow run on `main`.

## Local builds

Set `MEMENTO_RELEASE_KEYSTORE` (the `.p12` path) and `MEMENTO_RELEASE_KEYSTORE_PASSWORD` to sign with the release key. `MEMENTO_RELEASE_KEY_ALIAS` is optional and defaults to `memento-mobile`. `MEMENTO_PREVIEW_KEYSTORE` keeps the previous local JKS signing that Thor test builds use.

## App identities

| Package | Versions | Status |
| --- | --- | --- |
| `io.github.russianranger.uomemento` | 0.1.0 | Key lost |
| `io.github.russianranger.uomemento.recovery` | 0.1.1–0.2.22 | Key lost; cannot be updated |
| `io.github.russianranger.uomemento.thor` | Thor test builds | Signed locally |
| `io.github.russianranger.uomemento.mobile` | 0.3.0 and later | Permanent key |

To move from an older app, use **Saves → Save & export** or **Journal → Complete session backup** in it, then import that ZIP in the new app.
