/*
 * Rickshaw Guardian — ESP32 Dedicated BLE Occupier
 * ------------------------------------------------------------
 * Purpose: a tiny always-on device, wired to the rickshaw's power, that holds the ONE
 * Bluetooth connection slot of the JBD/Xiaoxiang BMS 24/7. While it holds the slot, an
 * attacker's phone cannot connect and therefore cannot send the remote "lock" /
 * discharge-off command. Unlike a phone, the ESP32 has no Doze, no OEM task-killer, and
 * no user swiping it away — so occupation is near-continuous (~99.9%).
 *
 * It is READ-ONLY: it only holds the link and reads live status. It never writes any
 * control/lock/password command.
 *
 * Library: NimBLE-Arduino (Arduino IDE → Library Manager → "NimBLE-Arduino" by h2zero).
 * Board:   any ESP32 (ESP32-WROOM dev board is fine).
 *
 * SET THIS: put your battery's Bluetooth MAC below (find it with the phone app's scan,
 * or the nRF Connect app). Format: "AA:BB:CC:DD:EE:FF".
 */

#include <NimBLEDevice.h>

// ======= CONFIG =======
static const char* TARGET_MAC = "AA:BB:CC:DD:EE:FF";   // <-- CHANGE to your BMS MAC
static const int   LED_PIN    = 2;                     // onboard LED on most ESP32 boards
static const uint32_t KEEPALIVE_MS = 1000;             // poll interval to keep the link busy
// ======================

// JBD service/characteristic variants (matches the BAT-BMS app)
static NimBLEUUID SVC_A((uint16_t)0xFFE0), CHR_A((uint16_t)0xFFE1);           // notify+write
static NimBLEUUID SVC_B((uint16_t)0xFF00), CHR_B_NOTIFY((uint16_t)0xFF01), CHR_B_WRITE((uint16_t)0xFF02);

// "Read basic info" (register 0x03): DD A5 03 00 FF FD 77
static const uint8_t REQ_BASIC_INFO[] = {0xDD, 0xA5, 0x03, 0x00, 0xFF, 0xFD, 0x77};

static NimBLEClient*         pClient   = nullptr;
static NimBLERemoteCharacteristic* writeChr  = nullptr;
static volatile bool         connected = false;
static uint32_t              lastKeepAlive = 0;
static uint32_t              lastBlink = 0;
static uint32_t              dropCount = 0;

// ---- parse the 0x03 notify just enough to print discharge state (read-only) ----
static void onNotify(NimBLERemoteCharacteristic* c, uint8_t* data, size_t len, bool isNotify) {
  // frame: DD 03 00 <len> <payload...> <chk2> 77 ; payload[20] bit1 = discharge MOSFET
  if (len < 7 || data[0] != 0xDD || data[1] != 0x03) return;
  uint8_t plen = data[3];
  if ((size_t)(plen + 7) > len) return;
  const uint8_t* p = &data[4];
  if (plen < 21) return;
  bool dischargeOn = (p[20] & 0x02) != 0;
  int soc = p[19];
  Serial.printf("[BMS] SOC=%d%%  discharge=%s\n", soc, dischargeOn ? "ON" : "OFF <-- CUT!");
}

class ClientCB : public NimBLEClientCallbacks {
  void onConnect(NimBLEClient* c) override {
    connected = true;
    Serial.println("[OCCUPIER] Connected — slot HELD. Attacker cannot connect.");
  }
  void onDisconnect(NimBLEClient* c, int reason) override {
    connected = false;
    writeChr = nullptr;
    dropCount++;
    Serial.printf("[OCCUPIER] Disconnected (reason %d). Re-taking slot immediately… drops=%u\n",
                  reason, dropCount);
  }
};

static bool subscribeAndArm(NimBLEClient* c) {
  // Try FFE0/FFE1 first, then FF00/FF01+FF02.
  NimBLERemoteService* svc = c->getService(SVC_A);
  if (svc) {
    NimBLERemoteCharacteristic* ch = svc->getCharacteristic(CHR_A);
    if (ch) {
      writeChr = ch;
      if (ch->canNotify()) ch->subscribe(true, onNotify);
      return true;
    }
  }
  svc = c->getService(SVC_B);
  if (svc) {
    NimBLERemoteCharacteristic* n = svc->getCharacteristic(CHR_B_NOTIFY);
    NimBLERemoteCharacteristic* w = svc->getCharacteristic(CHR_B_WRITE);
    if (n && w) {
      writeChr = w;
      if (n->canNotify()) n->subscribe(true, onNotify);
      return true;
    }
  }
  return false;
}

static bool connectToBMS() {
  if (!pClient) {
    pClient = NimBLEDevice::createClient();
    pClient->setClientCallbacks(new ClientCB(), false);
    // stable, responsive link: ~15-30ms interval, 0 latency, ~2s supervision timeout
    pClient->setConnectionParams(12, 24, 0, 200);
    pClient->setConnectTimeout(5);
  }
  NimBLEAddress addr(TARGET_MAC, BLE_ADDR_PUBLIC);
  Serial.printf("[OCCUPIER] Connecting to %s …\n", TARGET_MAC);
  if (!pClient->connect(addr)) {
    // try random address type too (some modules advertise as random)
    NimBLEAddress addrR(TARGET_MAC, BLE_ADDR_RANDOM);
    if (!pClient->connect(addrR)) return false;
  }
  if (!subscribeAndArm(pClient)) { pClient->disconnect(); return false; }
  return true;
}

void setup() {
  Serial.begin(115200);
  pinMode(LED_PIN, OUTPUT);
  Serial.println("\nRickshaw Guardian — ESP32 Occupier starting");
  NimBLEDevice::init("GuardianOccupier");
  NimBLEDevice::setPower(ESP_PWR_LVL_P9);   // max TX power = better link margin vs interference
}

void loop() {
  if (!connected) {
    digitalWrite(LED_PIN, (millis() - lastBlink > 150) ? !digitalRead(LED_PIN) : digitalRead(LED_PIN));
    if (millis() - lastBlink > 150) lastBlink = millis();     // fast blink = searching
    if (connectToBMS()) {
      digitalWrite(LED_PIN, HIGH);                            // solid = holding the slot
    } else {
      delay(400);                                             // brief settle, then retry hard
    }
  } else {
    digitalWrite(LED_PIN, HIGH);
    if (millis() - lastKeepAlive > KEEPALIVE_MS) {
      lastKeepAlive = millis();
      if (writeChr) writeChr->writeValue((uint8_t*)REQ_BASIC_INFO, sizeof(REQ_BASIC_INFO), false);
    }
  }
  delay(20);
}
