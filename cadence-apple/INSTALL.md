# Cadence for Mac & iPhone — Install & AirDrop Update Guide

## AirDrop Updates (Keeps All Your Data)

Because your YouTube Music login (Keychain), settings (`UserDefaults`), and offline downloads (`~/Library/Application Support/CadenceDownloads`) live outside the app bundle, updating Cadence preserves everything automatically.

### MacBook (1-Click Update via AirDrop)
1. AirDrop **`Cadence-Mac-Update.zip`** (`dist/Cadence-Mac-Update.zip`) to your brother's MacBook.
2. Double-click **`Cadence-Mac-Update.zip`** in `~/Downloads` to unzip it.
3. Open the **`Cadence-Mac-Update`** folder and double-click **`Install or Update Cadence.command`**.
   - If macOS says it's from an unidentified developer: right-click **`Install or Update Cadence.command`** → **Open** → **Open**.
4. It automatically quits the old Cadence if running, strips Gatekeeper quarantine, installs the new `/Applications/Cadence.app`, and relaunches it with all his data intact.

### iPhone (In-Place Update via AirDrop + SideStore / AltStore)
1. AirDrop **`Cadence-iOS-Update.ipa`** (`dist/Cadence-iOS-Update.ipa`, or `iPhone/Cadence.ipa` from USB) to your brother's iPhone.
2. Tap **Share → SideStore** (or **AltStore**).
3. Because the bundle ID (`com.cadence.music.apple`) stays the same, SideStore/AltStore updates the existing app **in-place** while keeping his login, settings, and downloaded songs (just like `adb install -r` on Android).

---

## Building New AirDrop Updates Yourself
Run from `cadence-apple/`:
```bash
./package-update.sh
```
This builds both macOS and iOS Release targets and outputs AirDrop-ready packages to `cadence-apple/dist/` (and mirrors them to `/Volumes/ESD-USB/Cadence/` if plugged in).
