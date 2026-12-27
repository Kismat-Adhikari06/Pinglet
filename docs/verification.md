# Prototype verification

## Completed

- Installed .NET SDK 10.0.405 in a user-local tools directory without adding Visual Studio or changing PATH.
- Generated the Gradle 8.11.1 Wrapper with a distribution SHA-256 checksum. The project uses Android Gradle Plugin 8.10.1 and Java 17.
- Built the Android debug APK and ran the JVM unit test with the Gradle Wrapper. The build reported an SDK XML version warning and succeeded.
- Built the Windows WPF application and published a self-contained win-x64 distribution.
- Ran the published Windows loopback self-test. It rejected an untrusted certificate and an incorrect pairing token, then delivered a synthetic event over TLS.

## Physical device

With user approval, installed the debug APK on the connected HONOR X6c and launched Pinglet successfully. The Windows app was also started. No permissions were granted or system settings changed automatically.

## Not yet verified

- QR scanning, notification access and call callbacks on the HONOR X6c
- Real LAN mDNS discovery, reconnection across Wi-Fi changes and Windows toast appearance
- Idle battery, CPU, memory and network consumption on physical devices

The Android SDK tooling also installed Build Tools 35 during an early build attempt. The project now explicitly selects the already available Build Tools 36.0.0.

No phone settings were changed and no cloud resources were deployed. Further permission setup and physical pairing tests remain.
