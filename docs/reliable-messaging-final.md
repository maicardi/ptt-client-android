# Walkie Talkie 2.3.0 final release gate

Use the existing signing identity. Keep the 2.2.0 public update channel unchanged until the new server is installed and verified. Do not publish from the development branch.

Complete the scenarios in [RC1 acceptance checklist](reliable-messaging-rc1.md), plus:

- Android: repeated voluntary disconnect/Connect, network interruption, service restart, without losing an unfinished offline recording.
- Select direct: refresh immediately and periodically; old servers and failed refreshes must show unknown presence, not a false online claim.
- Test fixed TX selector size, group and direct RX concurrently, DND/Toggle colours and meter in phone/tablet/desktop layouts.
- A34: compare default communication, standard MIC and recognition sources. Try 0 dB first, then raise gain gradually. Test local replay; no network audio or history entry should be created. Verify AGC and no clipping. Keep original defaults for existing installations.
- Recover and discard interrupted drafts with explicit confirmation; verify the wrong owner cannot send them.
- Admin: group/direct archive tabs, individual retention and quotas, complete canonical WAV, archive deletion independent of delivery, persistence of policy after server restart.
- Ensure users have been informed about direct recording before enabling it. Archive direct audio requires explicit server flags.
- Verify Android and Debian signed updates in place, preserving history, settings and identity.

Automated tests do not establish device audio quality, actual deployment compatibility or successful update installation. Publish both update channels only after these gates have been checked.
