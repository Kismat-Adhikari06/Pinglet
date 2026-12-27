# Local protocol version 1

Windows generates a self-signed TLS certificate and a random 256-bit bearer secret. Both are protected at rest with Windows DPAPI for the current user. The QR contains the version, a local WSS endpoint, the SHA-256 certificate fingerprint and the bearer secret. The QR is a credential and must be kept private.

Android pins the complete certificate fingerprint from the QR before sending the bearer secret in the WebSocket authorization header. Hostname matching is replaced by this exact certificate pin. The secret authenticates the Android client to Windows. Android stores the QR data encrypted with an Android Keystore key. Rotate the Windows secret to invalidate existing pairings and disconnect peers.

TLS protects the payload end to end between Android and Windows on the direct connection. No TLS interception or cloud relay is supported in this version. A future relay needs application-layer end-to-end encryption before it may carry real data. Do not send the local bearer secret to a relay.

Each WebSocket text message is a UTF-8 JSON object with these fields.

```json
{"v":1,"kind":"notification","app":"Pinglet","title":"Synthetic test","body":"Hello from Android."}
```

Kinds are `notification` and `call`. App, title and body are limited to 120, 240 and 2000 characters respectively. The server caps messages at 48 KiB. Reconnection establishes a new authenticated TLS session.

An optional `icon` field contains a base64-encoded PNG of the originating app's launcher icon. Android sends it only when the server advertises `X-Pinglet-Icons: 1`. Images are limited to 12 KiB before encoding and 64 pixels per side. Windows validates and re-encodes the image for the toast logo. Its bounded cache contains app icons only.

Events may include a UUID `id`. Servers advertising `X-Pinglet-Ack: 1` acknowledge accepted events by ID. Android keeps up to 16 pending events in memory for at most 90 seconds and retries unacknowledged events after reconnecting. Windows deduplicates recent IDs in memory. There is no persistent notification history.

The QR secret is long-lived until rotated. Any holder can connect. This prototype has one shared pairing credential, so revocation affects all paired phones.
