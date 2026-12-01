# Tema 04 – Tracker personal de autobuz pe ESP32-C3

**Student:** Teodora Popescu (`popescu_teodora`) · **Device:** `esp32-4bc1ec`

## Ce face

Utilizatorul alege într-o aplicație Java (cu interfață grafică) **linia**, **sensul** și **stația** la care așteaptă. Aplicația urmărește în timp real autobuzele CTP Cluj de pe acea linie și calculează cât de departe este cel mai apropiat autobuz care încă vine spre stație. Distanța ajunge pe placa ESP32-C3, unde **LED-ul** clipește tot mai repede pe măsură ce autobuzul se apropie. Când urcă în autobuz, utilizatorul apasă **butonul BOOT**, iar confirmarea ajunge înapoi la aplicația Java, care oprește urmărirea.

Pe scurt: aplicația face calculele (date reale, filtrare, distanță), iar placa este „ecranul" de buzunar (LED) și confirmarea (buton).

## Arhitectura

```mermaid
flowchart LR
    CTP["CTP Cluj live<br/>(serverul cursului)"]

    subgraph JAVA["Aplicația Java (TrackerApp)"]
        UI["Interfață Swing<br/>linie / sens / stație<br/>distanță + animație"]
        CALC["Filtrare + calcul distanță<br/>(haversine)"]
    end

    subgraph BROKER["Broker MQTT<br/>control.aut.utcluj.ro:11188"]
    end

    subgraph ESP["ESP32-C3 (esp32_tracker)"]
        CB["command_received()"]
        UPD["update_task<br/>(aperiodic)"]
        ST[("starea<br/>+ mutex")]
        LED["led_task<br/>(periodic, 50 ms)"]
        ISR["button_isr<br/>(întrerupere BOOT)"]
        BTN["button_task<br/>(sporadic)"]
    end

    CTP -- "REST: /api/lines, /api/line" --> UI
    CTP -- "RabbitMQ: exchange cluj.vehicles<br/>(coadă proprie)" --> CALC
    UI --> CALC
    CALC -- "distanța<br/>.../commands" --> BROKER
    BROKER --> CB
    CB -- "coada update" --> UPD --> ST
    ST --> LED
    ISR -- "coada buton" --> BTN
    ST --> BTN
    BTN -- "boarded<br/>.../boarded" --> BROKER
    BROKER -- "boarded" --> UI
```

Fluxul, pas cu pas:

1. La pornire, aplicația cere liniile (`/api/lines`), apoi sensurile și stațiile liniei alese (`/api/line?route_id=N`), prin API-ul REST, cu cheia în headerul `X-API-Key`.
2. La „Pornește urmărirea", aplicația își creează o **coadă proprie** (temporară) legată de exchange-ul fanout `cluj.vehicles` și primește fiecare poziție nouă de vehicul.
3. Pentru fiecare poziție a unui vehicul de pe linia și sensul alese, aplicația calculează distanța până la stație și alege cel mai apropiat autobuz care încă vine spre stație.
4. Distanța se publică pe MQTT pe topicul de comenzi al plăcii.
5. Placa schimbă ritmul LED-ului după distanță.
6. La apăsarea butonului BOOT, placa publică „boarded". Aplicația îl primește, afișează confirmarea și oprește urmărirea.

## Mesajele MQTT

Broker: `tcp://control.aut.utcluj.ro:11188`. Toate topicurile sunt sub `ssatr/popescu_teodora/`.

| Topic | Direcție | Payload | Când |
|---|---|---|---|
| `ssatr/popescu_teodora/devices/esp32-4bc1ec/commands` | Java → placă | `{"distanta_m":350}` | la fiecare poziție nouă a unui autobuz de pe linia urmărită |
| `ssatr/popescu_teodora/devices/esp32-4bc1ec/boarded` | placă → Java | `{"event":"boarded","distanta_m":42,"ts":1764600000000}` | la apăsarea acceptată a butonului BOOT |

- `distanta_m`: distanța în metri, în linie dreaptă, de la cel mai apropiat autobuz care vine spre stație.
- `ts`: momentul apăsării, în milisecunde de la 1 ianuarie 1970 (UTC), din ceasul plăcii sincronizat prin SNTP.
- Topicul `commands` este cel la care se abonează automat partea de conexiune refolosită din temele 02 și 03 (`connection.cpp`), de aceea distanța este trimisă acolo.

