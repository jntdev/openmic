package app.openmic;

import android.content.Context;
import android.content.SharedPreferences;

/** Mémorise les réglages entre deux utilisations. */
final class Settings {
    private static final String FILE = "openmic";

    private Settings() { }

    static void load(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        AudioEngine.gainDb = p.getFloat("gainDb", 12f);
        AudioEngine.noiseReduction = p.getBoolean("noiseReduction", false);
        AudioEngine.callMode = p.getBoolean("callMode", false);
        AudioEngine.headsetMic = p.getBoolean("headsetMic", false);
        Eq.load(p);
    }

    static void save(Context ctx) {
        SharedPreferences.Editor e = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putFloat("gainDb", AudioEngine.gainDb)
                .putBoolean("noiseReduction", AudioEngine.noiseReduction)
                .putBoolean("callMode", AudioEngine.callMode)
                .putBoolean("headsetMic", AudioEngine.headsetMic);
        Eq.save(e);
        e.apply();
    }
}
