# ESP32 Dedicated Occupier — the robust always-on shield

The research's top recommendation: a phone app is *best-effort* (Doze, OEM task-killers, the
driver may forget it). A tiny **ESP32 wired to the rickshaw** holds the BMS's single Bluetooth
slot **24/7** with none of those problems — so an attacker's phone can essentially never
connect to send the shutdown command.

This is **read-only**: it only holds the link and reads status. It sends no lock/control command.

## What you need (~₹600–900)

| Part | ~Cost |
|---|---|
| ESP32 dev board (ESP32-WROOM-32) | ₹350–500 |
| DC-DC buck converter, battery voltage → 5V (e.g. LM2596/ mini360, wide-input) | ₹80–150 |
| Small enclosure + wires | ₹100 |

> Use a buck converter rated for your pack voltage (e.g. 48V/60V/72V input → 5V output) to
> power the ESP32 from the vehicle. The ESP32 draws only ~80–120 mA — negligible vs the pack.

## Flashing (one-time)

1. Install **Arduino IDE** → Boards Manager → add **esp32** by Espressif.
2. Library Manager → install **NimBLE-Arduino** (by h2zero).
3. Open `occupier.ino`.
4. Find your battery's Bluetooth **MAC** (use the phone app's scan, or the free **nRF Connect**
   app — the BMS shows as a device like `AA:BB:CC:…`). Put it in `TARGET_MAC`.
5. Select your ESP32 board + COM port → **Upload**.
6. Open Serial Monitor (115200 baud). You should see:
   - `Connected — slot HELD. Attacker cannot connect.`
   - `[BMS] SOC=..%  discharge=ON`

## Install on the rickshaw

- Power the buck converter from the pack (after the main switch/fuse), 5V out → ESP32 `5V`/`VIN`.
- Mount the ESP32 near the battery (BLE range is short; closer = stronger hold).
- **LED meaning:** solid = holding the slot (protected); fast blink = searching/reconnecting.

## How it behaves

- On boot it connects to your BMS and **stays connected forever**, polling live data every 1 s
  to keep the link busy.
- If the link ever drops (RF glitch, someone forced it), it **reconnects immediately** and
  re-takes the slot — typically in well under a second because it's always awake.
- Max TX power is set for a stronger link that resists interference.

## Best setup: ESP32 + phone together

Because the BMS allows only one connection, only one occupier holds it at a time. The robust
layered design:

- **ESP32 = primary occupier** (always-on, on the vehicle).
- **Guardian phone app = monitor + alarms + evidence log** (and a backup occupier if the
  ESP32 loses power).

## Honest limits

- If the ESP32 loses power (pack fully off / wiring fault), the slot frees — restore power.
- A determined attacker with RF jamming hardware can still force brief disconnects; the ESP32
  minimises the reconnect window but can't make it zero.
- For an absolute guarantee, physically disable/RF-shield the BMS Bluetooth module (hardware),
  with the warranty/finance trade-offs that implies.

> This device turns "best-effort" phone occupation into "near-continuous" occupation. It is the
> single biggest reliability upgrade for the connection-occupation defense.
