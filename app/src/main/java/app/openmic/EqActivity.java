package app.openmic;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.media.AudioManager;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/** Égaliseur paramétrique : passe-haut, passe-bas, 5 bandes, courbe de réponse. */
public class EqActivity extends Activity {

    private static final int ORANGE = 0xFFFF8A3D;
    private static final int TEXT = 0xFFF2F2F2;
    private static final int MUTED = 0xFF9A9A9A;
    private static final int CARD = 0xFF1E1E1E;

    private ResponseView curve;

    interface Getter {
        float get();
    }

    interface Setter {
        void set(float v);
    }

    // ---------------------------------------------------------------- plages de réglage

    private static final int FREQ = 0, GAIN = 1, QUAL = 2;

    /** Plage d'un paramètre, curseur de 0 à 1000 (logarithmique pour fréquence et Q). */
    static final class Range {
        final float min, max;
        final int kind;

        Range(float min, float max, int kind) {
            this.min = min;
            this.max = max;
            this.kind = kind;
        }

        boolean log() {
            return kind != GAIN;
        }

        int toProgress(float v) {
            double t = log() ? Math.log(v / min) / Math.log(max / min) : (v - min) / (max - min);
            return (int) Math.round(Math.max(0, Math.min(1, t)) * 1000);
        }

        float fromProgress(int p) {
            double t = p / 1000.0;
            double v = log() ? min * Math.pow(max / min, t) : min + t * (max - min);
            if (kind == FREQ) {
                double step = v < 1000 ? 1 : v < 10000 ? 10 : 100;
                v = Math.round(v / step) * step;
            } else if (kind == GAIN) {
                v = Math.round(v * 2) / 2.0;              // pas de 0,5 dB
            } else {
                v = Math.round(v * 100) / 100.0;
            }
            return clamp((float) v);
        }

        float clamp(float v) {
            return Math.max(min, Math.min(max, v));
        }

        String format(float v) {
            switch (kind) {
                case FREQ:
                    if (v < 1000) return trim(String.format(Locale.FRANCE, "%.1f", v)) + " Hz";
                    return trim(String.format(Locale.FRANCE, "%.2f", v / 1000)) + " kHz";
                case GAIN:
                    String g = trim(String.format(Locale.FRANCE, "%.1f", Math.abs(v)));
                    if (Math.abs(v) < 0.05) return "0 dB";
                    return (v > 0 ? "+" : "−") + g + " dB";
                default:
                    return "Q " + trim(String.format(Locale.FRANCE, "%.2f", v));
            }
        }

        String plain(float v) {
            if (kind == FREQ) return trim(String.format(Locale.US, "%.1f", v));
            return trim(String.format(Locale.US, "%.2f", v));
        }

        String unit() {
            return kind == FREQ ? "Hz" : kind == GAIN ? "dB" : "";
        }

        private static String trim(String s) {
            if (s.indexOf(',') < 0 && s.indexOf('.') < 0) return s;
            s = s.replaceAll("0+$", "");
            return s.endsWith(",") || s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
        }
    }

    /** Ligne « nom | curseur | valeur » ; la valeur se touche pour être saisie au clavier. */
    final class Row {
        final LinearLayout view;
        final SeekBar bar;
        final TextView value;

        Row(String name, final Range r, final Getter g, final Setter s) {
            view = new LinearLayout(EqActivity.this);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);

            TextView label = text(name, 14, MUTED);
            view.addView(label, new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));

