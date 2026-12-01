package ro.tracker;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public class TrackerApp {

    static final String BROKER = "tcp://control.aut.utcluj.ro:11188";
    static final String TOPIC_UPDATE  = "ssatr/popescu_teodora/devices/esp32-4bc1ec/commands";
    static final String TOPIC_BOARDED = "ssatr/popescu_teodora/devices/esp32-4bc1ec/boarded";

    // ---- elementele din liste (toString() = textul afișat) ----
    static class Linie {
        int routeId; String text;
        Linie(int routeId, String text) { this.routeId = routeId; this.text = text; }
        public String toString() { return text; }
    }

    static class Sens {
        String tripId; String text; JsonArray stops;
        Sens(String tripId, String text, JsonArray stops) {
            this.tripId = tripId; this.text = text; this.stops = stops;
        }
        public String toString() { return text; }
    }

    static class Statie {
        String nume; double lat; double lon;
        Statie(String nume, double lat, double lon) { this.nume = nume; this.lat = lat; this.lon = lon; }
        public String toString() { return nume; }
    }

    // ---- fereastra ----
    JFrame fereastra = new JFrame("Tracker autobuz");
    JComboBox<Linie>  listaLinii   = new JComboBox<>();
    JComboBox<Sens>   listaSensuri = new JComboBox<>();
    JComboBox<Statie> listaStatii  = new JComboBox<>();
    JButton butonStart = new JButton("Pornește urmărirea");
    JButton butonStop  = new JButton("Oprește");
    JLabel  etichetaDistanta  = new JLabel("-", SwingConstants.CENTER);
    JLabel  etichetaStatus    = new JLabel("Se încarcă liniile...", SwingConstants.CENTER);
    JLabel  etichetaIndicatie = new JLabel(" ", SwingConstants.CENTER);   // ce ai de făcut acum
    PanouAnimatie animatie = new PanouAnimatie();                         // scena cu autobuzul

    // ---- conexiunile din timpul urmăririi ----
    MqttClient mqtt;
    Connection conexiune;
    Channel canal;

    // ---- cerere către API-ul REST ----
    static JsonObject get(String cale) throws Exception {
        HttpRequest cerere = HttpRequest.newBuilder(URI.create(Secrets.URL_APLICATIE + cale))
                .header("X-API-Key", Secrets.CHEIE_API)
                .GET()
                .build();
        HttpResponse<String> raspuns = HttpClient.newHttpClient()
                .send(cerere, HttpResponse.BodyHandlers.ofString());
        if (raspuns.statusCode() != 200) {
            throw new RuntimeException("Eroare " + raspuns.statusCode() + ": " + raspuns.body());
        }
        return JsonParser.parseString(raspuns.body()).getAsJsonObject();
    }

    static boolean are(JsonObject o, String cheie) {
        JsonElement e = o.get(cheie);
        return e != null && !e.isJsonNull();
    }

    // afișează un mesaj în fereastră (se poate apela din orice fir)
    void spune(String text) {
        SwingUtilities.invokeLater(() -> etichetaStatus.setText(text));
    }

    // textul „ce ai de făcut" după cât de aproape e autobuzul
    static String indicatie(long metri) {
        if (metri > 1000) return "Autobuzul e departe. Poți aștepta.";
        if (metri > 500)  return "Autobuzul se apropie. Pregătește-te.";
        if (metri > 200)  return "Încalță-te! Pleacă în curând spre stație.";
        if (metri > 60)   return "Pleacă ACUM spre stație!";
        return "Autobuzul e la stație! Urcă și apasă BOOT pe placă.";
    }

    // ---- construirea ferestrei ----
    void construiesteFereastra() {
        fereastra.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        JPanel formular = new JPanel(new GridLayout(0, 2, 10, 10));
        formular.add(new JLabel("Linia:"));   formular.add(listaLinii);
        formular.add(new JLabel("Sensul:"));  formular.add(listaSensuri);
        formular.add(new JLabel("Stația:"));  formular.add(listaStatii);
        formular.add(butonStart);              formular.add(butonStop);

        etichetaDistanta.setFont(new Font("SansSerif", Font.BOLD, 32));
        etichetaIndicatie.setFont(new Font("SansSerif", Font.BOLD, 16));
        etichetaStatus.setFont(new Font("SansSerif", Font.PLAIN, 13));

        JPanel mijloc = new JPanel(new BorderLayout(5, 5));
        mijloc.add(animatie, BorderLayout.CENTER);
        mijloc.add(etichetaDistanta, BorderLayout.SOUTH);

        JPanel jos = new JPanel(new GridLayout(2, 1, 0, 4));
        jos.add(etichetaIndicatie);
        jos.add(etichetaStatus);

        JPanel continut = new JPanel(new BorderLayout(10, 10));
        continut.setBorder(new EmptyBorder(15, 15, 15, 15));
        continut.add(formular, BorderLayout.NORTH);
        continut.add(mijloc, BorderLayout.CENTER);
        continut.add(jos, BorderLayout.SOUTH);

        fereastra.setContentPane(continut);
        fereastra.setSize(520, 560);
        fereastra.setLocationRelativeTo(null);

        butonStop.setEnabled(false);
        butonStart.setEnabled(false);

        // când alegi altă linie, se încarcă sensurile ei
        listaLinii.addActionListener(e -> incarcaSensuri());
        // când alegi alt sens, se umple lista de stații
        listaSensuri.addActionListener(e -> umpleStatii());

        butonStart.addActionListener(e -> porneste());
        butonStop.addActionListener(e -> {
            animatie.reset();
            etichetaIndicatie.setText(" ");
            opreste("Urmărire oprită.");
        });
    }

    // ---- încărcarea listelor (cererile merg pe un fir separat, ca fereastra să nu înghețe) ----
    void incarcaLinii() {
        new Thread(() -> {
            try {
                JsonArray linii = get("/api/lines").getAsJsonArray("lines");
                Linie[] vector = new Linie[linii.size()];
                for (int i = 0; i < linii.size(); i++) {
                    JsonObject l = linii.get(i).getAsJsonObject();
                    vector[i] = new Linie(l.get("route_id").getAsInt(),
                            l.get("line").getAsString() + " - " + l.get("name").getAsString()
                                    + " (" + l.get("type").getAsString() + ")");
                }
                SwingUtilities.invokeLater(() -> {
                    listaLinii.setModel(new DefaultComboBoxModel<>(vector));
                    etichetaStatus.setText("Alege linia, sensul și stația.");
                    incarcaSensuri();
                });
            } catch (Exception ex) {
                spune("Nu pot încărca liniile: " + ex.getMessage());
            }
        }).start();
    }

    void incarcaSensuri() {
        Linie linie = (Linie) listaLinii.getSelectedItem();
        if (linie == null) return;
        new Thread(() -> {
            try {
                JsonArray sensuri = get("/api/line?route_id=" + linie.routeId).getAsJsonArray("directions");
                Sens[] vector = new Sens[sensuri.size()];
                for (int i = 0; i < sensuri.size(); i++) {
                    JsonObject s = sensuri.get(i).getAsJsonObject();
                    vector[i] = new Sens(s.get("trip_id").getAsString(),
                            "spre " + s.get("headsign").getAsString(),
                            s.getAsJsonArray("stops"));
                }
                SwingUtilities.invokeLater(() -> {
                    listaSensuri.setModel(new DefaultComboBoxModel<>(vector));
                    umpleStatii();
                });
            } catch (Exception ex) {
                spune("Nu pot încărca sensurile: " + ex.getMessage());
            }
        }).start();
    }

    void umpleStatii() {
        Sens sens = (Sens) listaSensuri.getSelectedItem();
        if (sens == null) return;
        Statie[] vector = new Statie[sens.stops.size()];
        for (int i = 0; i < vector.length; i++) {
            JsonObject st = sens.stops.get(i).getAsJsonObject();
            vector[i] = new Statie(st.get("name").getAsString(),
                    st.get("lat").getAsDouble(), st.get("lon").getAsDouble());
        }
        listaStatii.setModel(new DefaultComboBoxModel<>(vector));
        butonStart.setEnabled(vector.length > 0 && conexiune == null);
    }

    // ---- pornirea urmăririi ----
    void porneste() {
        Linie linie = (Linie) listaLinii.getSelectedItem();
        Sens sens = (Sens) listaSensuri.getSelectedItem();
        Statie statie = (Statie) listaStatii.getSelectedItem();
        if (linie == null || sens == null || statie == null) return;

        int routeId = linie.routeId;
        String tripId = sens.tripId;

        // toate stațiile sensului și poziția stației alese în ele
        int pozitieStatie = listaStatii.getSelectedIndex();
        Statie[] toate = new Statie[listaStatii.getItemCount()];
        for (int i = 0; i < toate.length; i++) {
            toate[i] = listaStatii.getItemAt(i);
        }

        // blocăm listele cât timp urmărim
        listaLinii.setEnabled(false);
        listaSensuri.setEnabled(false);
        listaStatii.setEnabled(false);
        butonStart.setEnabled(false);
        butonStop.setEnabled(true);
        etichetaDistanta.setText("...");
        etichetaStatus.setText("Mă conectez...");
        etichetaIndicatie.setText(" ");
        animatie.reset();

        new Thread(() -> {
            try {
                // MQTT: trimitem distanța și ascultăm confirmarea „boarded"
                mqtt = new MqttClient(BROKER, "java-tracker-teodora", new MemoryPersistence());
                mqtt.connect();
                mqtt.subscribe(TOPIC_BOARDED, (topic, mesaj) -> {
                    System.out.println("Primit boarded: " + new String(mesaj.getPayload()));
                    SwingUtilities.invokeLater(() -> {
                        animatie.urca();                                   // pornește animația
                        etichetaIndicatie.setText("Ai urcat! Drum bun.");
                    });
                    opreste("Ai urcat în autobuz! Urmărirea s-a oprit.");
                });

                // RabbitMQ: poziții de vehicule
                ConnectionFactory factory = new ConnectionFactory();
                factory.setHost(Secrets.RABBIT_HOST);
                factory.setPort(Secrets.RABBIT_PORT);
                factory.setUsername(Secrets.RABBIT_USER);
                factory.setPassword(Secrets.RABBIT_PASS);
                conexiune = factory.newConnection();
                canal = conexiune.createChannel();
                canal.exchangeDeclare("cluj.vehicles", "fanout");
                String coada = canal.queueDeclare().getQueue();
                canal.queueBind(coada, "cluj.vehicles", "");

                // pentru fiecare autobuz: [0] = distanța la stație, [1] = momentul primirii (ms)
                Map<Integer, double[]> distante = new HashMap<>();

                canal.basicConsume(coada, true, (tag, mesaj) -> {
                    String text = new String(mesaj.getBody(), StandardCharsets.UTF_8);
                    JsonObject v = JsonParser.parseString(text).getAsJsonObject();

                    // ignorăm vehiculele cu date lipsă, de pe altă linie sau alt sens
                    if (!are(v, "id") || !are(v, "route_id") || !are(v, "trip_id")
                            || !are(v, "lat") || !are(v, "lon")) return;
                    if (v.get("route_id").getAsInt() != routeId) return;
                    if (!v.get("trip_id").getAsString().equals(tripId)) return;

                    int idAutobuz = v.get("id").getAsInt();
                    double vLat = v.get("lat").getAsDouble();
                    double vLon = v.get("lon").getAsDouble();
                    long acum = System.currentTimeMillis();

                    // care e cea mai apropiată stație a sensului de acest autobuz?
                    int pozitie = 0;
                    double celMaiMic = Double.MAX_VALUE;
                    for (int i = 0; i < toate.length; i++) {
                        double x = Distanta.metri(vLat, vLon, toate[i].lat, toate[i].lon);
                        if (x < celMaiMic) { celMaiMic = x; pozitie = i; }
                    }

                    if (pozitie > pozitieStatie) {
                        // autobuzul a trecut deja de stația ta: nu-l mai numărăm
                        distante.remove(idAutobuz);
                    } else {
                        double d = Distanta.metri(vLat, vLon, statie.lat, statie.lon);
                        distante.put(idAutobuz, new double[]{d, acum});
                    }

                    // cele care nu au raportat de 3 minute se scot
                    distante.values().removeIf(x -> acum - x[1] > 180000);
                    if (distante.isEmpty()) {
                        spune("Niciun autobuz nu se mai apropie de stație pe acest sens.");
                        SwingUtilities.invokeLater(() -> animatie.setDistanta(-1));
                        return;
                    }

                    // cel mai apropiat autobuz
                    double minim = Double.MAX_VALUE;
                    for (double[] x : distante.values()) {
                        if (x[0] < minim) minim = x[0];
                    }
                    long rotunjit = Math.round(minim);

                    try {
                        String payload = "{\"distanta_m\":" + rotunjit + "}";
                        mqtt.publish(TOPIC_UPDATE, new MqttMessage(payload.getBytes()));
                        System.out.println("Trimis " + payload);
                    } catch (Exception ex) {
                        spune("Eroare MQTT: " + ex.getMessage());
                    }
                    SwingUtilities.invokeLater(() -> {
                        etichetaDistanta.setText(rotunjit + " m");
                        animatie.setDistanta(rotunjit);
                        etichetaIndicatie.setText(indicatie(rotunjit));
                        etichetaStatus.setText("Urmăresc linia " + linie.text.split(" - ")[0]
                                + ", stația " + statie.nume);
                    });
                }, tag -> { });

                spune("Conectat. Aștept poziții de la autobuze (până la ~1 minut)...");
            } catch (Exception ex) {
                opreste("Eroare la pornire: " + ex.getMessage());
            }
        }).start();
    }

    // ---- oprirea urmăririi (închide conexiunile, deblochează listele) ----
    void opreste(String mesaj) {
        new Thread(() -> {
            try { if (canal != null) canal.close(); } catch (Exception ignored) { }
            try { if (conexiune != null) conexiune.close(); } catch (Exception ignored) { }
            try { if (mqtt != null) { mqtt.disconnect(); mqtt.close(); } } catch (Exception ignored) { }
            canal = null;
            conexiune = null;
            mqtt = null;

            SwingUtilities.invokeLater(() -> {
                listaLinii.setEnabled(true);
                listaSensuri.setEnabled(true);
                listaStatii.setEnabled(true);
                butonStart.setEnabled(listaStatii.getItemCount() > 0);
                butonStop.setEnabled(false);
                etichetaDistanta.setText("-");
                etichetaStatus.setText(mesaj);
            });
        }).start();
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) { }

        SwingUtilities.invokeLater(() -> {
            TrackerApp app = new TrackerApp();
            app.construiesteFereastra();
            app.fereastra.setVisible(true);
            app.incarcaLinii();
        });
    }
}