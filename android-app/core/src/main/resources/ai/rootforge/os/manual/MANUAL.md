<p align="center">
  <img src="images/manual/header.png" alt="RootForge OS how-to manual — emblem with a neon cyan-to-magenta ring" width="720">
</p>

# RootForge OS how-to manual

This is the full how-to for RootForge OS. It is written in everyday language. When a technical term is needed, it is explained in one short line the first time it appears.

The same text is bundled inside the Android app and the desktop client: open the drawer and tap **Help**, or open **Settings** and tap **Open the manual**. Everyday-words definitions are in [Glossary](#glossary) and in the in-app **Glossary** screen (from Help and Links). A live copy also lives on GitHub: <https://github.com/Victorious93/rootforge-os/blob/main/docs/MANUAL.md>

::: warning Honest status
The code and tests exist. **None of this has been run end to end on a real phone, a real computer-and-phone pair, or a booted live disc.** Treat every flash, unlock and write as something that can brick a phone. Keep a known-good backup image before you write anything.
:::

**Contents**

1. [What RootForge OS is, and its place in the fleet](#what-rootforge-os-is-and-its-place-in-the-fleet)
2. [Install and first-run setup](#install-and-first-run-setup)
3. [Every feature, step by step](#every-feature-step-by-step)
4. [Every permission, and why](#every-permission-and-why)
5. [Fleet integration](#fleet-integration)
6. [Troubleshooting and FAQ](#troubleshooting-and-faq)
7. [Privacy and data handling](#privacy-and-data-handling)
8. [Glossary](#glossary)

---

## What RootForge OS is, and its place in the fleet

RootForge OS is a toolbox for people who work on Android phones that they own and are allowed to change. It helps you:

- talk to a second phone over a USB cable
- flash images (write a file onto a named storage area of the phone)
- build small add-on packages called **root modules**
- look up community rooting notes offline

**Rooting** means getting administrator-level access to the phone's system. A **root manager** (Magisk, KernelSU, APatch, or Kitsune) is the app that keeps that access after you reboot.

RootForge is **not** one unlock button for every brand. If it cannot tell which phone it is talking to, it stops.

### The four ways you can use it

| Way | What you get |
|---|---|
| **Host-phone app** | An Android app on one phone (the *host*) that controls a second phone (the *target*) over USB |
| **Desktop app** | The same screens on a Linux or Windows computer, talking through that computer's `adb` and `fastboot` programs |
| **Command-line tool** | The `rootforge` program, from a git checkout on Linux or Termux |
| **Docker toolkit** | The command-line tool plus `adb`/`fastboot` in a container |

A Debian live disc (an ISO) is in the repository but has **not** been built or booted here, and no prebuilt disc is published.

### Words used in this manual

| Term | Meaning |
|---|---|
| **Host** | The phone or computer that is running RootForge |
| **Target** | The phone you are working on, plugged into the host |
| **ADB** | Android Debug Bridge — the usual way a computer talks to a running Android phone |
| **Fastboot** | The phone's bootloader mode, used to write partitions and unlock the bootloader |
| **Bootloader** | The small program that starts the phone before Android |
| **Partition** | A named slice of the phone's storage, such as `boot` or `recovery` |
| **EDL** | Emergency Download, a low-level Qualcomm recovery mode (USB id 9008) |
| **Sideload** | Sending a zip to a phone that is already in recovery's "apply update from ADB" mode |
| **USB Host / OTG** | Lets a phone act as the computer end of a USB cable |
| **Typed confirmation** | You must type an exact phrase (for example `FLASH boot`) before a write happens |
| **Sidecar manifest** | A small `something.manifest.json` file next to an image that says which phone it is for |
| **SHA-256** | A fingerprint of a file's bytes. If it does not match, the file is not the one you thought |
| **Messenger bridge** | Android's simple message pipe between two apps on the same phone |
| **Node id** | This install's identity, `rf-` plus 32 hex characters, generated once |

A fuller list of Android-root terms, in the same everyday words as the in-app **Glossary** screen, is in [Glossary](#glossary).

### Fleet role: EXTERNAL_NODE

RootForge belongs to the Victorious set of Android tools. The controller app is **droidcommand-AI** (DCA, <https://github.com/Victorious93/droidcommand-AI>).

DCA sorts known apps into classes. RootForge is an **`EXTERNAL_NODE`**: an independent product that DCA *may* talk to, not a companion that dies if DCA is missing.

What that means for you:

- **RootForge works without DCA.** Never pairing, or uninstalling DCA, turns off no RootForge feature.
- **They talk over a Messenger bridge.** On the phone, DCA binds to RootForge's service (`ai.rootforge.os.action.BRIDGE`) and sends one JSON line per request. RootForge answers with one JSON line.
- **JSON protocol major 1.** Every request includes `protocol_major: 1`. A different number is rejected, not guessed.
- **Pairing is package + certificate.** RootForge trusts a controller by its Android **package name** plus the **SHA-256 of its signing certificate**. That identity comes from Android, never from a field the caller writes into the JSON. If the controller is rebuilt with a new signing key, it must be paired again.
- **Remote control is off by default.** Settings → External control → **Allow external controllers** starts **off**.

A live pairing of DCA and RootForge on one phone has **not** been run. DCA's current code has an SSH transport for RootForge, not yet an Android Messenger client. The steps below are what the RootForge side implements and unit-tests.

---

## Install and first-run setup

### What you need

- A **host** phone with USB Host hardware and Android 8.0 or newer, **or** a Linux/Windows computer with `adb` and `fastboot` installed
- A **target** phone you are allowed to change
- A USB-C **data** cable (charge-only cables show nothing). If the host does not switch into USB-host mode, put a USB-C OTG adapter on the **host** end

The published app is a **debug** build. Package name: `ai.rootforge.os.debug`. Version name: `0.1.0-debug`. There is no release-signed APK yet.

### Install the Android app

1. Download the v0.2.0 debug APK from <https://github.com/Victorious93/rootforge-os/releases/tag/v0.2.0>
2. Check the file: `sha256sum rootforge-os-android-debug.apk` should be `faf743faba1b14aa5288f69883a0a1e2c284e43a77d7b32575ea3aaed8045e2f`
3. On a computer with USB debugging on the host phone:

```bash
adb install -r rootforge-os-android-debug.apk
```

Or copy the APK onto the host phone, open it, and allow "install unknown apps" when Android asks. That on-phone install path has not been tested for this project.

### One-time uninstall if you already have v0.2.0

v0.2.0 was signed with a per-machine debug key. Later builds use one fixed committed debug key. Android will **refuse** to update over a different signature.

Uninstall **once**:

```bash
adb uninstall ai.rootforge.os.debug
```

Or uninstall from the phone's app settings. **This deletes the app's data** (paired controllers, imported files, settings). After that, newer debug builds update in place with `adb install -r`.

### First run on the host phone

There is no setup wizard. The first screen is **Dashboard**.

1. Grant **notifications** if Android 13+ asks. That is only so RootForge can tell you a controller is waiting, or that a remote command needs approval.
2. Plug the **target** into the host with a data cable.
3. On the **target**, turn on USB debugging (Settings → Developer options) and set USB mode to File transfer. Or reboot the target to the bootloader for fastboot work.
4. On the **host**, tap **Grant USB access** if asked, then **Connect**.
5. The first time ADB is used, the **target** shows an RSA key dialog. Accept it. Settings shows the fingerprint that dialog displays.

Defaults on first launch:

- Connect automatically: **on**
- Allow external controllers: **off**
- Terminal app: `com.termux` (Termux). Clear the field to turn the hand-off off.

### Pairing with the controller (droidcommand-AI)

Do this only if you want DCA (or another controller) to send commands. You can skip it forever.

1. Open RootForge → **Settings** → **External control**.
2. Copy the **Node id** (`rf-` plus 32 hex characters).
3. In the controller, bind `ai.rootforge.os.action.BRIDGE` on package `ai.rootforge.os.debug` (debug build) and send `capabilities.get` (protocol 1.1) or `rootforge.capabilities.get` (legacy) with that node id. The first reply is `not_paired`, `external_control_disabled` (1.1), or `bridge_disabled` (legacy). That is expected. The caller now appears under **Waiting for approval**.
4. Turn **Allow external controllers** **on**.
5. Tap **Pair** on that package and certificate.

Reads then run. Commands that change the target still ask you on this phone. Writes still need the same typed phrase as the on-screen buttons.

If the controller is re-signed, it appears as pending again with a "different signing certificate" note. Pair replaces the old certificate. **Revoke** forgets the package.

### Desktop, command line, Docker

**Desktop.** No prebuilt package is published. Build with Gradle (`:desktop:run`, or package a `.deb` / AppImage / `.exe`). The computer needs `adb` and `fastboot` on its PATH. On Linux, your user should be in `plugdev` and have udev rules for Android USB. On Windows you must install the Google USB driver yourself (and a Qualcomm 9008 driver for EDL). Desktop does not launch a terminal app and does not use Shizuku.

**Command line** from a git clone (Linux or Termux):

```bash
git clone https://github.com/Victorious93/rootforge-os.git
cd rootforge-os
export PYTHONPATH="$PWD/config/includes.chroot/usr/local/lib"
python3 -m rootforge.core.cli doctor
```

**Docker.** Build the image locally (`docker build -f docker/Dockerfile`). USB passthrough and a local API token are documented in `docker/README.md`. Not verified against a phone.

---

## Every feature, step by step

Open the menu (☰) to move between screens. A log panel sits at the bottom of most screens. Dangerous actions always show a dialog; if it asks you to type a phrase, type it **exactly**.

Screenshots below are Paparazzi renders with sample data. **They are not captures from a real phone.**

### Dashboard

![Dashboard](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_dashboard.png)

The home screen. You see attached USB devices, the connected target, a short device info card, reboot shortcuts, your imported file library, **Builds for this device**, and (Android only) **Desktop mode**. For every plugged-in phone at once, use **Devices**.

**Connect a target**

1. Plug the cable in. If the list is empty, tap **Refresh**.
2. If the row says it needs permission, tap **Grant USB access** and accept Android's prompt.
3. Tap **Connect**.
4. Use **Disconnect** when you are done.

**Import a file into the library**

1. Tap **Import file**.
2. Pick an image, zip or APK. RootForge copies it into its own library (it does not keep a live link to the original).
3. Delete a library file from the same card when you no longer want it.

**Builds for this device** (Custom RR catalog)

This card lists community ROMs, recoveries and root solutions whose catalog name matches the connected phone. It never decides whether a flash is allowed (`DeviceMatchGate` does not read it).

1. Tap **Download** to fetch the catalog over https (one of two tap-only Internet uses; the other is Custom Recovery lookup/download). Or tap **Import file** and pick a `catalog.json` / `freshness.json` you already have.
2. Open a download or forum link in the system browser if you want the file. **ROMs and root solutions stay links.** RootForge does not download the ROM itself.
3. On a matching **TWRP** or **PitchBlack** recovery row, tap **Install with Custom Recovery**. That opens the **Custom Recovery** screen already aimed at that project. Official files are looked up from the **probed** phone, not from the catalog row. Downloads still have to pass the installer https host allow-list. Dry-run stays on. A write still needs typed `FLASH RECOVERY`. OrangeFox, SHRP and RedWolf stay links.
4. **Remove** forgets the stored catalog. The last good copy is kept if a new download does not parse.

**Desktop mode** (VictorSuite or any Termux build, Android only)

See [Desktop mode via Termux](#desktop-mode-via-termux) below. The Linux/Windows desktop client hides this card.

### Devices

![Devices](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_devices.png)

Lists **every** phone plugged into this host at the same time (ADB, fastboot, and Qualcomm EDL 9008). Plug-in is picked up from USB attach and from a short poll of the ADB/fastboot device lists (on a computer) or the USB device list (on the Android app). On a PC the same screen talks to host `adb` and `fastboot` (`adb -s` / `fastboot -s`). A wide window (about 840 dp and up) shows two phone cards side by side; a phone-sized window stays one column.

Each card is a read-only identity, a **Root plan**, and a brand **Root wizard** for that exact phone:

1. Brand, model, codename (`ro.product.device`), SoC/platform, Android version, security patch, bootloader lock, current root manager, A/B slot, USB mode.
2. In fastboot the same fields come from `getvar` (`product`, `unlocked`, `current-slot`, and the rest the bootloader reports). USB manufacturer/model fill in if getvar omitted the brand.
3. Serial numbers are shown as `••••` plus the last four characters, in the app and in the command log.
4. The Root plan recommends **unlock bootloader → custom recovery → root manager**. Matching Custom RR ROM/recovery/root rows for that codename are listed. A matching TWRP or PitchBlack row can open **Custom Recovery** already aimed at that project. ROMs stay links.
5. The Root wizard is a step list from the identity (the **device-identity** table in `:core` `BrandCatalog`): **Google Pixel**, **Samsung**, **Xiaomi / Redmi / POCO**, **OnePlus**, **Motorola**, **Sony**, **HTC**, **Fairphone**, **Nothing / CMF**, **Oppo**, **realme**, **vivo / iQOO**, **HMD / Nokia**, **Lenovo**, **ASUS**, **LG**, **Huawei / Honor**, **TECNO / Infinix / itel**, or a **generic fastboot** path. Each wizard has a small step diagram. Every step is plain language and says what will be erased. Writes still open the existing Fastboot / Custom Recovery / Root screens: dry-run first, typed confirm, never auto-reboot.
6. The Root plan also shows that brand's official **bootloader unlock portal** when one exists (Motorola, Sony Open Devices, Xiaomi Mi Unlock, HTCdev, OnePlus, Fairphone). Pixel has no token page (OEM unlocking, then typed `UNLOCK`). Nothing, Oppo, realme, HMD / Nokia, Lenovo, TECNO / Infinix / itel, TCL and SHIFT have no token webpage (in-phone Deep Testing or OEM unlocking only). Samsung, ASUS, LG, Huawei, vivo / iQOO, Meizu and ZTE / nubia no longer offer official unlocking — the card says so and does not invent a site. A small diagram sits above the portal copy.
7. **Read unlock data** is a plain-words step (for Motorola: `fastboot oem get_unlock_data`). Dry-run first; a later Unlock still needs typed `UNLOCK`. Copy the lines yourself if a maker asks. **RootForge never sends serial, IMEI or unlock data to any site.** Official pages open in the system browser only.
8. **Samsung:** Download Mode and Odin are explained only. RootForge does not speak Odin and will not flash a tar. Read the Knox warning before any unlock — a tripped Knox flag does not reset. If the phone is actually in fastboot, Unlock is the existing typed-`UNLOCK` path (still a wipe, still trips Knox).
9. **Xiaomi:** the Mi Unlock wait (often 7 to 30 days) is on Xiaomi's side. RootForge cannot skip it. The official page is Xiaomi's Mi Unlock site.
10. **Motorola:** read `oem get_unlock_data` on Fastboot, then open Motorola's official unlock portal in the browser. RootForge does not fetch that code.
11. Buttons open the existing ADB, Fastboot, **MSM / EDL**, Root / Patching, Modules or Custom Recovery screens **for that serial**. Official https pages open in the browser.
12. **ESP32 and Raspberry Pi helpers** are owner unlock/flash only. A Pi is the same Linux host `adb`/`fastboot` path as the desktop app. An ESP32 may be a USB-serial bridge. RootForge does **not** bypass a screen lock or Factory Reset Protection. Official pages: **Links → ESP32 & Pi helpers**. Full notes: [docs/BOARD_HELPERS.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/BOARD_HELPERS.md).

**EDL is identify only.** Qualcomm `05c6:9008` is recognised so you can see the chip. Devices never starts a Firehose write. When a phone is in EDL, the card opens the **MSM / EDL** guide: what MSM Download Tool is, what an EDL restore does, and official https firmware/support links for that brand. RootForge **never ships** the MSM tool or any firmware, and the guide **never writes**.

Safety stays the same in the usual ways: dry-run stays the default where it already was, typed confirm still gates writes, a recovery write still backs up first, and nothing reboots by itself. Each serial still has its own lock, so identify can run on every phone at once. Connecting a different phone is refused while a write, shell, reboot, or other non-identify action is confirming or running, so that action stays on the phone it started on. If that phone is unplugged while the dialog is open, the action is cancelled.

1. Open **Devices**.
2. Plug the phones in. Grant USB access if a row asks. On a PC, unlock the phone and allow this computer if adb says unauthorized. A Linux row that used to vanish (`no permissions`, missing udev rules) now stays on Devices until you can talk to it.
3. Tap **Identify attached** if a card is still empty.

**Why isn't my phone showing up?** Devices has this button, and the checklist opens by itself while no phone is listed. It walks through nine steps in order: cable and USB port, USB mode on the phone, Developer options and USB debugging, the "Allow USB debugging?" prompt, Windows drivers (official Google and phone-maker driver pages), Linux permissions (udev rules and the plugdev group), restarting the adb server (computer only), fastboot mode, and RootForge's own USB permission (phone app only). It uses what the scan already saw to mark one step **Likely cause**: nothing seen points at the cable; on the phone app, a phone without USB permission points at that permission, and an unrecognised USB device at the USB mode; on a computer, `unauthorized` points at the prompt, `no permissions` at Linux permissions, `offline` at the adb server, and a phone-like USB device that adb does not list at USB debugging. Steps that do not apply are marked **Not needed here**. **Scan again** re-runs the scan. The checklist only reads; it changes nothing on the phone.
4. Read the Root plan and the Root wizard. Open the tool you need for that phone. Do not skip the erase line or the typed phrase.

### Support table

Drawer → **Support table** (Android app and desktop client). It shows what RootForge can do for each maker and, once the build catalog is loaded, for each phone model. It is read-only: nothing is fetched or written.

- **Makers** lists every maker in RootForge's brand table with its unlock route (**Unlock site**, **Fastboot unlock** or **No official unlock**), whether a brand Root wizard, fastboot flashing and the MSM / EDL guide apply, and buttons for the official unlock site and firmware page where they exist. A maker whose phone is attached is marked **Attached** and listed first.
- **Models in the build catalog** appears after you load the catalog on the Dashboard (Download or Import file). Each model (brand, model, codename) shows how many ROMs, recoveries and root builds the catalog lists for it, which recoveries they are, and the maker's unlock route.
- Search matches maker, model or codename. Up to 60 models are shown at once.
- A row says what is possible, not that RootForge was tested on that model.

- **Can this phone be unlocked and rooted in 2026?** At the top of the Support table you can pick a maker (and optionally a model, Android version, where it was sold and who sold it). The same check appears on each identified phone on Devices, before its Root plan, and on the Root screen before the root steps. The answer is **Yes, officially**, **Yes, but…**, **Not officially** or **Unknown**, with how sure it is, what it needs, what you can lose, the official unlock page, the source and the last-checked date. For **Not officially** only the verdict and the reason are shown.

**Wireless debugging (Devices)**

Devices has a **Wireless debugging** card for target phones on Android 11 and newer. On the target phone, open Developer options → Wireless debugging → **Pair device with pairing code**. Type the IP address and port it shows and the six-digit code, then tap **Pair**. The code is never written to the log and is cleared after each try. Then type the address shown on the Wireless debugging screen itself (a different port) and tap **Connect**. Both phones must be on the same Wi-Fi network. Instead of typing either address, tap **Find phones**: RootForge looks for Wireless debugging on the network for a few seconds and lists what it finds, and **Use** fills in the address. The pairing address shows up only while the phone's pairing screen is open. The desktop client finds phones with `adb mdns services`, which needs a recent adb.

On the desktop client the card runs the computer's own `adb pair` and `adb connect`, and the phone then appears in Devices like a USB one. The phone app does the same itself, with no adb: it pairs with the same encrypted exchange Android uses, then connects over TLS with its own debugging key, and the connected phone shows in Devices as **Wi-Fi** and its address. Pairing from the phone app needs Android 12 or newer on the phone running RootForge; connecting works on any phone RootForge supports. If Connect says the phone refused the encrypted connection, pair again, for example after the host was removed from the paired devices list on the Wireless debugging screen.

### Ask

Type a short question such as "adb devices shows nothing" or "how do I unlock the bootloader?".

Ask is **keyword matching**, not an AI. It works offline, sends nothing, and cannot see the connected phone. If nothing matches, it says so instead of guessing.

1. Open **Ask**.
2. Type a question or tap an example.
3. Read the curated answer. Tap a Root Guide hit to jump to that page.

### Root Guide

Offline rooting notes (bootloader unlock, Magisk / KernelSU / APatch, device pages, FAQ). Most pages are adapted from Awesome Android Root (MIT). They are community reference. RootForge has **not** checked them on hardware.

1. Open **Root Guide**.
2. Search, or open a section.
3. Follow internal links inside the guide. https links open in the browser.
4. Nothing here talks to the phone.

### Flash Tools

![Flash Tools](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_flashTools.png)

A hub. The buttons call the **same** code as the dedicated ADB / Fastboot screens. There is no second USB stack.

| Pane | What to do |
|---|---|
| **Guide** | Read the cable, OTG, USB debugging, bootloader key-combo and first-RSA notes |
| **Scan** | Refresh USB devices; grant permission; connect |
| **ADB** | Device check, shell, packages, push/pull, file browser, APK backup, phone health, screen info, screenshot, screen recording, logcat |
| **Fastboot** | Partition info, unlock (`UNLOCK`), flash a library image (`FLASH <partition>`), reboot |
| **Inspect** | See file kind, size, SHA-256 and sidecar claim. Type an expected hash to verify. Does not talk to the phone |
| **Log** | The same saved command log as the bottom panel |

**Flash a partition from Flash Tools (or Fastboot)**

1. Import the image into the library.
2. Put a sidecar next to it named `<image>.manifest.json` (or `<stem>.manifest.json`) that names the product or codename, the slot if it matters, and either the build fingerprint or a declared product/slot match. If the sidecar includes `sha256`, the file must match.
3. Connect the target in **fastboot**.
4. Choose the partition and the library file. Read the printed plan.
5. Type `FLASH <partition>` exactly (for example `FLASH boot`) and tap **Proceed**.
6. RootForge re-reads the phone (lock state, slot, serial) and runs the sidecar check again. A mismatch aborts. Nothing is written if any check fails.

There is **no setting** that turns the sidecar check or the typed phrase off.

::: danger A flash without a sidecar is refused
The log says `Refused: …`. Unknown is treated as unsafe.
:::

**Live mirror (desktop client only, Flash Tools → ADB)**

The desktop client has a **Live mirror** card. **Open mirror window** starts [scrcpy](https://github.com/Genymobile/scrcpy) for the connected target, with `--serial <target> --max-size 1280` and the same `adb` RootForge uses, so you can see and control the phone in a window. scrcpy is a separate program you install yourself (for example `sudo apt install scrcpy`, Homebrew, or the Windows release); RootForge ships none of it and says how to get it when it is missing. Close the window to stop. The Android app does not mirror another phone yet.
**Record the target's screen (Flash Tools → ADB → Screen)**

Type a length from 1 to 180 seconds and tap **Record screen**. The target runs `screenrecord --time-limit <seconds> /sdcard/Download/rf-screenrecord.mp4`, RootForge pulls the MP4 into the library as `rf-screenrecord-<time>.mp4`, then deletes the copy on the target. There is no sound (`screenrecord` captures the display only). The USB connection is busy until the recording ends. Live mirroring is not built in yet.

### ADB

![ADB](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_adb.png)

Needs the target in Android with USB debugging on, or in recovery sideload mode.

**Run a shell command**

1. Connect in ADB.
2. Type a command, or tap a quick chip, then **Run**.
3. Output appears in the log.

**Open a full terminal** (Android only)

1. Settings → Terminal app should name a package (`com.termux` by default).
2. On the ADB screen tap **Open full terminal**.
3. RootForge only launches that app. It passes no command, serial or file.

**Install an APK**

1. Import the APK.
2. Tap **Install APK** and pick it.
3. If the library also holds that app's split files from **Back up an app** (`<package>-split_….apk`), pick the base `<package>.apk`: RootForge installs the base and every split together.

**Push or pull a file**

1. **Push:** pick a library file and a path on the target.
2. **Pull:** type the remote path and a name to save as.

**Check the phone's health**

**Remote keys** presses buttons on the connected phone (Home, Back, Recent apps, Wake, Screen off, Power, volume, Mute, Enter, Delete) with `input keyevent`. Below them, type text and tap **Type it** to type it into whatever field has focus on the phone, such as a long Wi-Fi password. The text is hidden while you type it (**Show text** reveals it) and is not written to RootForge's log. Android's `input text` types plain ASCII only, so accents, emoji, line breaks, `%` and `'` are refused, and at most 500 characters go at a time.

On the ADB screen, **App manager** looks at one app on the connected phone. Type its package name, or tap **List user apps**, search and tap **Use** next to it, and tap **Show details** to see its version, target SDK, install and update dates, who installed it, whether it is disabled or stopped, and its permissions, read from `dumpsys package` for the phone's main user. **Open** starts the app. **Force stop** stops it until it is opened again. **Grant** and **Revoke** change one runtime permission (camera, location, notifications and the like) after you confirm; you can change it back the same way or in the phone's app settings. Permissions granted at install time cannot be changed here. **Clear data** runs `pm clear`, which deletes the app's files, accounts and settings for good while keeping it installed, so it asks you to type `CLEAR DATA` first.

**Running processes** → **Show processes** reads the phone's process list with `ps` and shows the 30 using the most memory, with their CPU use where the phone reports it. A process that belongs to an app has a **Stop** button, which force-stops that app until it is opened again; system processes have none. It only reads otherwise.

**Phone properties** → **Read properties** reads the phone's system properties with `getprop` (model, Android version, security patch, boot and bootloader state, SELinux, radio and the rest), sorted into plain groups. Type in the search box to keep only those whose name or value contains every word you type. Serial number, IMEI, MEID and ICCID values are shown as their last four characters only. It only reads.

On the ADB screen, **Phone health** → **Check** reads the battery (level, charging, power source, Android's health code, temperature, voltage, type and, where the phone shows it without root, charge cycles) and the free space on `/data` and shared storage. It warns when the battery is hot (45 °C or more), below 30% and not charging, reported as other than Good, or when internal storage is 90% full. A low or hot battery is a reason to wait before flashing. It only reads.

**Network check-up** → **Check network** shows the phone's IP addresses (link-local ones left out), its Wi-Fi network name, signal in dBm with a plain rating, link speed, band and Wi-Fi standard, and then tests the connection from the phone itself: three pings to 1.1.1.1, which need no name lookup, and one to dns.google, which does. It warns when the phone gets no reply, when the internet answers but names do not resolve (a DNS problem, often a Private DNS setting), and when the Wi-Fi signal is weak enough for Wireless debugging to drop. The router's hardware address is not shown. It changes nothing on the phone.

**Storage by app** → **Show storage** reads `dumpsys diskstats` on the connected phone: free space on internal storage, how much photos, videos, audio, downloads and the system take, the total of all app caches, and the 25 apps using the most space, each split into app, data and cache. Android measures the per-app sizes in a background job about once a day, so they can be up to a day old, and a freshly set-up phone may not have them yet. It only reads; nothing is deleted.

**Display tweaks** → **Read display settings** shows the connected phone's screen size and density (and the phone's own values when they were changed), animation speed and whether the screen stays on while charging. **Animations** sets all three of Android's animation scales at once: **Off**, 0.5x, 1x (Android's default) or 1.5x. **Density** takes a dpi between 160 and 640 (a bigger number makes text and buttons smaller); **Reset density** and **Reset screen size** put back the phone's own values. **Keep the screen on while charging** is the same switch as Developer options' Stay awake. These use Android's own `wm` and `settings` commands, take effect at once and stay after a restart; each can be undone from the same card.

**Crash reports** → **Find crashes** reads Android's crash log buffer on the connected phone (`logcat -b crash`, the last 3,000 lines) and lists each app that crashed, how many times, when it last crashed (the phone's own clock) and the error it hit: the exception line for an app crash, or the signal (such as SIGSEGV) for a native crash. **Show stack** opens the first five stack lines of the latest crash. Android clears this buffer when the phone restarts, so an empty list means no crash since the last restart, not that nothing ever crashed. It only reads.

**Permission audit** → **Check permissions** goes through every app you installed on the connected phone (apps that came with the phone are left out) and lists which ones Android has granted camera, microphone, location, contacts, text messages, call log, phone, calendar, body sensors, physical activity, photos and files, and nearby devices. Apps that hold the camera, microphone and location together, and apps allowed location all the time, are named first. It reads `pm list packages -3` and the granted permissions in `dumpsys package` for each app, so it can take a minute on a phone with many apps. It only reads; to take a permission back, use **Revoke** in App manager.

**Export app list** saves every package on the connected phone to a CSV file in the library (`rf-apps-<date>-<time>.csv`, UTC), one row per app: package name, whether you installed it, whether it is disabled, version code, the app that installed it (such as `com.android.vending` for Google Play), its user id and APK path. Apps you installed come first. Open it in any spreadsheet, or keep it to compare two phones or the same phone before and after an update. A value that starts with `=`, `+`, `-` or `@` is written as text so a spreadsheet does not run it as a formula. It only reads the phone.

**Play Integrity check-up.** The ADB screen (under Phone health) and the Root screen (under the 2026 unlock check) have a **Play Integrity check-up** card. **Check connected phone** reads the phone over ADB; in the phone app, **Check this phone** reads the phone RootForge runs on. It only reads `getprop`, `getenforce` and `pm list packages`. It shows an estimate for each of the three Play Integrity levels (Basic, Device, Strong) and every sign it read: bootloader lock, verified boot state, SELinux mode, build signature, debug build, Android version, security patch age, whether a root app is installed and whether Google Play Services is installed, each with a plain explanation. Every result is an estimate from signs on the phone, not a live answer from Google's Play Integrity server, which needs a Play Console project and key. It suggests no way to change or hide these signs. On the phone itself, Android hides most other apps from RootForge, so a short app list is shown as Unknown rather than as missing.

**Port forwarding (desktop client)**

On the desktop client, the ADB screen has **Port forwarding**. Type a port for this computer and one for the phone, then:

- **Computer to phone** (`adb forward`): opening that port on this computer reaches the phone's port. The phone's side can also be `localabstract:<name>`, for example `localabstract:chrome_devtools_remote` to inspect Chrome on the phone.
- **Phone to computer** (`adb reverse`): opening the phone's port reaches this computer, for example a dev server running on the PC.

**List** shows the forwards for the connected phone, and **Remove** takes one off. They last until you remove them, unplug the phone or restart adb. The phone app cannot forward ports yet.

**Browse the target's files**

1. In **Browse files**, type a folder (it starts at `/sdcard`) and tap **Open**.
2. Tap **Open** on a folder to go into it, or **Up** to go back.
3. Tap **Pull** on a file to copy it into the library. Browsing only reads; nothing on the target changes. Folders that Android keeps private to other apps show as empty without root.

**Back up an app's APK**

1. In **Back up an app**, tap **List user apps**, search, and tap **Use** next to the app (or type its package name).
2. Tap **Back up APK**.
3. RootForge runs `pm path` and pulls each APK into the library: `<package>.apk`, plus one file per split for apps that ship in parts. Keep split files together, because installing the app again needs all of them. App data and settings are not included, and nothing changes on the target.

To back up every user app at once, tap **List user apps**, then **Back up all N user apps**. RootForge backs them up one at a time and says at the end how many were saved and which, if any, were not. Large apps take space in the library.

**Sideload a zip**

**Sideload** means sending an update zip to a phone that is already in recovery's apply-from-ADB mode.

1. On the target, reboot to recovery and start "Apply update from ADB" (or use **Reboot → sideload** from this screen if the target supports it).
2. Import the zip.
3. Tap **Sideload** and pick it.
4. RootForge seeks the file as recovery asks for blocks (recovery reads the end of the zip first). `FAILFAIL` is a failure. There is no typed phrase for sideload.

**Logcat**

Tap **Start** to stream the target's log. Other USB actions are blocked until you **Stop**. Logcat holds the cable.

**Reboot**

Pick system, bootloader, recovery, sideload, fastboot or EDL. This only asks the phone to reboot. It does not write an image.

### Debloat

Drawer → **Debloat** (Android app and desktop client, USB target in ADB mode). It removes, disables or restores preinstalled apps on the **target** phone, for user 0 only.

- **Scan apps** reads `pm list packages -u`, `pm list packages` and `pm list packages -d` and shows the apps on this phone that are on RootForge's own list (written for this project; nothing is copied from other debloat lists).
- Each row has a level: **Recommended** (nothing else depends on it), **Advanced** (you lose a feature you may use), **Expert** (can break other apps or sign-in; shown only with **Show expert rows**) and **Unsafe** (shown so you know why, never removed). A short list of system packages (System UI, Settings, Phone, Play services, WebView and others) is never removed or disabled, whatever the list says.
- **Remove** runs `pm uninstall -k --user 0 <package>`. **Disable** runs `pm disable-user --user 0 <package>`. **Restore** runs `cmd package install-existing --user 0 <package>` then `pm enable --user 0 <package>`. The APK stays on the phone in every case, so Restore or a factory reset brings an app back.
- **Dry run** is on by default and only logs the commands. A live Remove or Disable asks you to type `REMOVE APPS`. Restore needs no phrase. If any picked app fails a check, nothing runs.
- Packages are only ever taken from the list, never typed, so nothing from the screen is pasted into a shell command.

### Fastboot

![Fastboot](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_fastboot.png)

Needs the target in the bootloader.

| Action | How | Typed phrase |
|---|---|---|
| Read variables | **Read all** or **Get** a name | none |
| Flash a partition | pick partition + library file | `FLASH <partition>` |
| Boot once | pick an image — loads it for this boot only, does not write it | none |
| Unlock bootloader | **Unlock** — factory reset, may trip Knox / Widevine / banking apps | `UNLOCK` |
| Lock bootloader | **Lock** | `LOCK` |
| Switch slot | A or B on A/B phones | `SLOT a` or `SLOT b` |
| Erase a partition | **Erase** | `ERASE <partition>` |
| Reboot | system, bootloader, recovery, fastbootd | none |

**Boot once** is the safer way to try a patched boot image: if it does not boot, a reboot returns to what was already written.

Unlock also shows a large warning. A USB device appearing is never treated as permission to write.

### MSM / EDL

![MSM / EDL](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_edl.png)

**EDL** is Qualcomm's emergency download mode (USB `05c6:9008`). The top of this screen is a plain-language **MSM / EDL guide** with a small step diagram.

**MSM Download Tool** is a Windows program some makers (especially OnePlus, Oppo and realme) used to restore a Qualcomm phone that will not boot. An **EDL restore** is that OEM program talking to 9008 until factory firmware is written. RootForge does **not** run that restore.

1. Put the target in EDL (`adb reboot edl` on some phones, or that model's test points / key combo). Devices lists it as 9008.
2. Read the guide. Official firmware / support pages for that brand (or, if the chip did not name a maker, the Qualcomm OEM support list) open in the system browser only.
3. Get MSM Download Tool, Rescue and Smart Assistant, Mi Flash, or factory images **from the maker**, never from this app. RootForge never ships those programs or any firmware image.
4. RootForge never pastes serial, IMEI or Sahara ids into a site. EDL as an FRP or screen-lock wipe is refused.

Below the guide, an **experimental** Sahara / Firehose pane still exists. It is **not** MSM Download Tool. It has only been tested against a fake device.

1. **Upload programmer** — you must supply the maker-signed programmer for *that* model. RootForge ships none. Type `EDL`.
2. **Configure** memory type, then **Storage info**.
3. **Write raw sectors** needs `WRITE LUN <lun> SECTOR <start>`.
4. **Reset** leaves EDL.

Retail phones accept only the OEM-signed programmer. A planned native (JNI) reuse of EDL-Commander is **not implemented**.

**MediaTek phones (desktop client only, MSM / EDL screen)**

The desktop client's MSM / EDL screen has a **MediaTek (mtkclient)** card. It runs [mtkclient](https://github.com/bkerler/mtkclient), which you install yourself (RootForge ships none of its code), and it is **read-only**:

- **Read partition table** runs `mtk printgpt` and lists the partition names as chips.
- **Back up to library** runs `mtk r <partition> <file>` and saves `mtk-<partition>-<time>.img` in the library. An empty or failed read is deleted.
- Before each run, power the phone off, hold its BROM / preloader key combination (often Volume Up + Volume Down) and plug it in when the log says mtkclient is waiting. RootForge waits up to five minutes.
- Writing, erasing and unlocking are not offered here; use mtkclient directly for those.

### Root / Patching

RootForge does **not** patch a boot image itself. It hands the image to a root manager on the **target**.

Managers you can pick: Magisk, KernelSU, APatch, and **Kitsune** (marked unsupported; package supplied by the owner and unverified; no homepage).

1. Connect in ADB. Import a stock `boot.img` (or the matching boot image for that phone).
2. **Inspect boot** to confirm it looks like a boot image.
3. Install the manager APK on the target if it is not there, or open its download page.
4. **Stage boot** — pushes the image to the target's Download folder.
5. **Open manager** on the target. Patch the image there.
6. **Fetch patched** pulls `magisk_patched-*.img` (or the matching prefix) back into the library. A file that is shorter than the kernel and ramdisk sizes in its header is refused.
7. Reboot the target to fastboot. **Boot once** to try it. Only then **Flash** (`FLASH boot`), with a sidecar.

### Modules

![Modules](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_modules.png)

Three tabs.

**Create a module zip**

1. Fill in id, name, version, author, description.
2. Optionally turn on `boot-completed.sh` or `action.sh`, and type your own script text.
3. Tap **Build zip**. The zip lands in the library. Compatibility notes are hedged: they are not a guarantee.

**Install a module on the USB target**

1. The target must already have a root manager.
2. Pick the zip (built here or imported).
3. RootForge checks the zip first (see **Module zip check** below). A zip that fails is not pushed. It then lists the files under each installed module's `system/` folder on the target, including modules waiting for a reboot (`adb shell su -c`, read-only; the target may ask to allow root for the shell) and the confirmation names any module that replaces the same files. If the list cannot be read, the dialog says the clash check did not run.
4. Type `INSTALL MODULE`. The dialog shows the zip's SHA-256, the scripts that will run as root and any warnings.
5. RootForge pushes the zip and asks the manager to install it.

**Install a module on this phone** (Android APK, This phone tab)

1. This phone must already be rooted (Magisk, KernelSU or APatch). RootForge auto-detects the manager; override the dropdown if it is wrong.
2. **List installed modules** is read-only (`/data/adb/modules`). It asks for root once. If a module listing is kept (Repositories tab), each module also shows a **Listing** line: update listed, same as listing, newer than listing, listings differ, versionCode unreadable, or not in a kept listing. It compares module id and `versionCode` only, so a matching id does not prove it is the same module. Nothing is updated from here.
3. Pick a zip. The SHA-256, the **Zip check** result and the `su` command are shown. Dry-run is on by default: the tap only logs the command.
4. Turn dry-run off and type `INSTALL MODULE` to run `magisk --install-module`, `ksud module install` or `apd module install`. A zip that fails the check is refused before this step. Before the confirmation, RootForge lists the files under each installed module's `system/` folder, including modules installed since the last boot that are waiting for a reboot (read-only, through `su`), and the dialog names any other module that replaces the same files, or a folder the zip replaces with a `.replace` file. When two modules replace the same file only one copy takes effect, and RootForge does not choose which. A clash is a warning, not a refusal. The dry run does not call `su`, so it does not run this check. RootForge does **not** reboot.
5. **Reboot this phone** is a separate button. LSPosed modules are APKs: use ADB → Install APK.

**Module zip check**

Before any module install (USB target, this phone, or the desktop app), RootForge reads the zip without unpacking it or running anything in it. It refuses a zip with unsafe file paths (such as `../`), duplicate files, links or other special files, encryption, an unusual compression method, a damaged file (bad CRC or wrong sizes), or a missing, misplaced or badly formed `module.prop`. It lists the scripts the root manager will run as root and warns about Windows line endings, missing `module.prop` fields and an `updateJson` that is not https. The check is about the zip being well formed; it does not review what the scripts do. The same rules are in the CLI as `rootforge module inspect`.

**Repositories**

**Module listing** (top of this tab) reads a repository's `modules.json` (MMRL / MRepo v1 format). The address field starts with the Magisk-Modules-Alt-Repo listing; any plain https address works. **Refresh listing** downloads it only when tapped, keeps it only if the whole file is a valid listing (4 MiB at most), and keeps the old copy if the refresh fails. A listing is tied to the address it first came from: a listing with the same repository id from another address is refused. Search the kept listing, tap a module, and type its SHA-256. The listing gives no checksum, so get it from the module's author or a copy you trust. **Download to library** keeps the zip only if the SHA-256 matches, the **Module zip check** passes, and the zip's `module.prop` has the same id and `versionCode` as the listing. The file goes in the library as `<id>-<versionCode>.zip` and is picked in the install card below. Nothing is installed by the download.

The rest of this tab only opens known module-repository websites in the browser. Some sites were unreachable when the list was written and are marked "not checked". **Links directory** (button on this screen) opens the fuller list.

### Links directory

![Links](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_links.png)

Drawer entry **Links**, also from Modules → **Links directory**, Settings → About, and Help. Official https pages for Magisk / KernelSU / APatch, module repositories (Alt-Repo, MMRL, Xposed-Modules-Repo, LSPosed / Vector, Zygisk Next), Shizuku apps (Shizuku, Sui, App Ops, Ice Box, Hail, SystemUI Tuner, Canta, Inure, aShell / aShell You, Dhizuku), **Bootloader unlock portals** (Motorola, Sony Open Devices, Xiaomi Mi Unlock, HTCdev, OnePlus, Fairphone; Pixel / Nothing / Oppo / realme / HMD / Lenovo / Transsion / TCL / SHIFT have no token page; Samsung / ASUS / LG / Huawei / vivo / Meizu / ZTE no longer offer official unlocking), **Official firmware and EDL tools** (maker support / factory-image pages plus Qualcomm support; never MSM binaries), and **ESP32 & Pi helpers** (Raspberry Pi documentation, Espressif USB Serial/JTAG, Android platform-tools; owner unlock/flash only — no screen-lock or FRP bypass). Each live tap opens the system browser. Nothing is downloaded or bundled. RootForge never sends serial, IMEI or unlock data to these sites. URLs that could not be verified as official https pages are omitted. **Glossary** on this screen (and a drawer entry) opens the everyday-words list.

### ESP32 and Raspberry Pi helpers

A **Raspberry Pi** is a Linux host: install `adb`/`fastboot` (or run the desktop client from this repo with JDK 17) and use the same Devices / dry-run / typed-confirm path as a PC. After reboot to the bootloader, wait until the phone enumerates in fastboot before Unlock.

An **ESP32-S3** can be Espressif's USB Serial/JTAG CDC bridge. RootForge does not ship HID firmware and will not type keys, PINs or patterns.

**Not in this app:** screen-lock bypass, Factory Reset Protection (FRP) bypass, or anything meant to defeat an ownership lock. If you are locked out, use the maker's official account recovery.

Open **Links → ESP32 & Pi helpers** for official https pages. Details: [docs/BOARD_HELPERS.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/BOARD_HELPERS.md). **Not run on a Pi or an ESP32.**

### Recovery (USB fastboot path)

This screen writes a recovery **image** to a target that is already in the bootloader, over USB.

1. Import a `.img`.
2. Pick the partition: `recovery`, `vendor_boot` or `boot` (phones differ).
3. **Boot once** (`fastboot boot`) tries it without writing.
4. **Flash** writes it (`FLASH <partition>`) and still needs a sidecar.
5. Browser buttons open TWRP, OrangeFox, PitchBlack and LineageOS device lists. The app does **not** download those images.

### Custom Recovery installer

![Custom Recovery](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_customRecovery.png)

A separate **Custom Recovery** drawer screen (landed in #77 / `fabc649`) installs official **TWRP** or **PitchBlack** on a phone that **already has root**, using `su` and `dd`. It does **not** replace **Recovery**, which is still the USB fastboot path (`fastboot boot` / `fastboot flash`) to a target in the bootloader.

This has **not** been run on a phone. No recovery images are bundled. The full contract is [docs/CUSTOM_RECOVERY_INSTALLER.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/CUSTOM_RECOVERY_INSTALLER.md).

You can also open this screen from Dashboard **Builds for this device** → **Install with Custom Recovery** on a matching TWRP or PitchBlack row. The **From Custom RR** card shows the catalog project; lookup still uses this phone's codename.

**Steps**

1. Open **Custom Recovery** (drawer, or **Install with Custom Recovery** on the catalog card). The screen detects **this phone** (Android app) and, if connected, the **USB ADB target**. Tap **Detect** to read `ro.product.device` / `ro.build.product`, `ro.serialno` (through `su` on this phone, because the app itself cannot read the serial), whether `su -c id` reports `uid=0`, A/B vs A-only, and whether `/dev/block/by-name` has `recovery` / `recovery_a` / `recovery_b`.
2. Pick **This phone** or **USB target**.
3. Tap **Look up TWRP & PitchBlack** (or **Look up TWRP** / **Look up PitchBlack** when opened from the catalog) to list official files for that codename (https only, official hosts only). Or pick a local `.img` / `.zip` from the library.
4. **Download** copies a listed file into the library. Before a TWRP download, the app fetches the `.md5` and `.sha256` files TWRP keeps next to the image; a mismatch with either one refuses the download, and later the write. A checksum file that is missing or not in its usual one-line form is skipped, and the log says so. The SHA-256 of the stored file is always shown. PGP is **not** verified (the app does not ship a keyring).
5. **Dry-run is on by default.** **Run dry-run** prints the `dd` commands and stats the partition. It does not write.
6. Turn dry-run off and tap **Write recovery**. Type `FLASH RECOVERY`. RootForge backs up the current recovery partition into app storage first, then writes only `recovery` / `recovery_a` / `recovery_b`.
7. **Reboot to recovery now** is a separate button (`su reboot recovery` or `adb reboot recovery`). A write never reboots by itself.

**What it will not do**

- Write `boot`, `vendor_boot`, or any other partition. Devices whose recovery lives in boot or vendor_boot get the official installer zip path and a pointer to **Recovery → Boot once**.
- Guess an A/B slot. If `recovery_a` / `recovery_b` exist and the current slot is unknown, it refuses to write.
- Write if the USB phone is not the one Detect ran on. Serial, device and slot are read again before the confirm dialog and after you type `FLASH RECOVERY`. Two phones that both have a `recovery` partition are not treated as the same phone.
- `dd` a zip. Sideload the zip from ADB once the phone is in recovery, or install it from the recovery UI.
- Follow `http://`, or download from hosts outside TWRP's `dl.twrp.me` / `twrp.me` and PitchBlack's site (`pitchblackrecovery.com`, `pitchblack.tech`) / GitHub / SourceForge. Custom RR's OrangeFox, SHRP and RedWolf pages stay browser links.
- Skip the typed phrase. There is no setting that turns it off.

### Desktop mode via Termux

![Desktop mode](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_desktopMode.png)

On the Android host-phone app, Dashboard has a **Desktop mode** card (landed in #76 / `b8e7708`). It asks **VictorSuite or any Termux build** to start a Linux desktop (XFCE) on this phone, then run RootForge's own desktop UI and VS Code inside that session. The Linux/Windows desktop client hides the card — that process already *is* the desktop UI.

The full contract is [docs/DESKTOP_MODE.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/DESKTOP_MODE.md).

**VictorSuite** is a Termux-based companion (<https://github.com/Victorious93/VictorSuite>). Its package id is **`com.termux`**, the same as upstream Termux, so only one of them can be installed at a time. Any Termux build that has `RUN_COMMAND` works the same way: VictorSuite, the F-Droid release, the GitHub release, or another `com.termux` build. The card says "VictorSuite" only when the app proves it (the dedicated action); otherwise it says "Termux". RootForge and the Termux app do **not** share a signing key. Identity is package name plus certificate hash, the same rule as fleet pairing, in the opposite direction (RootForge is the caller).

**What the card shows**

| Termux app | What you see |
|---|---|
| Not installed | A hint. The app stays up. |
| Installed, but no `RUN_COMMAND` and no Desktop-mode action | "Not supported yet": update Termux to a current release |
| Installed | You must **pin** it the first time, and again if the certificate changes (moving between F-Droid, GitHub and VictorSuite builds changes it) |
| Pinned | **Start desktop**, **Set up** (XFCE, LXQt or MATE), **Status**, **Stop** |

**Steps**

1. Install VictorSuite or any Termux build. Without one the card is only a hint. Plain Termux also needs the **Termux:X11** app (`com.termux.x11`) for an X11 display; without it **Start** falls back to VNC. VictorSuite has its own X server.
2. Open RootForge → Dashboard. The card should name `com.termux`.
3. Tap **Pin this Termux** (or **Pin this VictorSuite**). RootForge stores that package plus its signing-certificate SHA-256.
4. Grant "Run commands in Termux environment" if Android asks.
5. In the Termux app, set `allow-external-apps=true` in `~/.termux/termux.properties`, and start its X11 path (internal or Termux:X11).
6. Install a RootForge Debian rootfs (PRoot or chroot) with the release's `install.sh`. The first time you tap a button, RootForge writes the `rootforge-desktop-mode` command into Termux if it is missing and `proot-distro` is installed (no manual copy). Pick a **Linux desktop edition** on the card (XFCE is the default; LXQt is the lightest; MATE is a classic layout) and tap **Set up** for it, or run `setup_desktop_mode.sh --edition xfce|lxqt|mate` inside the rootfs. RootForge remembers the edition, and **Start desktop** opens it.
7. Tap **Start desktop**. The Termux app should open a session running `rootforge-desktop-mode start`. XFCE appears on the X11 view; VS Code and RootForge's desktop UI start only if those binaries were installed.
8. **Status** asks for the current session. **Stop** ends it. Clear app data to revoke the pin, or re-pin after you switch Termux builds or install a rebuild with a new certificate.

RootForge sends only `start`, `stop`, `setup` or `status` as `rootforge-desktop-mode <op>`, plus, for `setup` only, one edition word (`xfce`, `lxqt` or `mate`) picked from a list. The UI never splices typed text into that command, and the Termux wrapper refuses any other word. The wrapper RootForge installs is the bundled copy of `termux/desktop-mode-entry.sh`, written to `$PREFIX/bin` with mode 0700 only when the command is missing.

**How the apps talk**

Today the only live path is Termux `RUN_COMMAND` (permission `com.termux.permission.RUN_COMMAND`). A narrower dedicated action (`ai.victorsuite.action.DESKTOP_MODE`, permission `ai.victorsuite.permission.DESKTOP_MODE`) is specified in `docs/DESKTOP_MODE.md` but is **not** in VictorSuite yet. Until it exists, the card says it is using `RUN_COMMAND`.

**Honest limits**

- VictorSuite does not implement the dedicated action yet.
- `RUN_COMMAND` still needs `allow-external-apps` and a granted permission.
- RootForge's Compose desktop UI inside the rootfs needs a Linux aarch64 `:desktop` build copied to `/opt/rootforge-os` or `$HOME/rootforge/desktop`. This repo does not fetch one.
- `code-oss` is often absent from stock Debian apt. code-server is installed only when both a URL and a SHA-256 pin are set.
- VNC fallback listens on localhost. How you view it on the phone is not implemented here.

Scripts in this repository (`setup_desktop_mode.sh`, `rootforge_desktop_mode.sh`, `termux/desktop-mode-entry.sh`) run **inside** the Debian rootfs that the Termux app hosts.

### Logs / Terminal

A full-height log and a small command line.

Useful commands: `help`, `adb shell …`, a limited set of `fastboot` reads. The parser **refuses** `fastboot flash`, sideload, push/pull and EDL from this box and points you at the dedicated screens. Erase / unlock / lock / slot still go through the same approval dialogs.

**Share** sends the log (Android share sheet, or the clipboard on desktop). **Clear** empties it.

### Settings

![Settings](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_settings.png)

**Connection.** Switch **Connect automatically** (default on). Connects only when USB access is already granted.

**Shizuku / Sui** (Android only, optional). Four states: not installed, not running, permission needed, connected. See the Shizuku steps below.

**Terminal app** (Android only). Package name to launch. Default `com.termux`. Empty disables the button.

**ADB identity.** Shows this host's RSA fingerprint. **Generate a new key** makes every target ask again. The key lives in the app's private no-backup storage.

**External control.** The remote-control switch, node id, pending and paired controllers. See [Fleet integration](#fleet-integration).

**About.** Version, the one network use (catalog Download), USB stack note, Shizuku status, and a quiet **Fleet theme** line (`Fleet theme not available` / `Fleet theme not pinned` / `Fleet theme applied`). **Open the manual** opens this Help screen. **Links directory** opens the official-URL list.

**Help** is also a drawer entry. It renders this bundled manual offline and offers **Open on GitHub**, **Links directory**, and **Glossary**.

![Help](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_help.png)

### Shizuku / Sui (this phone, optional)

**Shizuku** is an app that lets another app run a few privileged *read* commands without full root, using wireless debugging. **Sui** is the Magisk-module form of the same API.

RootForge works without it. When connected, Settings can run read-only lookups **on the host phone** (not the USB target): device info, package list, package info, `settings get`, `getprop`, block-device listing.

1. Install Shizuku (<https://shizuku.rikka.app/download/>) or Sui if you already use Magisk.
2. Start Shizuku (wireless debugging) or Sui.
3. In RootForge Settings tap **Request Shizuku permission**.
4. Each lookup still asks for confirmation. Output stays on the Settings card and is **not** copied into the shared command log.

This path never flashes, unlocks, wipes or writes.

### Toolkit command line (short)

From a checkout, after setting `PYTHONPATH` as in [Install](#install-and-first-run-setup):

| Command | What it does |
|---|---|
| `rootforge doctor` | Checks that tools are installed |
| `rootforge devices` | Lists adb/fastboot devices |
| `rootforge device info` | Shows the connected phone |
| `rootforge device check` | Go/no-go before a write (exit 3 = blocked) |
| `rootforge flash` | Flash a patched boot (typed confirm on a real terminal) |
| `rootforge backup` | create / list / verify / restore |
| `rootforge module` | scaffold / lint / build |
| `rootforge boot` | patch, inspect, unpack, flash-last |
| `rootforge ota` | inspect / extract an OTA payload |
| `rootforge avd` | emulator helpers (needs a computer with KVM) |

Device writes from the CLI still print a plan and need a typed confirmation on the terminal. `ROOTFORGE_ASSUME_YES=1` bypasses those prompts — do not set it unless you understand that.

---

## Every permission, and why

Read from the app's `AndroidManifest.xml`. Android may also show a USB-access prompt that is **not** a manifest permission.

| Permission or feature | Why RootForge asks |
|---|---|
| **USB Host** (`android.hardware.usb.host`, required) | The host phone must be able to talk to another USB device. Phones without this hardware cannot install the app |
| **Notifications** (`POST_NOTIFICATIONS`) | Only to tell you a controller is waiting for pairing, or that a remote command needs approval, and only when the app is not on screen. Android 13+ asks once at first launch |
| **Internet** (`INTERNET`) | Two tap-only uses: Dashboard **Download** on "Builds for this device" (two https reads of the Custom RR catalog), and **Custom Recovery** **Look up** / **Download** of official TWRP (`twrp.me` / `dl.twrp.me`) and PitchBlack (`pitchblackrecovery.com`, `pitchblack.tech`, GitHub, SourceForge) files. **Install with Custom Recovery** can start that lookup. Device work never uses the network. Import file is offline |
| **Shizuku API** (`moe.shizuku.manager.permission.API_V23`) | Optional. Requested through Shizuku's own dialog, not the usual Android permission screen. Lets read-only lookups run when you have granted Shizuku |
| **Run commands in Termux** (`com.termux.permission.RUN_COMMAND`) | Desktop mode: after you pin VictorSuite or Termux, Start / Set up / Status / Stop send one documented `rootforge-desktop-mode` command. Android may ask once |
| **Desktop mode** (`ai.victorsuite.permission.DESKTOP_MODE`) | Declared for the dedicated VictorSuite action. VictorSuite does not define this permission yet, so Android will not prompt for it today |
| **USB device access** (runtime prompt) | Android asks each time a new USB target appears until you allow this app to use that device |
| **Install unknown apps** | Only if you open the APK on the phone itself to install RootForge. Not requested by the app |

The app also *looks up* (does not request permission for) these other packages, so Android 11+ will let it see them:

- `ai.droidcommand.app` and `ai.droidcommand.app.debug` — so pairing can read the controller's signing certificate
- `moe.shizuku.privileged.api` and `rikka.sui` — so Settings can tell whether Shizuku or Sui is installed
- `com.termux`, `ai.victorsuite.app` and `ai.victorsuite.app.debug` — so Desktop mode can see VictorSuite or Termux and read its signing certificate
- `com.termux.x11` — so Desktop mode can say whether Termux:X11 is installed
- `com.victorious.launch` and the `com.victorious.launch.theme` provider — so the Android app can read VictorLaunch's fleet theme (package + certificate pin is the gate)
- The `com.termux.RUN_COMMAND` and `ai.victorsuite.action.DESKTOP_MODE` actions — so the card can tell which transport exists
- Any app with a launcher icon — so Settings can find the terminal app you named

The **Messenger bridge service** is exported on purpose (`ai.rootforge.os.action.BRIDGE`). Binding grants **nothing**. Pairing plus the off-by-default switch are the gates.

The **fleet-theme receiver** (`com.victorious.launch.action.FLEET_THEME_CHANGED`) is exported because VictorLaunch sends that broadcast explicitly to this package. The receiver checks VictorLaunch's package name **and** signing-certificate pin before it re-queries; an unverified sender is ignored. On Android 13 and older the sender cannot be proven, so the broadcast is ignored and the ContentObserver still applies a live change. RootForge never writes the theme provider.

Backup of app data is **off** (`allowBackup="false"`) so the ADB key is not copied by Android backup.

---

## Fleet integration

RootForge is an **EXTERNAL_NODE**. This section is the frozen **protocol 1.1** remote-control contract (`BRIDGE_PROTOCOL_MAJOR = 1`, `BRIDGE_PROTOCOL_MINOR = 1`). The older snake_case envelope (`protocol_major: 1`, `operation: rootforge.devices.list`, …) still works on the same Messenger service. Pairing steps are in [Install](#install-and-first-run-setup). Technical notes: [docs/DROIDCOMMAND_INTEGRATION.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/DROIDCOMMAND_INTEGRATION.md).

### Fleet theme (read-only)

VictorLaunch (`com.victorious.launch`) is the only writer of the shared fleet palette ([FLEET_THEME](https://github.com/Victorious93/victorlaunch/blob/main/docs/specs/FLEET_THEME.md), `schemaVersion` 1). The Android app **reads** `content://com.victorious.launch.theme/current` on start, watches that URI, and also listens for `com.victorious.launch.action.FLEET_THEME_CHANGED`. It applies `palette.*` to its own Compose theme. A payload whose `schemaVersion` is not `1` is ignored.

Trust is VictorLaunch's package name plus its published debug signing-certificate SHA-256, not a signature-level permission (the fleet does not share a signing key). If VictorLaunch is missing, the cert does not match, or the provider throws `SecurityException` (this app is not on VictorLaunch's pin list yet), RootForge keeps its own default colours and Settings shows a quiet **Fleet theme not available** or **Fleet theme not pinned** line. No crash, no scary dialog. The desktop client never queries the provider.

RootForge never writes the provider. This has **not** been run on a phone.

### Transport

JSON over Android Messenger. The host-phone app exports a bound service for action `ai.rootforge.os.action.BRIDGE` (debug package `ai.rootforge.os.debug`; the action string does not change).

| Direction | `Message.what` | Bundle key |
|---|---|---|
| Request | 1 | `request` (JSON string) |
| Reply | 2 | `response` (JSON string) |

Desktop / Docker reuse the same JSON on `POST /v1/bridge` (loopback bearer token). That is not the Messenger path.

### Envelope (flat fields)

```json
{
  "op": "capabilities.get",
  "requestId": "dca-…",
  "targetNodeRef": "rf-…32 hex…",
  "actionRef": "rootforge.devices.list",
  "params": {},
  "nonce": "0123456789abcdef0123456789abcdef",
  "timestampMs": 1700000000000,
  "ttlMs": 120000,
  "destructive": false,
  "trigger": {}
}
```

| Field | Rule |
|---|---|
| `op` | `capabilities.get` \| `remote.command` \| `macro.step` \| `macro.run` \| `node.status.get` \| `config.export` \| `config.import` |
| `requestId` | Echoed on the reply |
| `targetNodeRef` | This install's node id (Settings). Mismatch → `not_found` |
| `actionRef` | Required for `remote.command` and `macro.step` |
| `params` | Object, default `{}` |
| `nonce` | Unique 128-bit value, 32 hex characters |
| `timestampMs` | Epoch milliseconds |
| `ttlMs` | Default 120000, max 300000 |
| `destructive` | Advisory boolean only. Never lowers a tier or skips a confirm |
| `trigger` | Optional object. **Informational only** — never used to authorize, pair, or auto-approve |

`macro.step` also requires `macroId`, `stepIndex` (≥ 0), `onError` (`abort` \| `continue`).

`macro.run` also requires `macroId`, `steps` (array of `{actionRef, params?, onError?}`), and optional `dryRun` (boolean, default false). A dry run returns the plan and does not execute or prompt.

Optional `protocolMajor` / `protocolMinor` / `sourceNodeRef` may be present. `sourceNodeRef` is ignored for auth and for the replay cache.

### Authorization

Authorize **only** by the calling app's package name plus the SHA-256 of its signing certificate, taken from `Message.sendingUid` (fallback `Binder.getCallingUid`) and `PackageManager` signing info. Nothing in the JSON — including `trigger.*` and `sourceNodeRef` — can pair a caller or skip a gate.

Pairing is an allow-list the owner manages in **Settings → External control**. The first request from an unknown caller is recorded as pending and refused (`not_paired`). A re-signed package shows as pending again.

### Remote-control switch: off by default

**Settings → External control → Allow external controllers** starts **off**. Off → `external_control_disabled` (protocol 1.1) or `bridge_disabled` (legacy). Pending callers are still recorded so you can pair them after turning the switch on.

### Replay and expiry

A request is `expired` when `now > timestampMs + ttlMs` **or** `|now - timestampMs| > 120000` (clock skew). A nonce already seen for the same authenticated source (`package:certSha256`) is `replay_detected`. The seen-nonce cache is kept **at least 10 minutes**. An expired nonce is still remembered so a later replay with a fresh timestamp is refused. If the cache is full of still-live nonces, a new request is `internal` (`too many recent fleet nonces`) instead of dropping an older nonce.

### `capabilities.get`

Returns `protocolMajor`, `protocolMinor`, `fleetClass: external_node`, node identity, then:

- `ops[]` — envelope ops (`capabilities.get`, `remote.command`, `macro.step`, `macro.run`, `node.status.get`, `config.export`, `config.import`)
- `actions[]` — `remote.command` action refs that are remotely allowed

Each entry is `{name, kind, remoteAllowed, requiresConfirm}` where `kind` is `read` \| `action` \| `destructive`.

### `node.status.get`

Read. Same pairing, default-off switch, and nonce/ttl/replay as the other protocol 1.1 ops. No confirm. Returns **one** `NodeStatusSnapshot` for this node (the frozen STATUS-TRAY schema from droidcommand-AI `docs/specs/STATUS_TRAY.md`). RootForge is a node, not the tray aggregator, so the reply is the snapshot object itself, not `{ "snapshots": […] }`.

```json
{
  "nodeId": "rf-…",
  "packageName": "ai.rootforge.os.debug",
  "connectionClass": "EXTERNAL_NODE",
  "updatedAtMs": 1700000000000,
  "domains": [
    { "name": "node_health", "state": "ok", "detail": "process alive" },
    { "name": "other", "state": "ok", "detail": "su available; Magisk detected" }
  ]
}
```

`packageName` is this app's applicationId on Android and is omitted on the desktop client. `connectionClass` is always `EXTERNAL_NODE`. Domains always include `node_health`. On the Android app an `other` domain is added for root: whether a `su` binary is **present** (looked up on disk, never executed, so no Superuser prompt) and which manager APK was detected (`RootManager.detect`). `detail` is at most 200 characters and contains no secrets; a snapshot that would leak a forbidden name (`password`, `token`, `secret`, `signingKey`, …) is refused as `invalid_parameters`, not stripped. Optional `params.nodeId` must be this node or the reply is `not_found`. Optional `params.snapshot` is ignored.

### What a remote caller may run

Only actions that already exist on this node:

| `actionRef` | kind | Confirm |
|---|---|---|
| `rootforge.devices.list` | read | no |
| `rootforge.device.info` | read | no |
| `rootforge.adb.shell` | action | on-device prompt |
| `rootforge.adb.reboot` | action | on-device prompt |
| `rootforge.fastboot.reboot` | action | on-device prompt |
| `rootforge.module.build` | action | on-device prompt |
| `rootforge.fastboot.flash` | destructive | typed phrase on the device (`ApprovalCenter`) |
| `rootforge.fastboot.slot.set` | destructive | typed phrase |
| `rootforge.fastboot.unlock` | destructive | typed phrase |
| `rootforge.fastboot.lock` | destructive | typed phrase |
| `shizuku.readDeviceState` | action | on-device prompt |
| `shizuku.pmGrant` | destructive | typed `GRANT PERMISSION` |

`shizuku.exec` exists on the host but is **not** remotely allowed (`capability_off`). EDL, recovery writes (including Custom Recovery `su`/`dd` / `FLASH RECOVERY`), sideload, `fastboot oem` / erase / boot-once, APK install and push/pull are **not** fleet actions; naming them returns `confirmation_required` and nothing is written. A remote `trigger` never auto-approves a destructive op.

### `config.export` / `config.import`

Standalone protocol 1.1 ops (not `remote.command` action refs). Advertised as:

| `op` | kind | `remoteAllowed` | `requiresConfirm` |
|---|---|---|---|
| `config.export` | action | **false** | false |
| `config.import` | action | **false** | **true** |

A remote caller (any other app on the Messenger / fleet path, after the usual package+certificate pairing) is refused (`capability_off`). Local Settings can still export and import. The payload is this node's UNIFIED_BACKUP entry (`schemaVersion` 1, `wrapping=none` + `clearPayload` in local-dev / tests). Export is **non-secret preferences only**: `autoConnect` and `terminalApp`. It never includes Magisk / KernelSU / APatch tokens, root passwords, signing material, pairing keys, the controller allow-list, the VictorSuite pin, or the desktop API token. Import accepts `dryRun` (envelope or params) and `conflictPolicy` `skip` (default) \| `overwrite` \| `merge-by-id`. A real import needs on-device confirm through `ApprovalCenter` and **never** turns on `remote.command` / Allow external controllers (the switch stays as-is). Unknown bundle/payload versions or keys, and oversized payloads, are `invalid_parameters`.

The legacy snake_case envelope (`protocol_major: 1`, `operation: rootforge.*`) still lists the same USB actions (without the Shizuku names). Unknown legacy ops return `unknown_operation`. Images named in a flash request are **library file names**, not paths.

### Error codes

Exactly these `error.code` values on protocol 1.1 (message is for humans):

`invalid_parameters`, `not_paired`, `not_found`, `internal`, `unauthorized`, `replay_detected`, `expired`, `external_control_disabled`, `confirmation_required`, `unsupported_op`, `capability_off`.

Success:

```json
{"ok":true,"protocolMajor":1,"protocolMinor":1,"requestId":"dca-…","nodeRef":"rf-…","result":{}}
```

Failure:

```json
{"ok":false,"protocolMajor":1,"protocolMinor":1,"requestId":"dca-…","nodeRef":"rf-…","error":{"code":"not_paired","message":"…"}}
```

### Safety gates and confirms

In this order, for every protocol 1.1 request:

1. Well-formed JSON with the required envelope fields.
2. Caller identity from Binder / `Message.sendingUid` (never from the JSON).
3. Unknown callers are recorded as pending (`not_paired`).
4. The switch must be on (`external_control_disabled` if not).
5. `targetNodeRef` must be this install's node id (`not_found` if not).
6. Nonce / timestamp replay checks.
7. The `op` and `actionRef` must exist.
8. **Read** runs. **Action** shows Allow / Cancel on the host. **Destructive** uses the same typed phrase as the on-screen button (`FLASH boot`, `UNLOCK`, `GRANT PERMISSION`, …). Timeout or Cancel is `confirmation_required`. Nothing is auto-approved from a remote trigger.

The GUI uses the same typed phrases for its own writes:

| Phrase | Used for |
|---|---|
| `FLASH <partition>` | Fastboot / Recovery / Root flash |
| `FLASH RECOVERY` | Custom Recovery installer (`su` / `dd`) |
| `SLOT a` / `SLOT b` | Active slot |
| `ERASE <partition>` | Fastboot erase |
| `UNLOCK` / `LOCK` | Bootloader |
| `EDL` | Upload an EDL programmer |
| `WRITE LUN n SECTOR n` | Firehose raw write |
| `INSTALL MODULE` | Install a module zip (SHA-256 shown) |
| `GRANT PERMISSION` | Shizuku `pmGrant` (fleet only; no Settings button) |

**Boot once** and sideload do not use a typed phrase. Flash of a permanent image always does.

The sidecar / device-match check runs before a flash and again after you confirm. Unknown product, slot or lock state blocks the write.

### Pairing on a phone (unverified here)

1. Install RootForge `app-debug.apk` (`ai.rootforge.os.debug`). Open Settings → External control; copy **Node id**.
2. Install a debug droidcommand-AI build. Bind `ai.rootforge.os.action.BRIDGE` and send `capabilities.get` with that `targetNodeRef`, a unique 32-hex `nonce`, and `timestampMs` = now.
3. The first reply is `not_paired` or `external_control_disabled`. RootForge Settings shows the pending package + cert prefix.
4. Turn **Allow external controllers** on, then **Pair**.
5. Repeat `capabilities.get`. Reads (`capabilities.get`, `node.status.get`, `rootforge.devices.list`, …) run; action ops prompt on the phone; destructive ops need the same typed phrase the GUI uses.

This path has **not** been run on a phone in this repository.

### Code

- Envelope: `android-app/core/.../bridge/FleetProtocol.kt`, `FleetEnvelope.kt`
- Replay: `ReplayGuard.kt`
- Executor: `FleetExecutor.kt`, `RemoteActionCatalog.kt`
- STATUS-TRAY snapshot: `NodeStatusSnapshot.kt`, `NodeStatusSource.kt`
- Ingress (fleet vs legacy): `BridgeIngress.kt`
- Messenger: `android-app/app/.../bridge/RootForgeBridgeService.kt`
- Tests: `FleetEnvelopeTest`, `ReplayGuardTest`, `FleetAuthTest`, `FleetCapabilitiesTest`, `FleetExecutorTest`, `NodeStatusSnapshotTest`, `ConfigBackupTest`

---

## Troubleshooting and FAQ

**The target does not appear.** Use a data cable, not charge-only. Put an OTG adapter on the **host** if the host stays in device mode. On the target, USB debugging on and USB mode = File transfer. Tap Refresh. Charge-only gadgets and keyboards are ignored on purpose.

**Android never asks for USB access.** Unplug and replug. Grant from the Dashboard row. Some hubs need a powered port.

**The target says unauthorized.** Accept the RSA dialog *on the target*. Settings shows the host fingerprint. If you generated a new ADB key, every target asks again.

**`adb install -r` says signatures do not match.** You still have the original v0.2.0 APK. Uninstall `ai.rootforge.os.debug` once, then install again. Data is lost.

**Flash says Refused.** The image has no sidecar, the sidecar does not match this phone, or the SHA-256 does not match. Fix the sidecar. There is no override.

**I typed the phrase and nothing happened.** The phrase is case-sensitive and must match exactly, including the partition name. A 120-second timeout counts as Cancel.

**Unlock would factory-reset the target.** Yes. That is Android, not RootForge. Back up first. Knox / Widevine / banking apps / warranty can be affected. RootForge shows that warning on purpose.

**Sideload stopped early on an older build.** Current builds seek the zip when recovery asks for an earlier block. The target must already be in sideload mode.

**EDL does nothing useful.** You need that model's OEM-signed programmer. RootForge does not ship one and cannot bypass Secure Boot. The screen is experimental.

**Shizuku stays "not installed" even though I use Sui.** Pull to Refresh. Sui is counted when its binder is alive, even if the package is hidden. If the binder is down, the state is "not running".

**Ask gives no answer.** It only matches keywords it knows. Try a shorter phrase, or search the Root Guide.

**A controller cannot pair.** Confirm the node id, protocol major 1, and that the controller's package is visible (`ai.droidcommand.app` or `.debug`). A different package name needs a `<queries>` update. Re-signed controllers must be paired again.

**Desktop cannot see the phone.** Install platform-tools, udev/`plugdev` on Linux, Google USB drivers on Windows. WSL2 USB is unverified.

**Desktop mode does nothing.** The card is in the current app (Dashboard, Android only). Install VictorSuite or any Termux build (`com.termux`), pin it, grant `RUN_COMMAND`, set `allow-external-apps=true`, and install the rootfs wrapper. The dedicated Desktop-mode action is not in VictorSuite yet; `RUN_COMMAND` is the only live path. A missing Termux app is a hint, not a crash. See [docs/DESKTOP_MODE.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/DESKTOP_MODE.md).

**The app did not pick up VictorLaunch's colours.** Settings → About should say **Fleet theme not available** (VictorLaunch is not installed, or the provider is gone) or **Fleet theme not pinned** (wrong signing certificate, or VictorLaunch has not trusted this package yet — use VictorLaunch Settings → Trust installed fleet share apps). A `schemaVersion` other than 1 is ignored. Missing VictorLaunch is quiet; RootForge keeps its own theme. Not run on a phone.

**Custom Recovery will not write.** The phone must already have root (`su`). Dry-run is on by default. A real write needs typed `FLASH RECOVERY`. Recovery-in-boot devices are refused (use **Recovery → Boot once** or an installer zip). An unknown A/B slot is refused. An unknown recovery partition size (blockdev failed or unreadable) is refused. A zip is never written with `dd`. If you plugged in another phone after Detect, tap Detect again: a write is refused when the live serial, device or slot is not the probed phone. This has **not** been run on a phone. See [docs/CUSTOM_RECOVERY_INSTALLER.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/CUSTOM_RECOVERY_INSTALLER.md).

**Is anything signed for release?** Only debug APKs. The v0.2.0 asset is debug. ISO and Termux rootfs were not attached to that release.

**Where is a more technical write-up?** [docs/ANDROID_APP.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/ANDROID_APP.md), [docs/DESKTOP_MODE.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/DESKTOP_MODE.md), [docs/CUSTOM_RR_CATALOG.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/CUSTOM_RR_CATALOG.md), [docs/CUSTOM_RECOVERY_INSTALLER.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/CUSTOM_RECOVERY_INSTALLER.md), [docs/DROIDCOMMAND_INTEGRATION.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/DROIDCOMMAND_INTEGRATION.md), [docs/SECURITY_MODEL.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/SECURITY_MODEL.md), [docs/FLASH_TOOLS_PLAN.md](https://github.com/Victorious93/rootforge-os/blob/main/docs/FLASH_TOOLS_PLAN.md).

---

## Privacy and data handling

RootForge does **not** ship analytics, crash reporters or advertising SDKs.

### What stays on the device

| Data | Where | Notes |
|---|---|---|
| Settings (node id, switches, terminal package) | App preferences | Node id is random, generated once |
| VictorSuite pin | App preferences (`victorsuite_pin`) | Package + certificate hash. Cleared with app data |
| Paired controllers | App preferences (desktop: `~/.rootforge/paired.json`) | Package + certificate hash. Desktop file is mode `0600` |
| Pending pairing list | Memory only | Lost if the app process dies |
| ADB host key | Private no-backup folder | Not included in Android backup |
| Command log | `command-log.jsonl` in app files (desktop: `~/.rootforge/command-log.jsonl`) | Redacted; mode `0600`; desktop API token is **not** this file |
| Library images / zips / APKs | App files `library/` (desktop: `~/.rootforge/library`) | Copies you imported, plus Custom Recovery backups before a real `dd` |
| Build catalog | App files `build-catalog/` | Last good copy only |
| Desktop API token | `~/.rootforge/desktop.properties` | Created mode `0600`; a world-readable copy is tightened before it is read |

Shizuku lookup output is shown on the Settings card only and is **not** written to the command log.

### Network

- **Catalog Download:** two https GETs to raw.githubusercontent.com, only when you tap Download. 8 MiB cap. http is refused.
- **Custom Recovery lookup/download:** https GETs to official TWRP (`twrp.me`, `dl.twrp.me`) and PitchBlack (`pitchblackrecovery.com`, `pitchblack.tech`, GitHub, SourceForge) hosts, only when you tap **Look up**, **Download**, or **Install with Custom Recovery** (which then looks up).
- **Browser links:** TWRP / OrangeFox / PitchBlack / LineageOS / module repos / Shizuku / Root Guide external links open the system browser. Those buttons do not download the files.
- **Ask** and **Root Guide** and **Help** are offline.
- Device/USB work never uses the network.

### What the controller can see

A paired controller with the switch on can list USB targets and read the connected target's properties, run an approved shell command, and request flashes of **library** images. It cannot read your desktop API token, your ADB private key, or files outside the library name list. `config.export` / `config.import` are advertised but **not** remotely allowed.

### What we do not collect

No accounts. No cloud. No phone-home. Uninstalling the app (or the one-time v0.2.0 uninstall) deletes its private data on that phone.

---

## Glossary

![Glossary](../android-app/screenshots/ai.rootforge.os.ui_ScreenshotTest_glossary.png)

Drawer entry **Glossary**, also from Help and from Links. One short line per term, in everyday words. Official Magisk, LSPosed, Vector, Shizuku and Sui pages stay on **Links**. Nothing here is a how-to or a download.

**Root.** Extra control over the phone so some apps can do things a normal app is not allowed to.

**su.** The small program that actually runs a command with that extra control. RootForge asks you before it uses it.

**Magisk.** A common way to get root by patching the boot image, plus an app that installs modules.

**KernelSU.** Root that lives in the phone's Linux kernel, with its own app.

**KernelSU Next.** A separate KernelSU-family project with its own manager, not the same app as KernelSU.

**APatch.** Another way to get root by patching the kernel, with its own app and a SuperKey you choose.

**Module.** A zip (or, for LSPosed, an APK) that changes the system after the phone is rooted. It runs with high privilege.

**Zygisk.** Magisk's built-in way of slipping extra code into apps as they start.

**Zygisk Next.** A stand-alone Zygisk that also works with KernelSU and APatch (Dr-TSNG). Later releases are not open source.

**ReZygisk.** An open-source fork of Zygisk Next. It is not an official successor.

**Xposed.** An older way to hook app code. People use LSPosed or Vector for that job now.

**LSPosed.** Today's Xposed-style framework. Its modules are APKs you enable inside LSPosed, not Magisk zips.

**Vector.** JingMatrix's maintained successor to LSPosed.

**Shizuku.** Lets apps use a few system APIs without full root, using wireless debugging or root.

**Sui.** Shizuku packaged as a Magisk module, for a phone that is already rooted.

**Dhizuku.** Shares Device Owner powers with other apps, in a Shizuku-like way.

**ADB.** Android Debug Bridge: a USB or Wi-Fi link so a computer or another phone can talk to this one.

**fastboot.** A USB mode in the bootloader for writing partitions before Android starts.

**EDL.** Emergency Download (Qualcomm 9008): a very low-level USB mode. The MSM / EDL guide explains it and links official pages; a retail phone only accepts its maker's programmer.

**Qualcomm 9008.** The USB id of a phone in Qualcomm EDL. RootForge identifies it and does not write from the MSM / EDL guide.

**MSM Download Tool.** An OEM Windows program that restores some Qualcomm phones over EDL. RootForge never ships it or any firmware; it only links the maker's official page.

**Serial.** The USB id of a phone. RootForge shows only the last four characters in the app and in logs.

**SoC.** The main chip inside the phone (the processor and related parts).

**Slot.** On many phones, two copies of the system (A and B) so an update can roll back.

**USB mode.** Whether the cable is talking ADB, fastboot, or EDL right now.

**Download mode.** Samsung's USB mode for its PC flashing tool, not the same as Google fastboot.

**Odin.** Samsung's PC program for Download Mode. RootForge explains it and does not run it or flash a tar.

**Knox.** Samsung's tamper flag. Unlocking or unofficial images usually trip it for good.

**Mi Unlock.** Xiaomi's official unlock process. After you bind an account you often wait days; RootForge cannot skip that wait.

**Unlock portal.** The maker's official webpage for a bootloader unlock code. RootForge only opens it in the browser and never sends phone data there.

**ESP32 helper.** A small Espressif board used here only as a USB-serial bridge for phones you own. Not a screen-lock or FRP tool.

**Raspberry Pi helper.** A Pi is a Linux computer running the same host adb/fastboot path as the desktop app, for phones you own.

**Bootloader.** The tiny program that starts the phone before Android. Unlocking it usually wipes the phone.

**Recovery.** A small system you boot instead of Android to install updates or wipe data.

**TWRP.** Team Win Recovery Project: a well-known custom recovery.

**PitchBlack.** PitchBlack Recovery Project (PBRP): another custom recovery, based on TWRP.

**Boot image.** The boot.img or init_boot.img file that starts Android. Magisk patches this file.

**ROM.** The Android system the phone runs: the maker's build, or a custom one.

**Flash.** Write an image file onto a partition. Easy to brick a phone; RootForge asks you to type a confirmation.

**Dry run.** Show the command and change nothing. Dangerous actions in this app default to this.

**SHA-256 / checksum.** A fingerprint of a file's bytes. If it matches the published value, you have the file you expected.

**Bootloop.** The phone starts, then restarts, forever. Often from a bad flash or a bad module.

---

*This manual matches the code including Desktop mode from #76 (`b8e7708`), the Custom Recovery installer from #77 (`fabc649`), the Help screen from #78 (`44716de`), fleet protocol 1.1 from #79 (`988a941`), **Install with Custom Recovery** on matching Custom RR TWRP/PitchBlack rows, the in-app Glossary, the **Devices** multi-phone identify screen, brand Root wizards, the PC Devices grid, official bootloader unlock portals, ESP32 / Raspberry Pi owner helpers (no FRP or screen-lock bypass), the device-identity brand table, the MSM / EDL guide (detect + explain + official links only), Compose step diagrams, and the read-only VictorLaunch fleet-theme client (`FLEET_THEME` schemaVersion 1). If a line here disagrees with the running app, the app is right — please file an issue.*
