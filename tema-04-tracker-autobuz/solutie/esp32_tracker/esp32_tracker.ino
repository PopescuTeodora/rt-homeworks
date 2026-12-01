#include "config.h"
#include "connection.h"

// O actualizare primită de la aplicația Java.
struct Update {
    int distanta;
};

// O apăsare de buton.
struct ButtonPress {
    uint32_t atMs;
};

// Starea comună a plăcii (păzită de mutex).
struct TrackerState {
    int distanta;       // în metri; -1 = nu am primit nimic încă
    bool boarded;       // true după ce utilizatorul a urcat în autobuz
};

TrackerState state;
SemaphoreHandle_t stateMutex;
QueueHandle_t updateQueue;
QueueHandle_t buttonQueue;

const uint32_t BUTTON_MIN_MS = 1000;   // apăsări mai dese de 1 s se resping

// Apelată automat la fiecare mesaj MQTT primit: doar pune distanța în coadă.
void command_received(const char* text) {
    Serial.printf("[mqtt] primit: %s\n", text);

    const char* p = strstr(text, "distanta_m");
    if (p != NULL) {
        p = strchr(p, ':');
        if (p != NULL) {
            Update u;
            u.distanta = atoi(p + 1);
            if (xQueueSend(updateQueue, &u, 0) != pdPASS) {
                Serial.println("[mqtt] coada plina");
            }
        }
    }
}

// Rutina de întrerupere a butonului BOOT: scurtă, doar pune apăsarea în coadă.
void IRAM_ATTR button_isr(void) {
    ButtonPress press;
    press.atMs = xTaskGetTickCountFromISR() * portTICK_PERIOD_MS;

    BaseType_t woken = pdFALSE;
    xQueueSendFromISR(buttonQueue, &press, &woken);
    portYIELD_FROM_ISR(woken);
}

// Task aperiodic: scrie în stare fiecare distanță primită.
void update_task(void* pv) {
    Update u;
    for (;;) {
        xQueueReceive(updateQueue, &u, portMAX_DELAY);

        xSemaphoreTake(stateMutex, portMAX_DELAY);
        state.distanta = u.distanta;
        state.boarded = false;          // o actualizare nouă = urmărire nouă
        xSemaphoreGive(stateMutex);

        Serial.printf("[update] Distanta: %d m\n", u.distanta);
    }
}

// Task sporadic: tratează apăsările butonului.
void button_task(void* pv) {
    ButtonPress p;
    uint32_t lastAccepted = 0;
    bool hasAccepted = false;

    for (;;) {
        xQueueReceive(buttonQueue, &p, portMAX_DELAY);   // așteaptă o apăsare

        // prea devreme față de ultima apăsare acceptată? o respingem
        if (hasAccepted && (p.atMs - lastAccepted) < BUTTON_MIN_MS) {
            Serial.println("[button] apasare respinsa (prea devreme)");
            continue;
        }
        lastAccepted = p.atMs;
        hasAccepted = true;

        // citim distanța și marcăm „am urcat", cu mutexul luat cât mai puțin
        xSemaphoreTake(stateMutex, portMAX_DELAY);
        int d = state.distanta;
        state.boarded = true;
        xSemaphoreGive(stateMutex);

        // publicăm după ce am dat mutexul înapoi
        char msg[96];
        snprintf(msg, sizeof(msg), "{\"event\":\"boarded\",\"distanta_m\":%d,\"ts\":%lld}",
                 d, (long long)epoch_ms());
        mqtt_publish("boarded", msg);
        Serial.printf("[button] am urcat, trimis: %s\n", msg);
    }
}

// Task periodic: la fiecare 50 ms comandă LED-ul după distanță.
void led_task(void* pv) {
    TickType_t last = xTaskGetTickCount();
    int tick = 0;

    for (;;) {
        xSemaphoreTake(stateMutex, portMAX_DELAY);
        int d = state.distanta;
        bool urcat = state.boarded;
        xSemaphoreGive(stateMutex);

               bool aprins;
        if (urcat || d < 0) {
            aprins = false;                     // am urcat sau nicio distanță: stins
        } else if (d > 1000) {
            aprins = false;                     // autobuzul e departe: stins
        } else if (d < 200) {
            aprins = true;                      // aprins continuu
        } else {
            int jumatate;
            if (d > 500)        jumatate = 10;  // 500–1000 m: clipește încet
            else                jumatate = 3;   // 200–500 m: clipește repede
            aprins = (tick / jumatate) % 2 == 0;
        }
        digitalWrite(LED_PIN, aprins ? LOW : HIGH);
        tick++;

        xTaskDelayUntil(&last, pdMS_TO_TICKS(50));
    }
}

void setup() {
    Serial.begin(115200);
    Serial.setTxTimeoutMs(0);
    delay(1000);
    Serial.println("=== tema 04: tracker autobuz ===");

    pinMode(LED_PIN, OUTPUT);
    digitalWrite(LED_PIN, HIGH);
    pinMode(BUTTON_PIN, INPUT_PULLUP);

    wifi_connect();
    time_sync();

    // mutexul și cozile, ÎNAINTE de mqtt_start()
    stateMutex  = xSemaphoreCreateMutex();
    updateQueue = xQueueCreate(8, sizeof(Update));
    buttonQueue = xQueueCreate(8, sizeof(ButtonPress));
    state.distanta = -1;
    state.boarded = false;

    mqtt_start();

    xTaskCreate(update_task, "update", 4096, NULL, 6, NULL);
    xTaskCreate(button_task, "button", 4096, NULL, 6, NULL);
    xTaskCreate(led_task,    "led",    4096, NULL, 5, NULL);
    attachInterrupt(digitalPinToInterrupt(BUTTON_PIN), button_isr, FALLING);
}

void loop() {
    delay(1000);
}