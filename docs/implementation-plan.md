# Local-first implementation plan

## 1. Toolchain

Reuse Java 17, Android SDK 36 and Node. Install .NET 10 SDK in a user-local directory without Visual Studio or persistent PATH changes. Pin a compatible Android Gradle Plugin and Gradle Wrapper. Build using command-line tools.

## 2. Local security and transport

Define a versioned protocol before sending real notifications. Windows creates a local TLS certificate and a high-entropy pairing secret. The QR code carries the endpoint, certificate fingerprint and secret. Android pins the certificate and authenticates with the secret over TLS. TLS provides authenticated encryption on the direct connection. Protect persistent secrets with Windows DPAPI and Android Keystore. Keep secrets out of logs and URLs. Document rotation and trust boundaries.

Separate event capture, serialization and transport interfaces. Bound message size and reconnect attempts. Use network changes to trigger retries. Advertise the Windows endpoint with mDNS and search briefly while disconnected, treating announcements as untrusted until the TLS pin is verified.

## 3. Android

Use NotificationListenerService and per-app forwarding controls, with all apps enabled by default. Use telephony call-state callbacks for ringing alerts with permission. Provide Compose setup, QR pairing and permission status. Keep payload transmission disabled until pairing succeeds. Start with synthetic test events. Respect Android background execution limits and disclose any foreground service notification needed for persistent connectivity.

## 4. Windows

Create a WPF tray application with pairing, connection status, test notification and exit controls. Host a local TLS WebSocket endpoint and display native Windows toast notifications. Avoid storing notification bodies. Limit authentication attempts and message sizes.

## 5. Verification

Build both apps and test protocol parsing, wrong credentials, certificate pinning, synthetic event delivery and reconnect behavior. Ask before installing the APK or changing phone or firewall settings. Measure idle CPU, memory and network traffic. Document physical testing separately from compilation.

## 6. Optional cloud phase

After the LAN version works, design a transport adapter for a Cloudflare relay. Preserve end-to-end encryption through the relay, which is untrusted. Use SQLite-backed Durable Objects on the free tier, with no notification history. Obtain permission before deploying. No cloud resources are in scope for the prototype.

## Background connection update

Run the paired link in a connected-device foreground service started from visible UI. Provide a low-priority notification and a pause control. Verify app switching and screen-off behavior on the physical device after approval.
