# iPhone Hotspot Auto-Join (for Teyes / Android head units)

Keeps your Android car head unit connected to your iPhone's Personal Hotspot.
It runs in the background, turns Wi-Fi on if it's off, watches for your hotspot,
and joins it as soon as it appears. It checks fast for about a minute whenever the
unit wakes up, the screen turns on, or a phone connects over Bluetooth.

## Get the APK (pick one)

**A. GitHub (no software to install)**
1. Create a free GitHub account and a new repository.
2. Upload this whole folder (Add file → Upload files; include the `.github` folder).
3. Open the **Actions** tab → **Build APK** → wait ~3 minutes.
4. Open the finished run and download **iPhoneHotspot-apk** (a zip containing `app-debug.apk`).

**B. Android Studio**
Open this folder in Android Studio → Build → Build APK(s).

## Install on the Teyes
1. Copy `app-debug.apk` to a USB stick and plug it into the head unit.
2. Open it with the unit's file manager. If asked, allow installing from unknown sources.
3. Open **iPhone Hotspot**, allow Location (Android needs it to see Wi-Fi networks).
4. On the iPhone, open Settings → Personal Hotspot so it's broadcasting.
5. Tap **Pick nearby**, choose your iPhone, type the hotspot password, tap **Save & start**.
6. Tap **Keep running in background** and allow it.
7. If your Teyes has an auto-start / app whitelist / "don't kill on sleep" setting, add this app there.

## iPhone side (important)
iPhones stop broadcasting the hotspot after a short while when nothing is connected,
so no Android app can see it. To keep it available:
- Personal Hotspot → turn on **Allow Others to Join** and **Maximize Compatibility**.
- Pair the iPhone with the Teyes over Bluetooth. Then in the **Shortcuts** app add a
  Personal Automation: **Bluetooth → [your Teyes] → Is Connected** → add the
  **Set Personal Hotspot** action set to **On** (search actions for "Hotspot") →
  choose **Run Immediately**. This wakes the hotspot each
  time you start the car, and the app joins within seconds.
- Use a simple iPhone name (Settings → General → About → Name) with no apostrophes or
  emoji; iPhones use a curly apostrophe in "Name’s iPhone" which is easy to mistype.

## USB cable mode (experimental)
Tick **Also use USB cable** in the app, plug the iPhone into the head unit with a data
cable, and turn on Personal Hotspot. The app switches the iPhone into USB-internet mode;
tap **Trust** on the iPhone if asked. When the cable link is up the app uses it, and it
falls back to the Wi-Fi hotspot when it isn't.

This only works if the head unit's Android system includes Apple's USB network driver.
An app can't add one. Tap **Test USB connection** to get a plain yes/no for your unit.
On a CC3, wired CarPlay and USB internet can't share the cable: use wireless CarPlay, or
leave USB mode off.

## Notes
- Location/GPS must be switched on in the head unit's settings. Android hides Wi-Fi
  scan results from apps when it's off.
- The notification shows what the app is doing (waiting, connecting, connected).
  If it's stuck, open the app: the status and any missing settings are shown at the top.
- If the head unit is on another Wi-Fi (e.g. home in the driveway), the app leaves it
  alone unless you tick "Switch to iPhone even when on another Wi-Fi".
- The app intentionally targets Android 9 (API 28) so it's allowed to turn on Wi-Fi and
  choose the network itself on newer Android. That's why it's not a Play Store app.
