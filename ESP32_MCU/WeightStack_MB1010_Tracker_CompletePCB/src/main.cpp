#include <Arduino.h>
#include "mb1010.h"
#include "mb1010_states.h"
#include "ble_tracker.h"
#include "ble_packet.h"

// CompletePCB V1.3: MB1010 on J5 -> pin 1 3V3 (V+), pin 2 SDA (PW), pin 4 GND
#define SONAR_PIN 0   // GPIO0 = SDA net on the PCB, no pull-up on it

// serial: PWR,state   (every 5 s and on change: on battery / charging / charged)
// BQ24073 status pins, both active low, 10k pull-ups on the PCB
const uint8_t CHG_PIN   = 3;   // low = charging
const uint8_t PGOOD_PIN = 4;   // low = USB power present
const uint32_t PWR_PRINT_INTERVAL_MS = 5000;
int lastPowerState = -1;       // -1 = print on boot
uint32_t lastPowerPrintMs = 0;

void printPower() {
  bool usb = digitalRead(PGOOD_PIN) == LOW;
  bool charging = digitalRead(CHG_PIN) == LOW;
  int state = !usb ? 0 : (charging ? 1 : 2);   // CHG means nothing without USB power
  if (state == lastPowerState && millis() - lastPowerPrintMs < PWR_PRINT_INTERVAL_MS) return;
  lastPowerState = state;
  lastPowerPrintMs = millis();

  const char *names[] = {"on battery", "charging", "charged"};
  Serial.printf("PWR,%s\n", names[state]);
}

StateMachine m;
sensor s;
data d;

int start_time;
int top_time;
int end_time;
int timer;

int current_time;
int last_time_moved;

float actual_distance = 0;
float precedent_distance = 0;
float start_distance = 0;

float topdistance = 0;
float bottom_distance = MAXFLOAT;
float refdistance = 0 ;

bool isMoving = 0; 
bool isLowering = 0;
bool isLifting = 0;

int samples_move = 0;
int samples_lift = 0;
int samples_lower = 0;

bool isSubscribed = 0;

// Send the rep as soon as the weight is back at the bottom, not when the next rep starts
// (or 5 s of stillness for the last rep, which the sonar noise kept pushing back to ~30 s)
const int BOTTOM_STALL_SAMPLES = 8;     // ~0.4 s with no new lowest point = stopped at the bottom
const float BOTTOM_NEAR_FRACTION = 0.25f; // bottom within 25% of the ROM from the start height
int bottom_stall = 0;
bool repSent = false;                   // this rep was already sent, don't send it again

uint16_t bleSeq = 0;
int lastSentState = -1;   // -1 = send state on subscribe

uint32_t bleTimeMs() {
  return millis() - timer;
}

void sendRep() {
  RepPacket p = ble_buildRepPacket(bleSeq, bleTimeMs(), d.rep_count, d.valid_rep,
                                   m.getState(), d.ROM, d.lift_time, d.lower_time);
  if (ble_send(p)) {
    ble_printPacket(p);
    bleSeq++;
  }
}

// Fills in this rep's numbers, counts it and sends it
void finishRep() {
  setROM(topdistance, bottom_distance, d);   //ROM. (top-bottom)
  setTimeLower(end_time, top_time, d);
  Updaterep_counts(topdistance, refdistance, d); //verify rep, countrep++
  setCurrentTime(current_time, timer, d);
  printdata(d);
  sendRep();
  repSent = true;
}

void sendStateIfChanged() {
  int state = m.getState();
  if (state == lastSentState) return;

  StatePacket p = ble_buildStatePacket(bleSeq, bleTimeMs(), state);
  if (ble_send(p)) {
    ble_printPacket(p);
    bleSeq++;
    lastSentState = state;
  }
}

void setup() {
  Serial.begin(115200);
  delay(3000);

  pinMode(CHG_PIN, INPUT);
  pinMode(PGOOD_PIN, INPUT);
  printPower();

  initializeSensor(SONAR_PIN);
  Serial.printf("MB1010 sonar initialized\n");
  
  readPulse(SONAR_PIN, s);
  setDistance(s);
  actual_distance = s.distanceCm; 
  start_distance = actual_distance;
  m.setState(IDLE);

  ble_begin();
}


