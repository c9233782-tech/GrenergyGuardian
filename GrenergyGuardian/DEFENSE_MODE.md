# Defense Mode — Connection Occupation (research-hardened)

Defense Mode is Guardian's **prevention** layer. It relies on one fact: the BMS's HM‑10 /
CC254x‑class Bluetooth module (service `0xFFE0` or `0xFF00`) is **single‑connection** and
**stops advertising while connected**. So if *Guardian* holds that one slot, an attacker's
phone can't connect — and can't send the lock / discharge‑off command.

Everything here is **read‑only**: Guardian holds the link and reads status. It sends no
control/lock/password commands.

## What it does (upgraded from the BLE engineering study)

1. **Holds the slot 24/7** via a foreground service + `PARTIAL_WAKE_LOCK` +
   `CONNECTION_PRIORITY_HIGH`.
2. **Wins the reconnect race, throttle‑proof.** One **persistent, MAC‑filtered, low‑latency
   scan** runs the whole time (never restarted, so it never hits Android's 5‑scans/30 s
   throttle). The instant the BMS re‑advertises (slot free) Guardian **pounces** and
   reconnects. Realistic reconnect window: **~0.5–1.5 s**.
3. **Handles GATT 133 / link‑loss** with a ~600 ms settle before retry (avoids "133 storms"
   that would otherwise keep us disconnected).
4. **Detects attacks, not just drops:**
   - **≥3 disconnects in 60 s** → likely RF jamming / repeated takeover attempts → alarm.
   - **Strong signal right before a drop** (RSSI > −70 dBm) + can't reconnect → the slot was
     probably grabbed, not lost to range → alarm.
   - Uses live `readRemoteRssi()` + drop timestamps for these heuristics.
5. **Recovers from Bluetooth toggle/reset.** A receiver watches the adapter; the moment BT
   comes back on, Guardian re‑takes the slot.
6. **Survives OEM killers.** One‑tap battery‑optimization exemption + brand‑specific autostart
   guidance (opens dontkillmyapp.com for your phone brand).
7. **Self‑test.** "Test lock strength" confirms your module is single‑connection.

## The robust option: ESP32 occupier (see `esp32-occupier/`)

A phone is *best‑effort* (Doze, OEM kills, user forgets). A ~₹700 **ESP32 wired to the
rickshaw** holds the slot with none of those problems → **near‑continuous (~99.9 %)**
occupation. Recommended layered design:

- **ESP32 = primary occupier** (always‑on).
- **Guardian phone app = monitor + alarms + evidence** (and backup occupier).

## Honest limits (unchanged truths)

- **Single‑connection is the key assumption** — confirm with the self‑test. If the module
  allows multiple connections, occupation alone won't block an attacker.
- **The reconnect window (~sub‑second to seconds) is never zero.** A determined attacker who
  can **jam/force disconnects** (special RF hardware) can try to race into it.
- It **cannot stop the finance/rental operator** (legitimate password holder), and JBD's
  `J1B2D4` clear‑password backdoor means password hardening isn't reliable.
- For a hard guarantee, physically **disable / RF‑shield the BMS Bluetooth module** (hardware).

> Mental model: a strong **seatbelt**, not a roll‑cage. Phone Defense Mode blocks casual and
> opportunistic attackers and buys evidence/alarms; the **ESP32 occupier** is the biggest
> reliability upgrade; **hardware disable** is the only absolute guarantee.
