package app.openmic;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
import android.os.SystemClock;

/**
 * Capte un micro et le rejoue en direct sur le casque.
 * Chaîne : micro -> égaliseur paramétrique (voir {@link Eq}) -> atténuation du souffle
 *          -> gain -> limiteur (protège les oreilles) -> casque.
 *
 * Deux trajets Bluetooth :
 *  - normal (A2DP, profil « musique ») : bonne qualité, ~150–250 ms de retard ;
 *  - mode appel (SCO, profil « téléphone ») : son type appel, souvent moins de retard,
 *    et permet d'utiliser le micro du casque.
 */
final class AudioEngine {

    interface Listener {
        void onEngineStopped(String reason);
    }

    static final int MAX_GAIN_DB = 30;
    private static final double CEILING = 0.70;       // ~ -3 dBFS, plafond du limiteur

    // Réglages en direct (écrits par l'interface, lus par le thread audio)
    static volatile float gainDb = 12f;
    static volatile boolean noiseReduction = false;
    static volatile boolean callMode = false;          // pris en compte au (re)démarrage
    static volatile boolean headsetMic = false;        // idem, seulement en mode appel
    static volatile int sampleRate = 48000;            // fréquence du flux en cours (affichage)

    // État exposé à l'interface
    static volatile float level = 0f;                 // crête de sortie, 0..1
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
                t.join(2000);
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

