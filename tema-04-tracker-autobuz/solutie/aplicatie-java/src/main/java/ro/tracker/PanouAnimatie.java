package ro.tracker;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

// Scena pixelată: stația, omul care așteaptă și autobuzul care se apropie.
// Se desenează pe o imagine mică (160 x 64 de „pixeli") care apoi se mărește,
// de aceea arată pixelat.
public class PanouAnimatie extends JPanel {

    static final int W = 160;          // lățimea scenei, în pixeli
    static final int H = 64;           // înălțimea scenei
    static final double STOP_X = 80;   // unde se oprește autobuzul (marginea lui stângă)
    static final double OM_X = 122;    // unde așteaptă omul
    static final double USA_X = 112;   // unde trebuie să ajungă omul ca să intre pe ușă
    static final double DEPARTE_X = -50;   // autobuzul „în afara ecranului", la stânga

    // starea animației
    double distanta = -1;      // în metri; -1 = nu avem încă nicio distanță
    double busX = DEPARTE_X;
    double omX = OM_X;
    boolean omVizibil = true;
    int etapa = 0;             // 0 = urmărire, 1 = autobuzul vine la stație,
    // 2 = omul merge la ușă, 3 = pauză, 4 = pleacă, 5 = gata,
    // 6 = autobuzul a trecut fără tine și pleacă spre dreapta
    int pauza = 0;
    int tick = 0;
    double norX = 20;          // poziția norului

