package app.openmic;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ_PERMS = 42;
    private static final int ORANGE = 0xFFFF8A3D;
    private static final int RED = 0xFFE5484D;
    private static final int GREEN = 0xFF4CC38A;
    private static final int MUTED = 0xFF9A9A9A;
    private static final int TEXT = 0xFFF2F2F2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private AudioManager am;

    private Button toggle;
    private GradientDrawable toggleBg;
    private TextView headsetText;
    private TextView statusText;
    private TextView gainText;
    private ProgressBar meter;
    private Switch nrSwitch;
    private float shownLevel = 0f;
    private Boolean lastActive = null;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 50);
        }
    };

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            refreshHeadset();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            refreshHeadset();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Settings.load(this);
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        setVolumeControlStream(AudioManager.STREAM_MUSIC); // boutons de volume = volume du casque
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        am.registerAudioDeviceCallback(deviceCallback, ui);
        refreshHeadset();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        am.unregisterAudioDeviceCallback(deviceCallback);
        ui.removeCallbacks(tick);
    }

    // ---------------------------------------------------------------- interface

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(0xFF121212);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(24);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = label("OpenMic", 34, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(title);
        TextView subtitle = label("Le micro du téléphone, dans ton casque", 15, MUTED);
        col.addView(subtitle);

        headsetText = label("", 17, TEXT);
        headsetText.setPadding(0, dp(20), 0, 0);
        col.addView(headsetText);

        toggle = new Button(this);
        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        toggle.setTextColor(Color.WHITE);
        toggle.setTypeface(Typeface.DEFAULT_BOLD);
        toggle.setAllCaps(false);
        toggleBg = new GradientDrawable();
        toggleBg.setShape(GradientDrawable.OVAL);
        toggleBg.setColor(ORANGE);
        toggle.setBackground(toggleBg);
        toggle.setStateListAnimator(null);
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggle();
            }
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(210), dp(210));
        tp.topMargin = dp(24);
        tp.bottomMargin = dp(20);
        col.addView(toggle, tp);

        meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        meter.setMax(100);
        meter.setProgressTintList(ColorStateList.valueOf(GREEN));
        meter.setProgressBackgroundTintList(ColorStateList.valueOf(0xFF333333));
        col.addView(meter, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));

        statusText = label("", 14, ORANGE);
        statusText.setPadding(0, dp(8), 0, 0);
        col.addView(statusText);

        gainText = label("", 17, TEXT);
        gainText.setGravity(Gravity.START);
        gainText.setPadding(0, dp(20), 0, 0);
        col.addView(gainText, fullWidth());

        SeekBar gain = new SeekBar(this);
        gain.setMax(AudioEngine.MAX_GAIN_DB);
        gain.setProgress(Math.round(AudioEngine.gainDb));
        gain.setProgressTintList(ColorStateList.valueOf(ORANGE));
        gain.setThumbTintList(ColorStateList.valueOf(ORANGE));
        gain.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                AudioEngine.gainDb = progress;
                updateGainText();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) { }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                Settings.save(MainActivity.this);
            }
        });
        LinearLayout.LayoutParams gp = fullWidth();
        gp.topMargin = dp(6);
        col.addView(gain, gp);
        updateGainText();

        Switch voice = toggleRow("Mode voix\nCoupe les graves, renforce la parole", AudioEngine.voiceMode);
        voice.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                AudioEngine.voiceMode = checked;
                Settings.save(MainActivity.this);
            }
        });
        col.addView(voice, rowParams());

        nrSwitch = toggleRow("Réduction du bruit\nAtténue le souffle entre les phrases", AudioEngine.noiseReduction);
        nrSwitch.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                AudioEngine.noiseReduction = checked;
                Settings.save(MainActivity.this);
            }
        });
        col.addView(nrSwitch, rowParams());

        TextView hint = label(
                "• Volume : boutons du téléphone.\n"
                + "• Pose le téléphone près de la personne qui parle (ou de la télé), "
                + "pas contre ta tête : un casque à conduction osseuse laisse fuir un peu de son.\n"
                + "• Le Bluetooth ajoute environ 0,2 s de retard : c'est normal.\n"
                + "• L'écoute continue écran éteint ; arrêt depuis la notification.\n"
                + "• Si le casque se déconnecte, OpenMic s'arrête tout seul.",
                14, MUTED);
        hint.setGravity(Gravity.START);
        hint.setLineSpacing(0, 1.15f);
        hint.setPadding(0, dp(24), 0, 0);
        col.addView(hint, fullWidth());

        return scroll;
    }

    private Switch toggleRow(String text, boolean checked) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setTextColor(TEXT);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        s.setChecked(checked);
        s.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{ORANGE, 0xFFBBBBBB}));
        s.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0x99FF8A3D, 0x55FFFFFF}));
        s.setPadding(0, dp(8), 0, dp(8));
        return s;
    }

    private TextView label(String text, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        return t;
    }

    private LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams p = fullWidth();
        p.topMargin = dp(14);
        return p;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void updateGainText() {
        gainText.setText("Amplification : +" + Math.round(AudioEngine.gainDb) + " dB");
    }

    private void refreshHeadset() {
        AudioDeviceInfo hp = AudioEngine.findHeadphones(am);
        if (hp != null) {
            headsetText.setText("🎧  " + AudioEngine.describe(hp));
            headsetText.setTextColor(GREEN);
        } else {
            headsetText.setText("Aucun casque connecté");
            headsetText.setTextColor(ORANGE);
        }
    }

    private void refresh() {
        boolean active = AudioService.active;
        if (lastActive == null || lastActive != active) {
            toggle.setText(active ? "Arrêter" : "Démarrer");
            toggleBg.setColor(active ? RED : ORANGE);
            lastActive = active;
        }

        float lvl = active ? AudioEngine.level : 0f;
        shownLevel = Math.max(lvl, shownLevel * 0.85f);
        int pct = 0;
        if (shownLevel > 0.001f) {
            double db = 20 * Math.log10(shownLevel);         // -60..0 dBFS -> 0..100 %
            pct = (int) Math.max(0, Math.min(100, (db + 60) / 60 * 100));
        }
        meter.setProgress(pct);

        String st = active ? "" : AudioEngine.status;
        if (st == null) st = "";
        if (!st.contentEquals(statusText.getText())) statusText.setText(st);
    }

    // ---------------------------------------------------------------- démarrage / arrêt

    private void onToggle() {
        if (AudioService.active) {
            startService(new Intent(this, AudioService.class).setAction(AudioService.ACTION_STOP));
            AudioService.active = false;
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            List<String> perms = new ArrayList<>();
            perms.add(Manifest.permission.RECORD_AUDIO);
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS);
            requestPermissions(perms.toArray(new String[0]), REQ_PERMS);
            return;
        }
        if (AudioEngine.findHeadphones(am) == null) {
            Toast.makeText(this,
                    "Connecte d'abord ton casque : sans casque, le son sortirait du haut-parleur (larsen).",
                    Toast.LENGTH_LONG).show();
            return;
        }
        AudioEngine.status = "";
        startForegroundService(new Intent(this, AudioService.class).setAction(AudioService.ACTION_START));
        AudioService.active = true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            onToggle();
        } else {
            Toast.makeText(this, "OpenMic a besoin du micro pour fonctionner.", Toast.LENGTH_LONG).show();
        }
    }
}
