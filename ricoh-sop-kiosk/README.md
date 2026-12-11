# printNext Ricoh Smart Operation Panel (SOP) Kiosk

Android Kiosk WebView app for Ricoh MFPs with a Smart Operation Panel (e.g. **Ricoh IM 2004**, **MP 2004**, **MP C2004**, **IM C2000**).

## 1. Build the APK
Open `ricoh-sop-kiosk/` in **Android Studio** (or build with Gradle):
- **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**
- Output: `app/build/outputs/apk/release/app-release.apk` (or `debug/app-debug.apk`).

## 2. Install on the Ricoh MFP
- **Option A (ADB over network/USB):**
  Enable ADB in Ricoh Service/SP Mode, then run:
  ```bash
  adb connect <RICOH_IP>:5555
  adb install -r app-debug.apk
  ```
- **Option B (USB / Web Image Monitor):**
  Install via Ricoh's Extended Feature / SmartSDK installer.

## 3. Configure in printNext Admin
1. Open **printNext Admin -> Printers -> Register New Printer**.
2. In **MFP Brand / Series / Generation**, select **Ricoh IM / Smart Operation Panel (`RICOH_SOP`)**.
3. Enter the Ricoh IP address and RAW Port `9100`, then save.
4. On the Ricoh panel, launch **printNext Kiosk** and enter your printNext Server URL (e.g. `http://192.168.1.100:8080`) and Printer Code (e.g. `PCT0005`).
   *(Tap the top-left corner 5 times anytime to re-open the setup dialog.)*
