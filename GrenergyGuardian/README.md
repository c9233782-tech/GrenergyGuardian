# 🛡️ Rickshaw Guardian

![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3ddc84)
![Language](https://img.shields.io/badge/built%20with-Kotlin-7f52ff)
![Mode](https://img.shields.io/badge/mode-read--only%20%2F%20defensive-2e7d32)
![License](https://img.shields.io/badge/license-MIT-blue)

**A read-only battery watchdog that protects e‑rickshaws from dangerous remote shutdowns.**

Rickshaw Guardian sits on the driver's phone, watches the battery over Bluetooth, and if the
battery is **cut while the vehicle is moving** it **blocks casual attackers, raises a loud
alarm, and records court-ready evidence**. It is strictly defensive: it can *read* the
battery's public status, exactly like the official app's live screen, but it contains **no
code to lock, switch, or control any battery.**

---

## 🚨 The problem

Many Indian e‑rickshaw lithium packs use a **JBD / "Xiaoxiang" smart BMS** (sold under names
like *BAT‑BMS / Grenergy*) that is controlled by a Bluetooth phone app. That app can:

- turn **off the discharge MOSFET** (cut motor power), and
- apply a **remote "software lock"** to the battery.

These are intended features (e.g. for battery financing/rental lockout). But when the cut
happens **while a rickshaw is moving**, the rider suddenly loses power and can crash. Drivers
have reportedly been hurt this way. The BMS also has weak security (a single Bluetooth
connection, and a well-known clear-password backdoor), so the shutdown is easy to trigger.

**Rickshaw Guardian** is a safety + accountability tool for drivers against exactly this.

---

## ✨ What it does

| | |
|---|---|
| 🟢 **Live status** | One glance shows **PROTECTED** (green), **CONNECTING** (amber), or **POWER CUT!** (red) |
| 🛡️ **Prevents (Defense Mode)** | Holds the battery's single Bluetooth slot so an attacker's phone **can't connect** |
| 🔔 **Alarms** | Loud alarm + optional **SMS** to a chosen number when a shutdown/attack is detected |
| 📋 **Evidence** | Logs time, GPS, speed, battery state & nearby devices — exportable for a police complaint (FIR) |
| 🌐 **English + हिंदी** | Language chooser on first launch, changeable in Settings |
| 🔒 **Read-only & private** | No control commands, no analytics, no internet upload — everything stays on the phone |

---

## ⚙️ How it works

### 1) Talking to the BMS (Bluetooth Low Energy)

The BMS exposes a simple UART-over-BLE service (HM‑10 / CC254x class). Guardian supports both
variants seen in the wild:

- Service `0xFFE0`, characteristic `0xFFE1` (notify + write)
- Service `0xFF00`, notify `0xFF01`, write `0xFF02`

It speaks the **JBD protocol**. To read live data it sends the standard *basic-info* request
(register `0x03`):

```
DD A5 03 00 FF FD 77
```

…and parses the reply. Two fields matter for safety (both are **read-only** status, so an
attacker can't forge them):

- **FET status** byte → **bit 1 = discharge MOSFET**. `0` means motor power is cut.
- **Protection bitmap** → **bit 12 = `software_lock_mos`**. Set = the remote "lock" landed.

Full protocol notes: [`PROTOCOL.md`](PROTOCOL.md).

### 2) Detecting a dangerous shutdown

Cutting power while **parked** is normal (maintenance/storage). Cutting it while **moving** is
the dangerous event. So Guardian gates on motion:

> If the discharge MOSFET turns **off**, **or** the software-lock bit sets, **while GPS speed
> is above walking pace** → it's a dangerous remote shutdown → **record + alarm**.

It also tells a *malicious lock* apart from a *genuine protection trip* (over‑temp,
over‑current, short‑circuit) using the protection bitmap — so it never mistakes a real safety
event for an attack.

### 3) Preventing it — Connection Occupation (Defense Mode)

The BMS module accepts **only one Bluetooth connection at a time** and stops advertising while
connected. So the core idea is simple: **if Guardian holds that one connection, the attacker's
phone can't connect at all** — and therefore can't send the lock/cut command.

To make that shield strong, Defense Mode:

- keeps **one persistent, MAC‑filtered, low‑latency scan** running (never restarted, so it
  never hits Android's scan throttle) and **pounces** the instant the BMS re‑advertises →
  wins the "first to connect wins" race (typical reconnect ≈ **0.5–1.5 s**);
- gives GATT‑133/link‑loss errors a short settle before retrying (avoids error storms);
- flags a likely **attack** when the signal was strong right before a drop, or there are
  **≥3 disconnects in 60 s** (jamming / repeated takeover attempts) → alarm;
- holds a wake-lock, requests **high connection priority**, recovers instantly if Bluetooth is
  toggled, and offers a one-tap battery-optimization + autostart guide so Android/OEM killers
  don't stop it.

Details & honest limits: [`DEFENSE_MODE.md`](DEFENSE_MODE.md).

### 4) Evidence & alerts

Every incident is stored locally (time, GPS + map link, speed, voltage/current/SOC, discharge
& lock state, and a snapshot of **every nearby Bluetooth device with signal strength** — the
likely source). You can view, clear, or **share a plain-text report** for an FIR/complaint.

---

## 📱 The app (UI)

Clean, driver-friendly, one big status + one big button:

```
┌───────────────────────────────┐
│ 🛡 Rickshaw Guardian  [Settings]│
│                               │
│         ╭─────────╮           │
│         │   🛡    │  ← green = safe
│         ╰─────────╯     red = POWER CUT!
│          PROTECTED            │
│  No one else can connect...   │
│  Battery 78% • Power: ON • 🛡  │
│                               │
│  ▶  Start Protection          │  ← green → red toggle
│                               │
│  Step 1 — Choose your battery │
│  [ Find & select battery ]    │  ← live scan box
│  [ Keep always-on ]           │
│                               │
│  More options ▸ records, SMS, │
│  lock test, share, defense    │
└───────────────────────────────┘
```

---

## ⬇️ Install (use the app)

1. Download **`RickshawGuardian-1.0-release.apk`** from this repo (or the Releases page).
2. On the phone: **Settings → Install unknown apps →** allow your browser/file manager.
3. Open the APK → **Install** (works on **Android 7.0+**).
4. In the app: pick your language → **Find & select battery** → **Start Protection** →
   grant Bluetooth/Location/Notification permissions → tap **Keep always-on**.

The APK in this repo is already signed and installable on its own.

---

## 🔨 Build from source

You need **Android Studio** (JDK 17 bundled).

```bash
# from the project root
./gradlew assembleDebug        # build a debug APK
./gradlew test                 # run the protocol + detector unit tests (no hardware needed)
```

- The unit tests prove the JBD parser and the shutdown-detection logic on a synthetic
  "discharge-cut + software-lock" frame — so the core is trustworthy before you ever have a
  battery to test on.
- Signing a **release** build needs a keystore + `keystore.properties` (kept private, not in
  this repo). Without them, `assembleRelease` produces an unsigned APK.

---

## 🔌 Optional: ESP32 hardware occupier (most reliable)

A phone is *best-effort* (Doze, OEM task-killers, the driver may forget it). A ~₹700 **ESP32
wired to the rickshaw** holds the BLE slot **24/7** with none of those problems — near
`~99.9%` occupation. See [`esp32-occupier/`](esp32-occupier/) for the firmware and wiring
guide. Recommended layered setup:

- **ESP32 = primary occupier** (always-on, on the vehicle)
- **Guardian phone app = monitor + alarms + evidence** (and backup occupier)

---

## 🔐 Privacy

Read-only by design. Guardian has **no networking stack** — it never uploads your battery
data, location, or anything else; all records stay in the app's private storage. (For
contrast, the original vendor app ships a Chinese analytics SDK; Guardian ships none.)

---

## ⚖️ Honest limitations

Guardian is a strong **seatbelt**, not a roll-cage:

- Connection occupation depends on the BMS being **single-connection** — confirm with the
  built-in **Battery lock test**. Some modules may allow multiple connections.
- The reconnect window is small but **never zero**; a determined attacker with RF‑jamming
  hardware can try to race into it.
- It **cannot stop the legitimate password holder** (e.g. a finance/rental operator), and the
  BMS firmware has a clear-password backdoor, so password hardening isn't reliable.
- For an absolute guarantee, the only sure fix is to **physically disable / RF‑shield the BMS
  Bluetooth module** (with the warranty/finance trade-offs that implies).

---

## 🧱 Project structure

```
app/src/main/java/com/guardian/grenergy/
├── protocol/     JBD frame parser + reassembler (pure, unit-tested)
├── detect/       shutdown/attack detection rules (pure, unit-tested)
├── ble/          read-only BLE monitor + Defense Mode occupation
├── location/     GPS speed
├── evidence/     incident model + local store + report export
├── alert/        alarms + optional SMS
├── service/      always-on foreground service
└── ui/           the single friendly screen
esp32-occupier/   dedicated always-on occupier firmware (Arduino/NimBLE)
PROTOCOL.md       reverse-engineered BMS protocol
DEFENSE_MODE.md   how occupation works + limits
```

---

## 🧰 Tech

Kotlin · Android SDK 24–34 · raw `BluetoothGatt` (no heavy BLE lib) · Material 3 · foreground
service · JUnit. No Google Play Services, no analytics, no ads.

---

## 📢 Disclaimer

This is a **defensive safety tool** meant to protect **your own** vehicle/battery. It only
reads public BMS status and holds a Bluetooth connection you are entitled to use; it sends no
control, lock, or password commands and cannot attack anyone else's battery. Use it lawfully.
It provides no guarantee against a determined or authorized-password-holding attacker — see
*Honest limitations*.

---

## 📄 License

Released under the **MIT License** — see [`LICENSE`](LICENSE). (Change this if you prefer a
different license before publishing.)

---

*Built to keep drivers safe. If it helps someone get home in one piece, it did its job.*
