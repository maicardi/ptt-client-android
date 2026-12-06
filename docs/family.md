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


## Audio optimization and VOX

The receiver uses shared PCM16LE AGC (enabled by default, maximum gain +24 dB),
compression, a peak limiter and an optional noise gate. Playback volume remains
downstream. History recordings keep the original PCM; replay is processed too.

VOX is off by default. Both adult and child can toggle it from the main screen.
Only adults can tune sensitivity, release delay, receiver gain/noise gate and
Android background use. The detector is amplitude based (not speech recognition);
loud ambient sounds may trigger transmission. The microphone is sampled locally
only when VOX is armed and the channel is available. The first 400 ms are kept in
RAM; the server must grant the floor before any audio is transmitted. Frames
are sent at capture pace. Incoming or history playback inhibits VOX, with a
native queue/in-flight checks and at least a 1.5-second playback tail guard after the last write. Manual PTT works as before; a press during an
automatic transmission can take it over. Background VOX on Android is opt-in and
depends on OS microphone permission and foreground service availability.
Desktop's existing foreground provider treats the running application as active.

