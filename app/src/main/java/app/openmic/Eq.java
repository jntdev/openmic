package app.openmic;

import android.content.SharedPreferences;

/**
 * Égaliseur paramétrique.
 * Ordre de la chaîne : passe-haut (jusqu'à 4 sections) -> 5 bandes -> passe-bas (jusqu'à 4 sections).
 * Les réglages sont écrits par l'interface ; le thread audio relit tout quand {@link #version} change.
 */
final class Eq {

    static final int BANDS = 5;
    static final int CUT_SECTIONS = 4;                   // 48 dB/oct = 4 biquads
    static final int MAX_SECTIONS = CUT_SECTIONS + BANDS + CUT_SECTIONS;

    static final int TYPE_BELL = 0;
    static final int TYPE_LOW_SHELF = 1;
    static final int TYPE_HIGH_SHELF = 2;
    static final int TYPE_NOTCH = 3;
    static final String[] TYPE_NAMES = {"Cloche", "Plateau grave", "Plateau aigu", "Coupe-bande"};

    static final int[] SLOPES = {6, 12, 24, 36, 48};      // dB/oct

    static final float FREQ_MIN = 20f, FREQ_MAX = 20000f;
    static final float GAIN_RANGE = 18f;
    static final float Q_MIN = 0.1f, Q_MAX = 16f;

    /** Filtre coupe-bas ou coupe-haut. */
    static final class Cut {
        boolean on;
        float freq;
        int slope;      // dB/oct, une valeur de SLOPES
        float q;        // résonance, utilisée à 12 dB/oct (au-delà : Butterworth)
    }

    /** Bande paramétrique. */
    static final class Band {
        boolean on;
        int type;
        float freq;
        float gain;
        float q;
    }

    static volatile boolean enabled = true;
    static final Cut hp = new Cut();
    static final Cut lp = new Cut();
    static final Band[] bands = new Band[BANDS];
    static volatile int version = 0;

    static {
        for (int i = 0; i < BANDS; i++) bands[i] = new Band();
        setFlat();
    }

    private Eq() { }

    /** À appeler après chaque modification. */
    static void changed() {
        version++;
    }

    /** Tout à plat : passe-haut 80 Hz 12 dB/oct, passe-bas coupé, bandes à 0 dB. */
    static void setFlat() {
        enabled = true;
        setCut(hp, true, 80f, 12, 0.707f);
        setCut(lp, false, 12000f, 12, 0.707f);
        setBand(bands[0], TYPE_LOW_SHELF, 150f, 0.707f);
        setBand(bands[1], TYPE_BELL, 400f, 1f);
        setBand(bands[2], TYPE_BELL, 1000f, 1f);
        setBand(bands[3], TYPE_BELL, 3000f, 1f);
        setBand(bands[4], TYPE_HIGH_SHELF, 8000f, 0.707f);
        changed();
    }

    private static void setCut(Cut c, boolean on, float f, int slope, float q) {
        c.on = on;
        c.freq = f;
        c.slope = slope;
        c.q = q;
    }

    private static void setBand(Band b, int type, float f, float q) {
        b.on = true;
        b.type = type;
        b.freq = f;
        b.gain = 0f;
        b.q = q;
    }

    // ---------------------------------------------------------------- calcul des filtres

    /** Remplit les MAX_SECTIONS sections (les inutiles passent à l'identité). */
    static void design(double fs, Biquad[] out) {
        if (!enabled) {
            for (Biquad b : out) b.setIdentity();
            return;
        }
        designCut(hp, true, fs, out, 0);
        for (int i = 0; i < BANDS; i++) designBand(bands[i], fs, out[CUT_SECTIONS + i]);
        designCut(lp, false, fs, out, CUT_SECTIONS + BANDS);
    }

    private static void designCut(Cut c, boolean highPass, double fs, Biquad[] out, int start) {
        for (int i = 0; i < CUT_SECTIONS; i++) out[start + i].setIdentity();
        if (!c.on) return;
        double nyq = 0.45 * fs;
        if (!highPass && c.freq >= nyq) return;          // passe-bas au-delà du flux : transparent
        double f = Math.min(c.freq, nyq);
        int order = c.slope / 6;
        if (order == 1) {
            out[start].setFirstOrder(highPass, fs, f);
            return;
        }
        if (order == 2) {
            out[start].setPass(highPass, fs, f, c.q);
            return;
        }
        // Butterworth d'ordre pair : Q_k = 1 / (2 cos((2k-1)·π / 2N))
        int sections = order / 2;
        for (int k = 1; k <= sections; k++) {
            double q = 1.0 / (2.0 * Math.cos((2 * k - 1) * Math.PI / (2.0 * order)));
            out[start + k - 1].setPass(highPass, fs, f, q);
        }
    }

    private static void designBand(Band b, double fs, Biquad out) {
        boolean silent = b.type != TYPE_NOTCH && Math.abs(b.gain) < 0.05;
        if (!b.on || silent || b.freq >= 0.45 * fs) {
            out.setIdentity();
            return;
        }
        switch (b.type) {
            case TYPE_LOW_SHELF:
                out.setShelf(false, fs, b.freq, b.q, b.gain);
                break;
            case TYPE_HIGH_SHELF:
                out.setShelf(true, fs, b.freq, b.q, b.gain);
                break;
            case TYPE_NOTCH:
                out.setNotch(fs, b.freq, b.q);
                break;
            default:
                out.setPeaking(fs, b.freq, b.q, b.gain);
                break;
        }
    }

