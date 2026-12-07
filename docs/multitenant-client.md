# Multi-tenant client foundation — development only

TenantApi and TenantCredentials are scaffolding, not enabled by the existing radio.
The branch CI runs tests without family tokens and does not publish APK or DEB artifacts.
Tenant API endpoints target the fixed trusted relay via HTTPS; WebSocket URLs are scoped
by the compound TenantChannel identity, with tokens and channel PINs only in headers.

Device credentials: Android Keystore AES-GCM; desktop Linux Secret Service; iOS unsupported
(fail closed). Administration tokens and PINs must remain in memory. Do not write them
to DataStore or log them. Enrollment UI must check secure storage availability before
redeeming an invite, avoid logging the returned credential and report persistence errors.

Remaining integration: onboarding and QR scanning, tenant membership selection and storage,
scoped channel PINs/catalog/presences, controller endpoint selection, cross-tenant Multi-RX
and history identities, admin panels and adult-mode elevation teardown, universal build
without the shared legacy token, migration and regression tests.
No existing runtime screen or connection path is switched by this foundation.

Preview settings panel: manual activation and additional membership, server-side PIN elevation,
scoped tenant/channel administration, QR generation, member/invitation revocation and desktop-only
super administration UI. Admin lease is discarded on leaving the panel and revocation attempted.
The current radio remains on its legacy path; no production package is generated. Camera scanning,
initial onboarding, live selection and cross-tenant audio integration remain required.