    final BufferedImage imagine = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);

    public PanouAnimatie() {
        setPreferredSize(new Dimension(480, 192));
        new Timer(30, e -> {
            pas();
            repaint();
        }).start();
    }

    // ---- comenzi din aplicație ----
    public void setDistanta(double metri) {
        distanta = metri;
    }

    public void urca() {            // utilizatorul a apăsat BOOT
        if (etapa == 6) busX = DEPARTE_X;      // autobuzul care pleca: vine altul din stânga
        if (etapa == 0 || etapa == 6) etapa = 1;
    }

    public void reset() {           // urmărire nouă
        distanta = -1;
        busX = DEPARTE_X;
        omX = OM_X;
        omVizibil = true;
        etapa = 0;
    }

    // ---- mișcarea (se apelează la fiecare 30 ms) ----
    void pas() {
        tick++;
        norX += 0.05;
        if (norX > W + 20) norX = -30;

        switch (etapa) {
            case 0: {
                double tinta = DEPARTE_X;
                if (distanta >= 0) {
                    double apropiere = 1 - Math.min(distanta, 1000) / 1000.0;   // 0 = departe, 1 = la stație
                    tinta = DEPARTE_X + (STOP_X - DEPARTE_X) * apropiere;
                }
                if (tinta < busX - 15 && busX > DEPARTE_X + 5) {
                    // ținta a sărit mult înapoi: autobuzul a trecut de stație (sau
                    // urmărim altul, mai departe). Nu-l mai întoarcem: pleacă spre dreapta.
                    etapa = 6;
                } else {
                    busX += (tinta - busX) * 0.1;   // se mișcă lin spre țintă
                }
                break;
            }
            case 1:
                busX += (STOP_X - busX) * 0.08;
                if (Math.abs(busX - STOP_X) < 1) { busX = STOP_X; etapa = 2; }
                break;
            case 2:
                if (omX > USA_X) omX -= 0.7;
                else { omVizibil = false; pauza = 25; etapa = 3; }
                break;
            case 3:
                if (--pauza <= 0) etapa = 4;
                break;
            case 4:
                busX += 2.2;
                if (busX > W + 5) etapa = 5;
                break;
            case 6:
                busX += 2.2;
                if (busX > W + 5) {           // a ieșit din ecran: următorul vine din stânga
                    busX = DEPARTE_X;
                    etapa = 0;
                }
                break;
            default:
                break;
        }
    }

    boolean seMisca() {
        return etapa == 4 || etapa == 6 || etapa == 1
                || (etapa == 0 && distanta >= 0 && busX < STOP_X - 1);
    }

    // ---- desenarea ----
    void dreptunghi(Graphics2D g, Color c, double x, double y, int w, int h) {
        g.setColor(c);
        g.fillRect((int) Math.round(x), (int) Math.round(y), w, h);
    }

    void deseneazaScena() {
        Graphics2D g = imagine.createGraphics();

        // cer
        dreptunghi(g, new Color(150, 205, 240), 0, 0, W, 40);
        // nor
        Color nor = new Color(240, 248, 255);
        dreptunghi(g, nor, norX, 6, 14, 3);
        dreptunghi(g, nor, norX + 3, 4, 8, 3);
        dreptunghi(g, nor, norX + 9, 7, 8, 2);
        // clădiri în fundal
        Color cl1 = new Color(120, 130, 150), cl2 = new Color(95, 105, 125);
        dreptunghi(g, cl1, 4, 18, 18, 22);
        dreptunghi(g, cl2, 24, 12, 14, 28);
        dreptunghi(g, cl1, 40, 20, 20, 20);
        dreptunghi(g, cl2, 62, 15, 16, 25);
        dreptunghi(g, cl1, 80, 22, 18, 18);
        Color geam = new Color(245, 220, 120);
        for (int i = 0; i < 4; i++) {
            dreptunghi(g, geam, 7 + i * 4, 22, 2, 2);
            dreptunghi(g, geam, 27 + (i % 2) * 5, 16 + (i / 2) * 6, 2, 2);
            dreptunghi(g, geam, 44 + i * 4, 24, 2, 2);
        }
        // trotuar și drum
        dreptunghi(g, new Color(190, 190, 195), 0, 40, W, 4);
        dreptunghi(g, new Color(150, 150, 155), 0, 43, W, 1);
        dreptunghi(g, new Color(70, 72, 82), 0, 44, W, 20);
        Color linie = new Color(230, 230, 120);
        for (int x = 0; x < W; x += 16) dreptunghi(g, linie, x, 58, 8, 1);

        // stația: stâlp și indicator
        dreptunghi(g, new Color(90, 90, 95), 134, 24, 1, 16);
        dreptunghi(g, new Color(40, 90, 200), 130, 21, 9, 6);
        dreptunghi(g, Color.WHITE, 133, 22, 3, 4);
        dreptunghi(g, new Color(40, 90, 200), 134, 23, 1, 2);

        // omul
        if (omVizibil) {
            boolean merge = etapa == 2;
            int pas = merge ? (tick / 5) % 2 : 0;
            int ox = (int) Math.round(omX);
            dreptunghi(g, new Color(235, 190, 150), ox, 27, 4, 4);          // cap
            dreptunghi(g, new Color(80, 50, 30), ox, 26, 4, 2);             // păr
            dreptunghi(g, new Color(200, 60, 120), ox, 31, 4, 5);           // corp
            dreptunghi(g, new Color(40, 40, 70), ox + pas, 36, 2, 4);       // picior
            dreptunghi(g, new Color(40, 40, 70), ox + 2 - pas, 36, 2, 4);   // picior
        }

        // autobuzul
        deseneazaBus(g);

        g.dispose();
    }

    void deseneazaBus(Graphics2D g) {
        if (busX > W + 2 || busX < -42) return;
        int bx = (int) Math.round(busX);
        int by = 29 + (seMisca() && (tick / 6) % 2 == 0 ? 1 : 0);   // se clatină puțin când merge

        dreptunghi(g, new Color(240, 165, 30), bx, by, 40, 15);          // caroserie
        dreptunghi(g, new Color(200, 115, 20), bx, by, 40, 2);           // acoperiș
        dreptunghi(g, new Color(200, 115, 20), bx, by + 12, 40, 2);      // bandă jos
        Color geam = new Color(170, 220, 240);
        for (int i = 0; i < 4; i++) dreptunghi(g, geam, bx + 3 + i * 7, by + 4, 5, 5);   // geamuri
        dreptunghi(g, new Color(60, 70, 85), bx + 31, by + 3, 6, 11);    // ușa (ramă)
        dreptunghi(g, new Color(150, 200, 220), bx + 32, by + 4, 4, 9);  // ușa (geam)
        dreptunghi(g, geam, bx + 37, by + 4, 3, 5);                      // parbriz
        dreptunghi(g, new Color(255, 240, 150), bx + 38, by + 11, 2, 2); // far

        // roți
        int[] roti = {bx + 6, bx + 28};
        for (int rx : roti) {
            int ry = by + 11;
            dreptunghi(g, new Color(30, 30, 35), rx + 1, ry, 3, 5);
            dreptunghi(g, new Color(30, 30, 35), rx, ry + 1, 5, 3);
            int hub = seMisca() ? (tick / 3) % 2 : 0;
            dreptunghi(g, new Color(170, 170, 175), rx + 2, ry + 1 + hub * 2, 1, 1);
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        deseneazaScena();

        int scara = Math.max(1, Math.min(getWidth() / W, getHeight() / H));
        int w = W * scara, h = H * scara;
        int x = (getWidth() - w) / 2, y = (getHeight() - h) / 2;
        g.drawImage(imagine, x, y, w, h, null);   // mărire fără netezire = look pixelat
    }
}