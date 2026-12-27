# Pinglet project requirements

## Architecture

- Deliver a fully functional offline LAN version first. Windows hosts a lightweight WebSocket server and Android connects over Wi-Fi. Use authenticated QR pairing and encrypted communication before sending real notification contents.
- Keep transport interfaces modular so an optional Cloudflare relay can be added later. Do not deploy cloud resources or require internet for local operation.
- Android uses Kotlin and Jetpack Compose. Windows uses C#, WPF and .NET 10 LTS. Future relay uses TypeScript, Cloudflare Workers and SQLite-backed Durable Objects on the free plan only.
- Use command-line SDKs, the checked-in Gradle Wrapper and existing Java 17 and Android SDK. Do not install Android Studio or Visual Studio. Pin compatible dependencies.

## Behavior and privacy

- Forward app notifications by default, with per-app controls to disable forwarding, and forward incoming cellular call alerts to native Windows toasts. Provide a quiet tray application.
- Use event-driven Android notification and call callbacks. Use network-change events and bounded exponential retry with jitter. Avoid polling, aggressive keep-alives and unnecessary background work.
- Use established cryptographic libraries. Treat discovery as untrusted. Protect keys at rest. Never log notification contents, pairing secrets or keys.
- Use synthetic data for initial testing. Do not access personal phone files. Do not retain notification history on a future server.
- Exclude screen mirroring, file transfer, message replies, call answering and unrelated features.

## Authorization

- Ask before installing an APK on the phone, modifying system settings or deploying cloud resources. ADB connectivity alone does not authorize installation.
- Never activate paid Cloudflare services or add payment methods.
- Keep secrets, private keys, local SDK paths and notification captures out of Git. Test builds and document actual verification and limitations.

## Background connection

- Run the user-enabled paired link in a connected-device foreground service with a low-priority notification. Start it from visible UI and provide a pause control.
