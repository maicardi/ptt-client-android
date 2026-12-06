# Walkie Talkie family edition

Android and desktop (Linux installer). The family branch uses the default secure relay
wss://ptt.0lim.it:443 and a locally stored four-digit adult PIN. Child mode hides the
volume, route, channel, connection and navigation controls. It is not a kiosk or OS
parental-control mechanism. Clearing app data resets the profile.

The optional PTT_FAMILY_TOKEN environment variable must contain the hexadecimal relay
access token. It is embedded at build time, never checked into Git. It is sent only to
the default encrypted family relay unless an explicit access token is entered by the
adult. Do not publish APKs, packages, caches or logs containing the embedded credential.
An embedded token can be recovered by anyone holding an unencrypted package.

The Family CI workflow builds Android and Linux, using the PTT_FAMILY_TOKEN environment.
It publishes only a GPG-encrypted archive; decrypt locally using the family relay token:
```sh
gpg --output walkie-talkie.tar.gz --decrypt walkie-talkie.tar.gz.gpg
tar -xzf walkie-talkie.tar.gz
```

The test APK is debug-signed until the four ANDROID_KEYSTORE secrets are configured.
A debug signing key on a hosted runner is not stable across runs. Uninstall a debug build
before installing an APK signed with a different key; this removes its settings.