## Aplicația Java

Proiect Maven în `aplicatie-java/`, clasa principală `ro.tracker.TrackerApp`.

| Clasă | Rol |
|---|---|
| `TrackerApp` | fereastra (Swing), încărcarea liniilor și stațiilor din REST, consumatorul RabbitMQ, publicarea MQTT, primirea „boarded" |
| `PanouAnimatie` | scena pixelată: autobuzul se apropie de stație după distanță; la „boarded" omul urcă și autobuzul pleacă |
| `Distanta` | formula haversine: distanța în metri între două puncte GPS |
| `Secrets` | datele de conectare (nu este în repository, vezi mai jos) |

Cum tratează aplicația imperfecțiunile datelor reale:

- **Filtrare după `route_id` și `trip_id`**, nu după numărul liniei (care nu e unic). Vehiculele fără `trip_id`, `lat`, `lon` sau `id` sunt ignorate.
- **Autobuzele care au trecut de stație** nu mai sunt luate în calcul: pentru fiecare autobuz se caută cea mai apropiată stație a sensului; dacă ea este după stația aleasă, autobuzul a trecut deja.
- **Vehicule dispărute:** un autobuz care nu a mai trimis poziții de 3 minute este scos din calcul.
- Dacă niciun autobuz nu mai vine spre stație, aplicația afișează acest lucru.
- Cererile REST și conexiunile rulează pe fire separate, iar interfața se actualizează doar prin `SwingUtilities.invokeLater`, ca fereastra să nu înghețe.

Mesajul afișat utilizatorului:

| Distanță | Mesaj |
|---|---|
| peste 1000 m | Autobuzul e departe. Poți aștepta. |
| 500 – 1000 m | Autobuzul se apropie. Pregătește-te. |
| 200 – 500 m | Încalță-te! Pleacă în curând spre stație. |
| 60 – 200 m | Pleacă ACUM spre stație! |
| sub 60 m | Autobuzul e la stație! Urcă și apasă BOOT pe placă. |

## Taskurile de pe placă

Schița `esp32_tracker/esp32_tracker.ino`. Partea de conexiune (`connection.h`, `connection.cpp`: Wi-Fi, SNTP, MQTT) este refolosită din temele 02 și 03.

| Activitate | Tip | Declanșare | Prioritate | Ce face |
|---|---|---|---|---|
| `command_received()` | callback (taskul clientului MQTT) | mesaj pe `.../commands` | – | extrage distanța din text și o pune în **coada de actualizări** (fără blocare, timeout 0) |
| `update_task` | **aperiodic** | element în coada de actualizări | 6 | scrie distanța în starea comună, cu mutexul luat |
| `led_task` | **periodic**, T = 50 ms | `xTaskDelayUntil` (eliberări la r₀ + kT) | 5 | copiază starea sub mutex și comandă LED-ul |
| `button_isr` | rutină de întrerupere | front descendent pe BOOT (GPIO 9) | – | pune momentul apăsării în **coada butonului** (`xQueueSendFromISR`), nimic altceva |
| `button_task` | **sporadic**, interval minim 1 s | element în coada butonului | 6 | respinge apăsările la mai puțin de 1 s de ultima acceptată (filtrează și bounce-ul); altfel marchează „am urcat" și publică „boarded" |

**De ce așa:**

- Distanța vine când vrea serverul (aproximativ la 20 s, dar neregulat), deci tratarea ei este aperiodică.
- LED-ul are nevoie de un ritm constant ca să clipească uniform, deci un task periodic, cu așteptare absolută.
- Butonul este un eveniment extern: întreruperea doar îl înregistrează (rapid, în IRAM), iar taskul sporadic face restul. Intervalul minim garantează că taskul nu poate fi „inundat" de apăsări.
- Taskurile declanșate de evenimente au prioritatea mai mare decât taskul periodic al LED-ului, ca un mesaj nou sau o apăsare să fie tratate imediat; ele sunt foarte scurte, deci nu întârzie vizibil LED-ul.

**Sincronizare:**

