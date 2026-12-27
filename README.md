# Kobra X Remote
## Reason
The official App works only if the printer is connected to the cloud.

## Using it
1. On the printer: Settings > Network > LAN Mode (this disconnects the Anycubic cloud).
2. Phone on the same Wi-Fi: enter the printer's IP, tap Connect. Use the camera-light buttons to switch the light on or off. Printer status shows nozzle and hotbed temperatures, fan speed, and the selected spool; an active print also shows remaining time and the estimated total duration.

# Building it
Build: open this folder in Android Studio and press Run, or use PowerShell:
   ```powershell
   .\build-apk.bat
   ```
   This defaults to a debug build; use `.\build-apk.bat release` for release. Install on a connected device with `.\build-apk.bat install` (debug) or `.\build-apk.bat install release`. The script sets Java for the build, and copies `android\local.properties` to the project root if needed. APKs are written under `app\build\outputs\apk`. Release builds use the debug signing key for sideloading only; configure a private release key before distributing through an app store. Or push it to a GitHub repo and download the APK from the Actions tab.

Unofficial; based on community protocol notes (github.com/Nino6689/anycubic-lan). Not tested on a printer.

# WARNING!
This is done 100% by AI. I did not check any line of code!
