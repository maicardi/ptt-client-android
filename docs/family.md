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


## Central directory and feedback
Use the maicardi/ptt-server custom/family branch for names, per-channel PINs and disabled channels. Desktop Settings → Server administration updates the authenticated API. The admin password is entered at the time of editing and is not embedded or persisted. The catalog is refreshed every 30 seconds while connected or reconnecting; a rejected PIN stops automatic guessing. Remembering PINs uses Android Keystore or Linux Secret Service (install libsecret-tools and run a keyring service); on other systems or failure it falls back to in-memory storage. No clear PIN is saved in app preferences. The server independently checks every handshake, including old clients. Names and enabled flags are cached locally while offline; server admission remains authoritative. The adult screen has a live VOX meter and threshold, matching the detector's dBFS scale; the mic is metered only when capture is already allowed. Anti-feedback combines spectral gating, a narrow-band notch, post-TX cooldown and optional native Android AEC. It is not guaranteed to remove all acoustic loops or recognize speech, particularly near another device.

## Desktop and PIN usability
The default desktop window is 480 × 820 dp, still resizable. The adult runtime VOX gate is visible only while VOX is enabled. Adult unlock and channel entry submit automatically after four digits, with physical Enter/numpad Enter and IME Done wired to the same guarded submission; first-run PIN creation still uses explicit confirmation. The server-admin password field submits on Enter before login. Server rate limits and authorization are unchanged.