            bar = new SeekBar(EqActivity.this);
            bar.setMax(1000);
            bar.setProgress(r.toProgress(g.get()));
            bar.setProgressTintList(ColorStateList.valueOf(ORANGE));
            bar.setThumbTintList(ColorStateList.valueOf(ORANGE));
            view.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1f));

            value = text(r.format(g.get()), 15, TEXT);
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            value.setTypeface(Typeface.MONOSPACE);
            value.setPadding(dp(6), dp(8), 0, dp(8));
            view.addView(value, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));

            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    float v = r.fromProgress(progress);
                    s.set(v);
                    value.setText(r.format(v));
                    onEqChanged();
                }

                @Override
                public void onStartTrackingTouch(SeekBar sb) { }

                @Override
                public void onStopTrackingTouch(SeekBar sb) { }
            });

            value.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!bar.isEnabled()) return;
                    askValue(name, r, g, new Setter() {
                        @Override
                        public void set(float nv) {
                            s.set(nv);
                            bar.setProgress(r.toProgress(nv));
                            value.setText(r.format(nv));
                            onEqChanged();
                        }
                    });
                }
            });
        }

        void setEnabled(boolean on) {
            bar.setEnabled(on);
            value.setEnabled(on);
            view.setAlpha(on ? 1f : 0.35f);
        }
    }

    // ---------------------------------------------------------------- cycle de vie

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Settings.load(this);
        setVolumeControlStream(AudioEngine.callMode ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC);
        setContentView(buildUi());
    }

    @Override
    protected void onPause() {
        super.onPause();
        Settings.save(this);
    }

    private void onEqChanged() {
        Eq.changed();
        curve.invalidate();
    }

    // ---------------------------------------------------------------- interface

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(0xFF121212);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        col.setPadding(pad, pad, pad, dp(32));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // En-tête : titre, bypass, remise à plat
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("Égaliseur", 26, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final Switch active = smallSwitch("Actif", Eq.enabled);
        active.setOnCheckedChangeListener((b, on) -> {
            Eq.enabled = on;
            onEqChanged();
        });
        head.addView(active);
        col.addView(head);

        curve = new ResponseView(this);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(190));
        cp.topMargin = dp(12);
        col.addView(curve, cp);

        TextView help = text(AudioEngine.callMode
                ? "Mode appel : le flux est en 16 kHz, rien ne passe au-delà de 8 kHz."
                : "Touche une valeur pour la saisir au clavier (ex. 2.5k).", 12, MUTED);
        help.setPadding(0, dp(6), 0, 0);
        col.addView(help);

        col.addView(cutCard("Passe-haut", Eq.hp, new Range(20, 2000, FREQ)));
        col.addView(cutCard("Passe-bas", Eq.lp, new Range(500, 20000, FREQ)));
        for (int i = 0; i < Eq.BANDS; i++) col.addView(bandCard(i));

        Button flat = new Button(this);
        flat.setText("Tout remettre à plat");
        flat.setAllCaps(false);
        flat.setTextColor(TEXT);
        flat.setBackground(rounded(0xFF2A2A2A));
        flat.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Remettre l'égaliseur à plat ?")
                .setMessage("Passe-haut 80 Hz, passe-bas coupé, toutes les bandes à 0 dB.")
                .setPositiveButton("À plat", (d, w) -> {
                    Eq.setFlat();
                    Settings.save(this);
                    recreate();
                })
                .setNegativeButton("Annuler", null)
                .show());
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        fp.topMargin = dp(20);
        col.addView(flat, fp);

        return scroll;
    }

    private View cutCard(String name, final Eq.Cut c, Range freqRange) {
        LinearLayout card = card();

        final Row freq = new Row("Fréq.", freqRange, () -> c.freq, v -> c.freq = v);
        final Row q = new Row("Q", new Range(0.3f, 4f, QUAL), () -> c.q, v -> c.q = v);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        final Switch on = smallSwitch(name, c.on);
        head.addView(on, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String[] labels = new String[Eq.SLOPES.length];
        int sel = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = Eq.SLOPES[i] + " dB/oct";
            if (Eq.SLOPES[i] == c.slope) sel = i;
        }
        Spinner slope = spinner(labels, sel);
        head.addView(slope);
        card.addView(head);
        card.addView(freq.view);
        card.addView(q.view);

        final Runnable sync = () -> {
            freq.setEnabled(c.on);
            q.setEnabled(c.on && c.slope == 12);   // au-delà : Butterworth, Q imposé
        };
        sync.run();
        on.setOnCheckedChangeListener((b, checked) -> {
            c.on = checked;
            sync.run();
            onEqChanged();
        });
        slope.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (Eq.SLOPES[pos] == c.slope) return;
                c.slope = Eq.SLOPES[pos];
                sync.run();
                onEqChanged();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        return card;
    }

    private View bandCard(int index) {
        final Eq.Band b = Eq.bands[index];
        LinearLayout card = card();

        final Row freq = new Row("Fréq.", new Range(Eq.FREQ_MIN, Eq.FREQ_MAX, FREQ), () -> b.freq, v -> b.freq = v);
        final Row gain = new Row("Gain", new Range(-Eq.GAIN_RANGE, Eq.GAIN_RANGE, GAIN), () -> b.gain, v -> b.gain = v);
        final Row q = new Row("Q", new Range(Eq.Q_MIN, Eq.Q_MAX, QUAL), () -> b.q, v -> b.q = v);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        final Switch on = smallSwitch("Bande " + (index + 1), b.on);
        head.addView(on, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Spinner type = spinner(Eq.TYPE_NAMES, b.type);
        head.addView(type);
        card.addView(head);
        card.addView(freq.view);
        card.addView(gain.view);
        card.addView(q.view);

        final Runnable sync = () -> {
            freq.setEnabled(b.on);
            q.setEnabled(b.on);
            gain.setEnabled(b.on && b.type != Eq.TYPE_NOTCH);
        };
        sync.run();
        on.setOnCheckedChangeListener((sw, checked) -> {
            b.on = checked;
            sync.run();
            onEqChanged();
        });
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (pos == b.type) return;
                b.type = pos;
                sync.run();
                onEqChanged();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        return card;
    }

    // ---------------------------------------------------------------- saisie au clavier

    private void askValue(String name, final Range r, Getter g, final Setter s) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(r.plain(g.get()));
        input.setSelectAllOnFocus(true);
        input.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        String bounds = r.plain(r.min) + " à " + r.plain(r.max) + (r.unit().isEmpty() ? "" : " " + r.unit());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(name + " (" + bounds + ")")
                .setView(box)
                .setPositiveButton("OK", (d, w) -> {
                    Float v = parse(input.getText().toString());
                    if (v != null) s.set(r.clamp(v));
                })
                .setNegativeButton("Annuler", null)
                .create();
        dialog.show();
        input.requestFocus();
    }

    /** Accepte « 2500 », « 2,5k », « 2.5 k », « -3 », « +4,5 ». */
    private static Float parse(String raw) {
        String t = raw.trim().toLowerCase(Locale.ROOT).replace(',', '.').replace("hz", "")
                .replace("db", "").replace('−', '-').replace(" ", "");
        double mult = 1;
        if (t.endsWith("k")) {
            mult = 1000;
            t = t.substring(0, t.length() - 1);
        }
        try {
            return (float) (Double.parseDouble(t) * mult);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- petits outils

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(CARD));
        card.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(12));
        return g;
    }

    private Spinner spinner(String[] items, int selection) {
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        sp.setSelection(selection, false);
        return sp;
    }

    private Switch smallSwitch(String label, boolean checked) {
        Switch s = new Switch(this);
        s.setText(label);
        s.setTextColor(TEXT);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        s.setTypeface(Typeface.DEFAULT_BOLD);
        s.setChecked(checked);
        s.setSwitchPadding(dp(10));
        s.setThumbTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{ORANGE, 0xFFBBBBBB}));
        s.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0x99FF8A3D, 0x55FFFFFF}));
        s.setPadding(0, dp(6), dp(8), dp(6));
        return s;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
