# Walkie Talkie 2.3.0 — RC1 (private test)

This candidate is not an update-channel release. Version name stays numeric for Android and Debian; the artifact name identifies RC1. Use the existing permanent signing identity and encrypted CI artifact. Do not tag or publish it.

Server must enable reliable delivery explicitly, after informing users. Keep the existing tenant and archive data volumes and back up the tenant data before running a test server. Do not enable on production until acceptance.

## Acceptance checklist
- Test Android + Linux, clean install and upgrade from 2.2.0 with history and credential preserved.
- Group: begin online, cut network while holding PTT, reconnect, release; compare full audio, no duplicated history row.
- Group: recipient absent for less than 15 minutes; verify later delivery, and voluntary disconnect excludes subsequent transmissions. PIN change blocks older queued audio.
- Direct: two phones and a desktop; one durable ACK per class, fallback after 30 seconds; verify sender status, no replay of exact complete live preview, partial preview recovers full PCM.
- Repeat with DND, simultaneous Multi-RX, VOX and child mode; ensure no overlapping audio and no new automatic VOX TX offline.
- Restart sender, recipient and test server before ACK; verify outstanding data persists and retry is idempotent.
- Verify revoked device, changed tenant membership, protected channels and expired messages fail closed; verify outbox full leaves existing recordings intact.
- Check settings, translations, release-notes dialog, notifications and physical PTT controls.
- Verify archive deletion is independent of reliable delivery; inspect Super Admin diagnostics.

CI does not substitute for testing audio hardware, mobile background behavior, tunnel interruption, or a full server/client installation. Live reception is best effort; durable delivery is confirmed only by ACK. If no valid exact preview proof survives, the receiver may replay the full message.