    /** Réponse totale en dB à la fréquence f. */
    static double responseDb(Biquad[] sections, double f, double fs) {
        double w = 2 * Math.PI * f / fs;
        double db = 0;
        for (Biquad b : sections) db += 20 * Math.log10(Math.max(1e-9, b.magnitude(w)));
        return db;
    }

    // ---------------------------------------------------------------- sauvegarde

    static void load(SharedPreferences p) {
        enabled = p.getBoolean("eq.on", enabled);
        loadCut(p, "hp.", hp);
        loadCut(p, "lp.", lp);
        for (int i = 0; i < BANDS; i++) {
            Band b = bands[i];
            String k = "b" + i + ".";
            b.on = p.getBoolean(k + "on", b.on);
            b.type = p.getInt(k + "type", b.type);
            b.freq = p.getFloat(k + "f", b.freq);
            b.gain = p.getFloat(k + "g", b.gain);
            b.q = p.getFloat(k + "q", b.q);
        }
        changed();
    }

    private static void loadCut(SharedPreferences p, String k, Cut c) {
        c.on = p.getBoolean(k + "on", c.on);
        c.freq = p.getFloat(k + "f", c.freq);
        c.slope = p.getInt(k + "slope", c.slope);
        c.q = p.getFloat(k + "q", c.q);
    }

    static void save(SharedPreferences.Editor e) {
        e.putBoolean("eq.on", enabled);
        saveCut(e, "hp.", hp);
        saveCut(e, "lp.", lp);
        for (int i = 0; i < BANDS; i++) {
            Band b = bands[i];
            String k = "b" + i + ".";
            e.putBoolean(k + "on", b.on)
                    .putInt(k + "type", b.type)
                    .putFloat(k + "f", b.freq)
                    .putFloat(k + "g", b.gain)
                    .putFloat(k + "q", b.q);
        }
    }

    private static void saveCut(SharedPreferences.Editor e, String k, Cut c) {
        e.putBoolean(k + "on", c.on)
                .putFloat(k + "f", c.freq)
                .putInt(k + "slope", c.slope)
                .putFloat(k + "q", c.q);
    }

    // ---------------------------------------------------------------- biquad

    /** Biquad (formules RBJ), double précision, forme directe II transposée, réglable à chaud. */
    static final class Biquad {
        private double b0 = 1, b1, b2, a1, a2;
        private double z1, z2;

        private void set(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
            b0 = nb0 / na0;
            b1 = nb1 / na0;
            b2 = nb2 / na0;
            a1 = na1 / na0;
            a2 = na2 / na0;
        }

        void setIdentity() {
            b0 = 1;
            b1 = b2 = a1 = a2 = 0;
        }

        void setFirstOrder(boolean highPass, double fs, double f0) {
            double k = Math.tan(Math.PI * f0 / fs);
            if (highPass) {
                set(1, -1, 0, 1 + k, k - 1, 0);
            } else {
                set(k, k, 0, 1 + k, k - 1, 0);
            }
        }

        void setPass(boolean highPass, double fs, double f0, double q) {
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            if (highPass) {
                set((1 + cs) / 2, -(1 + cs), (1 + cs) / 2, 1 + alpha, -2 * cs, 1 - alpha);
            } else {
                set((1 - cs) / 2, 1 - cs, (1 - cs) / 2, 1 + alpha, -2 * cs, 1 - alpha);
            }
        }

        void setPeaking(double fs, double f0, double q, double dbGain) {
            double a = Math.pow(10, dbGain / 40.0);
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            set(1 + alpha * a, -2 * cs, 1 - alpha * a, 1 + alpha / a, -2 * cs, 1 - alpha / a);
        }

        void setShelf(boolean high, double fs, double f0, double q, double dbGain) {
            double a = Math.pow(10, dbGain / 40.0);
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            double sa = 2 * Math.sqrt(a) * alpha;
            if (high) {
                set(a * ((a + 1) + (a - 1) * cs + sa),
                        -2 * a * ((a - 1) + (a + 1) * cs),
                        a * ((a + 1) + (a - 1) * cs - sa),
                        (a + 1) - (a - 1) * cs + sa,
                        2 * ((a - 1) - (a + 1) * cs),
                        (a + 1) - (a - 1) * cs - sa);
            } else {
                set(a * ((a + 1) - (a - 1) * cs + sa),
                        2 * a * ((a - 1) - (a + 1) * cs),
                        a * ((a + 1) - (a - 1) * cs - sa),
                        (a + 1) + (a - 1) * cs + sa,
                        -2 * ((a - 1) + (a + 1) * cs),
                        (a + 1) + (a - 1) * cs - sa);
            }
        }

        void setNotch(double fs, double f0, double q) {
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            set(1, -2 * cs, 1, 1 + alpha, -2 * cs, 1 - alpha);
        }

        double process(double x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }

        /** |H(e^jw)| */
        double magnitude(double w) {
            double c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
            double nr = b0 + b1 * c1 + b2 * c2, ni = -(b1 * s1 + b2 * s2);
            double dr = 1 + a1 * c1 + a2 * c2, di = -(a1 * s1 + a2 * s2);
            return Math.sqrt((nr * nr + ni * ni) / (dr * dr + di * di));
        }
    }
}
