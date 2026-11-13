# BanterLore automated Google Play releases

The workflow in `.github/workflows/android-release.yml` builds a signed Android App Bundle and uploads it to Google Play.

- A push to `main` publishes to the **internal** testing track.
- A tag such as `v1.14.0` publishes to the **production** track.
- The `production` GitHub environment should have a required reviewer enabled before production tags are used.

## GitHub Actions secrets

Open:

`Repository → Settings → Secrets and variables → Actions → New repository secret`

The worker prefers encrypted **Secrets**. For compatibility, it falls back to repository **Variables**, so the values can be stored in either section:

```text
ANDROID_KEYSTORE_BASE64
ANDROID_KEYSTORE_PASSWORD
ANDROID_KEY_ALIAS
ANDROID_KEY_PASSWORD
PLAY_SERVICE_ACCOUNT_JSON
```

Do not commit the JKS, passwords, or service-account JSON to Git. Do not place them in this file.

Variables are not masked like Secrets and should not be used for long-term credential storage. Move these values to the **Secrets** tab when possible, and rotate any password that has been exposed in a screenshot or log.

## Create ANDROID_KEYSTORE_BASE64 on Windows

Run this as one complete PowerShell command, replacing the path if necessary:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\Users\vincent\banterlore_key.jks")) | Set-Clipboard
```

Then paste the clipboard contents into the `ANDROID_KEYSTORE_BASE64` secret. This is one long line. It must be Base64 text, not the numbered raw bytes printed by `ReadAllBytes`.

## Play service account

`PLAY_SERVICE_ACCOUNT_JSON` is the complete JSON key downloaded from Google Cloud for a service account. Add that service account email in Google Play Console under **Users and permissions**, then grant it access to the `com.banterlore.app` application and permission to manage releases.

## First test

After all five secrets exist, make a small commit and push it to `main`. Open the repository's **Actions** tab and inspect the run. The workflow must finish both the build and Google Play upload jobs. The resulting release will be in the Play Console's **Internal testing** track.

To publish a reviewed production release later:

```powershell
git tag v1.14.0
git push origin v1.14.0
```

The workflow uses an automatically increasing CI `versionCode`, starting above the current version code 13. The local Android project version can still be updated normally for the displayed version name.