- Starea comună (`distanta`, `boarded`) este protejată de un **mutex**. Mutexul se ține doar cât se citesc/scriu câmpurile; `Serial` și `mqtt_publish()` se apelează după eliberarea lui.
- Între callback-ul MQTT / întrerupere și taskuri se folosesc **cozi**, care copiază datele (callback-ul și ISR-ul nu ating starea direct).
- Mutexul și cozile se creează înainte de `mqtt_start()`, pentru că de acolo pot sosi mesaje.

## LED-ul și butonul

LED-ul albastru de pe placă (GPIO 8, se aprinde pe LOW):

| Stare | LED | Semnificație |
|---|---|---|
| nicio distanță primită încă | stins | nu se urmărește nimic |
| peste 1000 m | clipește încet (0,5 s aprins / 0,5 s stins) | autobuzul e departe |
| 500 – 1000 m | clipește mai repede (0,25 s) | se apropie, pregătește-te |
| 200 – 500 m | clipește repede (0,1 s) | pleacă în curând |
| sub 200 m | aprins continuu | pleacă acum spre stație |
| după confirmarea din buton | stins | ai urcat, urmărirea s-a încheiat |

Butonul BOOT înseamnă **„am urcat în autobuz"**. Apăsarea stinge LED-ul și trimite confirmarea către aplicația Java. O urmărire nouă (o distanță nouă primită) readuce placa în modul de urmărire.

## Cum se rulează

### 1. Datele de conectare (nu sunt în repository)

Creați `aplicatie-java/src/main/java/ro/tracker/Secrets.java` cu datele primite la laborator:

```java
package ro.tracker;

public class Secrets {
    public static final String RABBIT_HOST = "control.aut.utcluj.ro";
    public static final int    RABBIT_PORT = 11156;
    public static final String RABBIT_USER = "...";
    public static final String RABBIT_PASS = "...";
    public static final String URL_APLICATIE = "https://control.aut.utcluj.ro/publictransport";
    public static final String CHEIE_API = "...";
}
```

Fișierul este trecut în `.gitignore`.

### 2. Placa

1. Deschideți `esp32_tracker/esp32_tracker.ino` în Arduino IDE.
2. În `config.h` setați rețeaua Wi-Fi (`WIFI_SSID`, `WIFI_PASSWORD`) și verificați `STUDENT` (`popescu_teodora`).
3. Placa: **ESP32C3 Dev Module**, **USB CDC On Boot: Enabled**, Serial Monitor la 115200.
4. Upload. În Serial Monitor trebuie să apară conectarea la Wi-Fi și la broker.

### 3. Aplicația Java

1. Java 17+, Maven. Deschideți `aplicatie-java/` în IntelliJ (dependențele: Paho MQTT, RabbitMQ amqp-client, Gson, slf4j).
2. Rulați `ro.tracker.TrackerApp`.
3. Alegeți linia, sensul și stația, apoi **Pornește urmărirea**. Primele poziții pot sosi după până la un minut.
4. Când autobuzul e la stație, apăsați **BOOT** pe placă: fereastra afișează „Ai urcat în autobuz!".

### Test fără autobuze reale

Din MQTTX, publicați pe `ssatr/popescu_teodora/devices/esp32-4bc1ec/commands` mesaje ca `{"distanta_m":1500}`, `{"distanta_m":300}`, `{"distanta_m":50}` și urmăriți LED-ul. Abonați-vă la `ssatr/popescu_teodora/devices/esp32-4bc1ec/#` ca să vedeți și mesajul `boarded` la apăsarea butonului.

## Limitări cunoscute

- Distanța este în **linie dreaptă**, nu pe traseu; pe un traseu cu curbe, autobuzul poate fi mai departe decât arată.
- Detectarea „autobuz trecut de stație" folosește cea mai apropiată stație a sensului; pe trasee care trec de două ori prin aceeași zonă poate greși.
- Nu există estimări ale timpului de sosire (sursa nu le oferă), deci mesajele se bazează doar pe distanță; timpul de mers pe jos până la stație nu este configurabil.
- Vehiculele fără `trip_id` sunt ignorate, deci un autobuz care trimite temporar poziții fără sens de mers nu apare până nu îl trimite din nou.
