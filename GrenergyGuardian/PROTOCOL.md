# Grenergy / JBD BMS BLE Protocol — reversed reference

This documents the Bluetooth protocol used by the **BAT-BMS (`com.bms.grenergy`) v1.0.7**
app, reverse-engineered from its own decompiled parser. It is the JBD (Jiabaida) /
"Xiaoxiang" smart-BMS protocol (the app's internal action constant is
`com.jiabaida.xiaoxiang.ble.`).

The Guardian app uses **only** the read path below. It never sends control, switch,
lock, or password commands.

## GATT services / characteristics

The app supports two device families (see `BluetoothClientSingleGrenergy.setUUIDS`):

| Variant | Service | Notify (read) | Write |
|--------|---------|---------------|-------|
| HM-10 style | `0000ffe0-…` | `0000ffe1-…` | `0000ffe1-…` |
| FF00 style  | `0000ff00-…` | `0000ff01-…` | `0000ff02-…` |

Notifications are enabled by writing `01 00` to the CCCD `00002902-…`.

## Frame format

```
Request : DD  A5  <reg>  <len>  <payload...>  <chkHi> <chkLo>  77
Reply   : DD  <reg> <status> <len>  <payload...>  <chkHi> <chkLo>  77
```

* `DD` = start (0xDD), `77` = end (0x77)
* `A5` = read mode, `5A` = write mode
* `status` in a reply: `00` = OK, `80` = error
* **checksum** = `((~(sum(payload) + len + reg)) + 1)` as a 16-bit big-endian value
* total reply length = `len + 7`

**Live-data request (register 0x03), verbatim:** `DD A5 03 00 FF FD 77`

## Basic-info (0x03) payload layout

Offsets into the payload (the bytes between `<len>` and the checksum):

| Offset | Field | Decode |
|-------:|-------|--------|
| 0–1  | Total voltage | `(hi<<8 + lo) / 100` V |
| 2–3  | Current (signed) | `(hi<<8 + lo) / 100` A (negative = discharging) |
| 4–5  | Remaining capacity | `/100` Ah |
| 6–7  | Nominal capacity | `/100` Ah |
| 8–9  | Cycle count | `hi<<8 + lo` |
| 10–11| Production date | `((v>>9)+2000)-((v>>5)&15)-(v&31)` |
| 12–15| Cell balance bitmap | per-cell bits |
| 16–17| **Protection bitmap** | see below |
| 18   | Version | |
| 19   | **RSOC** | state of charge % |
| 20   | **FET status** | bit0 = charge MOSFET, **bit1 = discharge MOSFET** |
| 21   | Cell count | |
| 22   | NTC count | |
| 23…  | Temperatures | 2 bytes each: `((hi*256+lo) - 2731) / 10` °C |

### Protection bitmap (bytes 16 hi, 17 lo) — bit index → meaning

```
0 cell_over_voltage      7 output_low_temp
1 cell_under_voltage     8 charge_over_current
2 pack_over_voltage      9 output_over_current
3 pack_under_voltage    10 discharge_protection
4 charge_over_temp      11 ic_error
5 charge_low_temp       12 SOFTWARE_LOCK_MOS   <-- the remote "lock battery"
6 output_over_temp      13 charge_over_time
```

(For bit `i`: `i < 8` reads byte 17, else byte 16 bit `i-8`.)

## The two signals Guardian watches

* **Discharge cut:** `fetState` bit1 == 0 → the motor loses power.
* **Remote lock:** protection bit 12 (`software_lock_mos`) set → the lender/attacker's
  lock command took effect.

If either occurs **while GPS speed is above walking pace**, Guardian records an
incident (time, GPS, speed, BMS snapshot, and every nearby Bluetooth device with its
signal strength) and raises an alarm.
