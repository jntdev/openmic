package app.openmic;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.Process;

/**
 * Capte le micro intégré du téléphone et le rejoue en direct sur le casque.
 * Chaîne : micro -> filtres (passe-haut, mode voix) -> atténuation du souffle
 *          -> gain -> limiteur (protège les oreilles) -> casque.
 */
final class AudioEngine {

    interface Listener {
        void onEngineStopped(String reason);
    }

    static final int SAMPLE_RATE = 48000;
    static final int MAX_GAIN_DB = 30;
    private static final int FRAMES = 256;            // ~5 ms par bloc
    private static final float CEILING = 0.70f;       // ~ -3 dBFS, plafond du limiteur

    // Réglages en direct (écrits par l'interface, lus par le thread audio)
    static volatile float gainDb = 12f;
    static volatile boolean voiceMode = true;
    static volatile boolean noiseReduction = false;

    // État exposé à l'interface
    static volatile float level = 0f;                 // crête de sortie, 0..1
    static volatile boolean nsAvailable = NoiseSuppressor.isAvailable();
    static volatile String status = "";

    private final Context ctx;
    private final Listener listener;
    private volatile boolean stopRequested;
    private Thread thread;

    AudioEngine(Context ctx, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.listener = listener;
    }

    void start() {
        if (thread != null) return;
        stopRequested = false;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                String reason = loop();
                level = 0f;
                if (!stopRequested && listener != null) listener.onEngineStopped(reason);
            }
        }, "OpenMicAudio");
        thread.start();
    }

    void stop() {
        stopRequested = true;
        Thread t = thread;
        thread = null;
        if (t != null) {
            try {
                t.join(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        level = 0f;
    }

    // ---------------------------------------------------------------- périphériques

    static boolean isHeadphone(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
                return true;
            default:
                break;
        }
        if (Build.VERSION.SDK_INT >= 28 && type == AudioDeviceInfo.TYPE_HEARING_AID) return true;
        if (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) return true;
        return false;
    }

    /** Premier casque de sortie connecté (Bluetooth en priorité), ou null. */
    static AudioDeviceInfo findHeadphones(AudioManager am) {
        AudioDeviceInfo fallback = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (!isHeadphone(d.getType())) continue;
            int t = d.getType();
            boolean bluetooth = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET);
            if (bluetooth) return d;
            if (fallback == null) fallback = d;
        }
        return fallback;
    }

    static String describe(AudioDeviceInfo d) {
        CharSequence name = d.getProductName();
        String kind;
        int t = d.getType();
        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET)) {
            kind = "Bluetooth";
        } else if (t == AudioDeviceInfo.TYPE_USB_HEADSET) {
            kind = "USB";
        } else if (Build.VERSION.SDK_INT >= 28 && t == AudioDeviceInfo.TYPE_HEARING_AID) {
            kind = "Appareil auditif";
        } else {
            kind = "Filaire";
        }
        String n = name == null ? "" : name.toString().trim();
        if (n.isEmpty() || n.equalsIgnoreCase(Build.MODEL)) return kind;
        return n + " (" + kind + ")";
    }

    private static AudioDeviceInfo findBuiltinMic(AudioManager am) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) return d;
        }
        return null;
    }

    // ---------------------------------------------------------------- boucle audio

    /** Tourne jusqu'à l'arrêt ; renvoie la raison en cas d'échec (ou null). */
    private String loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);

        int minRec = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int minPlay = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minRec <= 0 || minPlay <= 0) return fail("Format audio non pris en charge par ce téléphone.");

        AudioRecord rec = null;
        AudioTrack track = null;
        NoiseSuppressor ns = null;
        try {
            rec = new AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minRec * 2, FRAMES * 2 * 4))
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                return fail("Micro indisponible (une autre app l'utilise peut-être).");
            }
            // Toujours le micro du téléphone, jamais celui du casque (qui ferait
            // basculer le Bluetooth en mode « appel », mono et de mauvaise qualité).
            AudioDeviceInfo mic = findBuiltinMic(am);
            if (mic != null) rec.setPreferredDevice(mic);

            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(minPlay, FRAMES * 2 * 2))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                return fail("Impossible d'ouvrir la sortie audio.");
            }
            AudioDeviceInfo out = findHeadphones(am);
            if (out == null) return fail("Casque déconnecté.");
            track.setPreferredDevice(out);

            if (NoiseSuppressor.isAvailable()) {
                try {
                    ns = NoiseSuppressor.create(rec.getAudioSessionId());
                } catch (RuntimeException ignored) {
                    ns = null;
                }
            }
            nsAvailable = ns != null;

            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                return fail("Le micro n'a pas démarré (une autre app l'utilise peut-être).");
            }
            track.play();
            status = "";
            process(rec, track, ns);
            return null;
        } catch (SecurityException e) {
            return fail("Autorisation micro refusée.");
        } catch (RuntimeException e) {
            return fail("Erreur audio : " + e.getMessage());
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (RuntimeException ignored) { }
                rec.release();
            }
            if (track != null) {
                try { track.pause(); track.flush(); track.stop(); } catch (RuntimeException ignored) { }
                track.release();
            }
            if (ns != null) ns.release();
        }
    }

    private static String fail(String msg) {
        status = msg;
        return msg;
    }

    private void process(AudioRecord rec, AudioTrack track, NoiseSuppressor ns) {
        final short[] in = new short[FRAMES];
        final short[] out = new short[FRAMES];

        // Filtres « bruts » : on enlève juste le grondement et le souffle de manipulation.
        Biquad rumble = Biquad.highPass(SAMPLE_RATE, 80, 0.707);
        // Filtres « voix » : grave coupé plus haut, présence renforcée, aigus doux.
        Biquad voiceHp = Biquad.highPass(SAMPLE_RATE, 180, 0.707);
        Biquad voicePresence = Biquad.peaking(SAMPLE_RATE, 2800, 0.9, 6.0);
        Biquad voiceLp = Biquad.lowPass(SAMPLE_RATE, 7500, 0.707);

        final float sr = SAMPLE_RATE;
        final float gateAtt = (float) Math.exp(-1.0 / (0.005 * sr));   // 5 ms
        final float gateRel = (float) Math.exp(-1.0 / (0.150 * sr));   // 150 ms
        final float limRel = (float) Math.exp(-1.0 / (0.120 * sr));    // 120 ms
        final float gateThreshold = 0.0025f;                           // ~ -52 dBFS en entrée
        final float gainSmooth = (float) Math.exp(-1.0 / (0.030 * sr)); // 30 ms

        float gateEnv = 0f;
        float limEnv = 0f;
        float gain = (float) Math.pow(10, gainDb / 20.0);
        boolean nsOn = false;

        while (!stopRequested) {
            int n = rec.read(in, 0, FRAMES);
            if (n < 0) {
                fail("Lecture du micro interrompue (code " + n + ").");
                return;
            }
            if (n == 0) continue;

            boolean wantNs = noiseReduction;
            if (ns != null && wantNs != nsOn) {
                try {
                    ns.setEnabled(wantNs);
                } catch (RuntimeException ignored) { }
                nsOn = wantNs;
            }
            boolean voice = voiceMode;
            float target = (float) Math.pow(10, Math.max(0f, Math.min(MAX_GAIN_DB, gainDb)) / 20.0);
            float peak = 0f;

            for (int i = 0; i < n; i++) {
                float x = in[i] / 32768f;
                if (voice) {
                    x = voiceLp.process(voicePresence.process(voiceHp.process(x)));
                } else {
                    x = rumble.process(x);
                }

                // Atténuation douce du souffle entre les mots (expandeur 1:2).
                if (wantNs) {
                    float a = Math.abs(x);
                    gateEnv = a > gateEnv ? gateAtt * gateEnv + (1 - gateAtt) * a
                                          : gateRel * gateEnv + (1 - gateRel) * a;
                    if (gateEnv < gateThreshold) {
                        x *= Math.max(0.15f, gateEnv / gateThreshold);
                    }
                }

                gain = gainSmooth * gain + (1 - gainSmooth) * target;
                x *= gain;

                // Limiteur à attaque instantanée : rien ne dépasse le plafond.
                float a = Math.abs(x);
                limEnv = a > limEnv ? a : limRel * limEnv + (1 - limRel) * a;
                if (limEnv > CEILING) x *= CEILING / limEnv;

                if (Math.abs(x) > peak) peak = Math.abs(x);
                out[i] = (short) Math.max(-32768, Math.min(32767, Math.round(x * 32767f)));
            }
            level = peak;

            int written = 0;
            while (written < n && !stopRequested) {
                int w = track.write(out, written, n - written);
                if (w < 0) {
                    fail("Sortie audio interrompue (code " + w + ").");
                    return;
                }
                written += w;
            }
        }
    }

    // ---------------------------------------------------------------- filtre biquad

    /** Filtre biquad (formules RBJ), forme directe II transposée. */
    static final class Biquad {
        private final float b0, b1, b2, a1, a2;
        private float z1, z2;

        private Biquad(double b0, double b1, double b2, double a0, double a1, double a2) {
            this.b0 = (float) (b0 / a0);
            this.b1 = (float) (b1 / a0);
            this.b2 = (float) (b2 / a0);
            this.a1 = (float) (a1 / a0);
            this.a2 = (float) (a2 / a0);
        }

        static Biquad highPass(double fs, double f0, double q) {
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            return new Biquad((1 + cs) / 2, -(1 + cs), (1 + cs) / 2, 1 + alpha, -2 * cs, 1 - alpha);
        }

        static Biquad lowPass(double fs, double f0, double q) {
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            return new Biquad((1 - cs) / 2, 1 - cs, (1 - cs) / 2, 1 + alpha, -2 * cs, 1 - alpha);
        }

        static Biquad peaking(double fs, double f0, double q, double dbGain) {
            double a = Math.pow(10, dbGain / 40.0);
            double w0 = 2 * Math.PI * f0 / fs, cs = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
            return new Biquad(1 + alpha * a, -2 * cs, 1 - alpha * a, 1 + alpha / a, -2 * cs, 1 - alpha / a);
        }

        float process(float x) {
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }
}
