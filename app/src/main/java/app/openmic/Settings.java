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
        AudioEngine.voiceMode = p.getBoolean("voiceMode", true);
        AudioEngine.noiseReduction = p.getBoolean("noiseReduction", false);
    }

    static void save(Context ctx) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putFloat("gainDb", AudioEngine.gainDb)
                .putBoolean("voiceMode", AudioEngine.voiceMode)
                .putBoolean("noiseReduction", AudioEngine.noiseReduction)
                .apply();
    }
}
