# Pinglet

Pinglet is a lightweight Android-to-Windows notification forwarder. The first prototype connects directly over Wi-Fi using a QR-pinned TLS WebSocket. It works on a LAN without internet access after building and installing the apps. App notifications are forwarded by default and can be disabled per app.

## Components

- `android/` Kotlin and Compose app, notification listener and cellular call callbacks
- `windows/Pinglet/` WPF tray app, local server and native toast notifications
- `protocol/` wire format and pairing details
- `relay/` reserved for optional future cloud transport
- `docs/` implementation plan and verification notes

## Build

Use Java 17, Android SDK platform 36 and build tools 36.0.0, plus the .NET 10 SDK. Set `ANDROID_HOME` to your SDK directory in the current shell.

```powershell
Set-Location android
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
Set-Location ..
dotnet build windows/Pinglet/Pinglet.csproj -c Release
dotnet windows/Pinglet/bin/Release/net10.0-windows10.0.19041.0/Pinglet.dll --self-test
```

The APK is under `android/app/build/outputs/apk/debug/`. Windows output is under `windows/Pinglet/bin/Release/net10.0-windows10.0.19041.0/`. The framework-dependent Windows build needs the .NET Desktop and ASP.NET Core runtimes or the SDK.

## Pairing

Run Pinglet on Windows, select the PC's Wi-Fi IPv4 address and show the QR code. On Android, scan it in Pinglet and grant notification access and phone permission if you want call alerts. Select the apps to forward. Use **Send test** for a synthetic notification.

Both devices must be able to reach TCP port 47831 on the LAN. Windows firewall or Wi-Fi client isolation may block connections. Pinglet does not change firewall settings. When a connection fails, Android briefly searches for the paired PC using mDNS. The certificate pin authenticates the discovered endpoint. If discovery is blocked, scan a new QR code after the PC address changes. Keep the QR private and rotate the pairing secret if it is exposed.

The self-contained Windows build is produced with `dotnet publish windows/Pinglet/Pinglet.csproj -c Release -r win-x64 --self-contained true -o windows/publish/win-x64`.

## Privacy and limits

The initial version drops events while disconnected and has no server history. Notification content stays in memory and is sent over pinned TLS only after pairing. The Windows toast system may retain displayed notifications in its notification center. Android background restrictions and OEM power management may interrupt connectivity. Physical device testing requires user approval before APK installation or settings changes.

See [the protocol](protocol/README.md), [the plan](docs/implementation-plan.md) and [project requirements](AGENTS.md).

The paired Android connection runs in a foreground service with a low-priority notification. Use **Pause background link** in Pinglet to stop it. Android power management can still suspend networking during deep sleep.