    private static boolean isBluetooth(int t) {
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET);
    }

    /** Premier casque de sortie connecté (Bluetooth en priorité), ou null. */
    static AudioDeviceInfo findHeadphones(AudioManager am) {
        AudioDeviceInfo fallback = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (!isHeadphone(d.getType())) continue;
            if (isBluetooth(d.getType())) return d;
            if (fallback == null) fallback = d;
        }
        return fallback;
    }

    static String describe(AudioDeviceInfo d) {
        CharSequence name = d.getProductName();
        String kind;
        int t = d.getType();
        if (isBluetooth(t)) {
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

    private static AudioDeviceInfo findInput(AudioManager am, int type) {
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (d.getType() == type) return d;
        }
        return null;
    }

    // ---------------------------------------------------------------- mode appel (SCO)

    private static final String NO_CALL_PROFILE =
            "Ton casque ne propose pas le mode appel (pas de micro, ou « Appels » désactivé "
            + "dans les réglages Bluetooth du casque).";

    /** Bascule le Bluetooth en profil « appel ». Renvoie la sortie SCO, ou null (status rempli). */
    @SuppressWarnings("deprecation")
    private AudioDeviceInfo enterCallMode(AudioManager am) {
        long deadline = SystemClock.elapsedRealtime() + 4000;
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo sco = null;
            for (AudioDeviceInfo d : am.getAvailableCommunicationDevices()) {
                if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                    sco = d;
                    break;
                }
            }
            if (sco == null) {
                fail(NO_CALL_PROFILE);
                return null;
            }
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            if (!am.setCommunicationDevice(sco)) {
                fail("Android a refusé le mode appel Bluetooth.");
                return null;
            }
            while (SystemClock.elapsedRealtime() < deadline && !stopRequested) {
                AudioDeviceInfo cur = am.getCommunicationDevice();
                if (cur != null && cur.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) break;
                SystemClock.sleep(100);
            }
            return sco;
        }

        if (!am.isBluetoothScoAvailableOffCall()) {
            fail(NO_CALL_PROFILE);
            return null;
        }
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        am.startBluetoothSco();
        am.setBluetoothScoOn(true);
        boolean connected = false;
        IntentFilter f = new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
        while (SystemClock.elapsedRealtime() < deadline && !stopRequested) {
            Intent st = ctx.registerReceiver(null, f);
            if (st != null && st.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
                    == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                connected = true;
                break;
            }
            SystemClock.sleep(100);
        }
        if (!connected) {
            fail("Le casque n'a pas accepté le mode appel.");
            return null;
        }
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return d;
        }
        fail(NO_CALL_PROFILE);
        return null;
    }

    @SuppressWarnings("deprecation")
    private static void leaveCallMode(AudioManager am) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice();
            } else {
                am.setBluetoothScoOn(false);
                am.stopBluetoothSco();
            }
            am.setMode(AudioManager.MODE_NORMAL);
        } catch (RuntimeException ignored) { }
    }

    // ---------------------------------------------------------------- boucle audio

    /** Tourne jusqu'à l'arrêt ; renvoie la raison en cas d'échec (ou null). */
    private String loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);

        final boolean call = callMode;
        final boolean useHeadsetMic = call && headsetMic;
        // Le lien « appel » est en 16 kHz : inutile de travailler plus haut.
        final int fs = call ? 16000 : 48000;
        final int frames = fs / 200;                    // blocs de 5 ms
        sampleRate = fs;

        int minRec = AudioRecord.getMinBufferSize(fs,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int minPlay = AudioTrack.getMinBufferSize(fs,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minRec <= 0 || minPlay <= 0) return fail("Format audio non pris en charge par ce téléphone.");

        AudioRecord rec = null;
        AudioTrack track = null;
        NoiseSuppressor ns = null;
        boolean routed = false;
        try {
            AudioDeviceInfo out;
            if (call) {
                routed = true;
                out = enterCallMode(am);
                if (out == null) return status;
                if (stopRequested) return null;
            } else {
                out = findHeadphones(am);
                if (out == null) return fail("Casque déconnecté.");
            }

            rec = new AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(fs)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minRec * 2, frames * 2 * 4))
                    .build();
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                return fail("Micro indisponible (une autre app l'utilise peut-être).");
            }
            AudioDeviceInfo mic;
            if (useHeadsetMic) {
                mic = findInput(am, AudioDeviceInfo.TYPE_BLUETOOTH_SCO);
                if (mic == null) return fail("Micro du casque introuvable.");
            } else {
                // Micro du téléphone, jamais celui du casque en mode normal (sinon le
                // Bluetooth basculerait tout seul en profil appel).
                mic = findInput(am, AudioDeviceInfo.TYPE_BUILTIN_MIC);
            }
            if (mic != null) rec.setPreferredDevice(mic);

            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(call ? AudioAttributes.USAGE_VOICE_COMMUNICATION
                                           : AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(fs)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(minPlay, frames * 2 * 2))
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                return fail("Impossible d'ouvrir la sortie audio.");
            }
            track.setPreferredDevice(out);

            if (NoiseSuppressor.isAvailable()) {
                try {
                    ns = NoiseSuppressor.create(rec.getAudioSessionId());
                } catch (RuntimeException ignored) {
                    ns = null;
                }
            }

            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                return fail("Le micro n'a pas démarré (une autre app l'utilise peut-être).");
            }
            track.play();
            status = "";
            process(rec, track, ns, fs, frames);
            return null;
        } catch (SecurityException e) {
            return fail("Autorisation refusée : " + e.getMessage());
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
            if (routed) leaveCallMode(am);
        }
    }

    private static String fail(String msg) {
        status = msg;
        return msg;
    }

    private void process(AudioRecord rec, AudioTrack track, NoiseSuppressor ns, int fs, int frames) {
        final short[] in = new short[frames];
        final short[] out = new short[frames];

        // Sections de l'égaliseur : coefficients recalculés à chaud, états conservés.
        Eq.Biquad[] eq = new Eq.Biquad[Eq.MAX_SECTIONS];
        for (int b = 0; b < eq.length; b++) eq[b] = new Eq.Biquad();
        int seenEq = Integer.MIN_VALUE;

        final double sr = fs;
        final double gateAtt = Math.exp(-1.0 / (0.005 * sr));   // 5 ms
        final double gateRel = Math.exp(-1.0 / (0.150 * sr));   // 150 ms
        final double limRel = Math.exp(-1.0 / (0.120 * sr));    // 120 ms
        final double gateThreshold = 0.0025;                    // ~ -52 dBFS
        final double gainSmooth = Math.exp(-1.0 / (0.030 * sr)); // 30 ms

        double gateEnv = 0;
        double limEnv = 0;
        double gain = Math.pow(10, gainDb / 20.0);
        boolean nsOn = false;

        while (!stopRequested) {
            int n = rec.read(in, 0, frames);
            if (n < 0) {
                fail("Lecture du micro interrompue (code " + n + ").");
                return;
            }
            if (n == 0) continue;

            int v = Eq.version;
            if (v != seenEq) {
                seenEq = v;
                Eq.design(fs, eq);
            }

            boolean wantNs = noiseReduction;
            if (ns != null && wantNs != nsOn) {
                try {
                    ns.setEnabled(wantNs);
                } catch (RuntimeException ignored) { }
                nsOn = wantNs;
            }
            double target = Math.pow(10, Math.max(0f, Math.min(MAX_GAIN_DB, gainDb)) / 20.0);
            double peak = 0;

            for (int i = 0; i < n; i++) {
                double x = in[i] / 32768.0;
                for (Eq.Biquad f : eq) x = f.process(x);

                // Atténuation douce du souffle entre les mots (expandeur 1:2).
                if (wantNs) {
                    double a = Math.abs(x);
                    gateEnv = a > gateEnv ? gateAtt * gateEnv + (1 - gateAtt) * a
                                          : gateRel * gateEnv + (1 - gateRel) * a;
                    if (gateEnv < gateThreshold) {
                        x *= Math.max(0.15, gateEnv / gateThreshold);
                    }
                }

                gain = gainSmooth * gain + (1 - gainSmooth) * target;
                x *= gain;

                // Limiteur à attaque instantanée : rien ne dépasse le plafond.
                double a = Math.abs(x);
                limEnv = a > limEnv ? a : limRel * limEnv + (1 - limRel) * a;
                if (limEnv > CEILING) x *= CEILING / limEnv;

                if (Math.abs(x) > peak) peak = Math.abs(x);
                out[i] = (short) Math.max(-32768, Math.min(32767, Math.round(x * 32767.0)));
            }
            level = (float) peak;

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
}