void loop() {
  printPower();

  readPulse(SONAR_PIN, s);
  setDistance(s);

  precedent_distance = actual_distance;
  actual_distance = s.distanceCm;
  current_time = millis();

  // reset timer and sequence on subscribe
    if(ble_isSubscribed() && !isSubscribed) {
      timer = millis();
      bleSeq = 0;
      lastSentState = -1;
      isSubscribed = 1;
      Serial.println("BLE: phone subscribed, timer reset");
      m.setState(IDLE);
    }
    else if(!ble_isSubscribed()){
      isSubscribed = 0;
    }

  //Check if sensor moving
  if (actual_distance + 1.5f >= precedent_distance && actual_distance - 1.5f <= precedent_distance){
    if (samples_move < 15) {
      samples_move++;
    }
    else if(samples_move == 15){
      isMoving = 0;
    }
  }
  else {
    samples_move = 0;
    isMoving = 1;
    last_time_moved = millis();
  }
  

  //Check if sensor going down
  if (actual_distance < precedent_distance){
    if (samples_lower < 5)
      samples_lower++;
    else if (samples_lower == 5)
      isLowering = 1;
  }
  else if (actual_distance > precedent_distance) {
    samples_lower = 0;
    isLowering = 0;
  }


  //Check if sensor going up
  if (actual_distance > precedent_distance){
    if(samples_lift < 5) {
      samples_lift++;
    }
    else if (samples_lift == 5) {
      isLifting = 1;
    }
  }
  else if (actual_distance < precedent_distance){
    samples_lift = 0;
    isLifting = 0;
  }
  

  switch (m.getState()) {
    case IDLE: //if for x samples no movement, save start dstance
      if(!isMoving && !isLifting && !isLowering){  
        start_distance = actual_distance; //Lowest Point. When Plates are down. Still
      }
      start_time = millis();
      d.rep_count = 0;
      
      if ( (start_distance + 5.0f) <= actual_distance){
          m.setState(START);
          start_distance = actual_distance;
      }

      break;

    case START:
      if (!isMoving && !isLifting && !isLowering) {
        m.setState(IDLE);
      }
      if (actual_distance >= ( start_distance + 10.0f)){
        m.setState(LIFT);
        sendStateIfChanged();
      }

      break;

    case LIFT:
      if (topdistance < actual_distance){
        topdistance = actual_distance;
        top_time = millis();
      }

      if (isLowering) {
        if (d.rep_count < 3) {
          if (refdistance < topdistance) {
            refdistance = topdistance;
          }
        }
        if (d.rep_count < 1) {
          end_time = start_time;
        }
        setTimeLift(top_time, end_time, d); //Lift Time, Lower Time
        m.setState(LOWER);
        repSent = false;
        bottom_stall = 0;
      }
      else if(!isMoving && !isLifting){ 
        if((last_time_moved + 7000) <= current_time ) {
          m.setState(IDLE);
          sendStateIfChanged();

          //initialize for idle state
          topdistance = 0;
          bottom_distance = MAXFLOAT; 
          refdistance = 0;
          start_distance = 0;
          clearData(d);
        }
      }

      break;

    case LOWER:
      if (bottom_distance > actual_distance) {
        end_time = millis();
        bottom_distance = actual_distance;
        bottom_stall = 0;
      }
      else {
        bottom_stall++;
      }

      // Stopped near the bottom: the rep is complete, send it now
      if (!repSent && bottom_stall >= BOTTOM_STALL_SAMPLES &&
          bottom_distance - start_distance <= BOTTOM_NEAR_FRACTION * (topdistance - start_distance)) {
        finishRep();
      }

      if(isLifting){
        // touch-and-go rep that never stopped at the bottom: send it now
        if (!repSent) finishRep();

        //initialize for lifting state
        topdistance = 0;
        bottom_distance = MAXFLOAT;
        m.setState(LIFT);
      }
      else if(!isMoving && !isLowering) {
        if((last_time_moved + 5000) <= current_time ) {
          // rep first: the app ends the set on IDLE and ignores anything after it
          if (!repSent) finishRep();
          m.setState(IDLE);
          sendStateIfChanged();

          //initialize for idle state
          topdistance = 0;
          bottom_distance = MAXFLOAT; 
          refdistance = 0;
          start_distance = 0;
          clearData(d);
        }
      }
      break;
  }

  sendStateIfChanged();
}