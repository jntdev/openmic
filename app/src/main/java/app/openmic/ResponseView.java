package app.openmic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Courbe de réponse de l'égaliseur (20 Hz – 20 kHz, ±24 dB). */
final class ResponseView extends View {

    private static final double F_MIN = 20, F_MAX = 20000, DB_RANGE = 24;
    private static final int[] GRID_F = {50, 100, 200, 500, 1000, 2000, 5000, 10000};
    private static final String[] GRID_LABEL = {"50", "100", "200", "500", "1k", "2k", "5k", "10k"};

    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zero = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curve = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dead = new Paint();
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path area = new Path();
    private final Eq.Biquad[] sections = new Eq.Biquad[Eq.MAX_SECTIONS];
    private final float density;

    ResponseView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        for (int i = 0; i < sections.length; i++) sections[i] = new Eq.Biquad();
        grid.setColor(0xFF2C2C2C);
        grid.setStrokeWidth(density);
        zero.setColor(0xFF555555);
        zero.setStrokeWidth(density);
        label.setColor(0xFF8A8A8A);
        label.setTextSize(10 * density);
        curve.setColor(0xFFFF8A3D);
        curve.setStyle(Paint.Style.STROKE);
        curve.setStrokeWidth(2.5f * density);
        fill.setColor(0x33FF8A3D);
        dead.setColor(0xAA000000);
        dot.setColor(0xFFFF8A3D);
        dotText.setColor(Color.BLACK);
        dotText.setTextSize(10 * density);
        dotText.setFakeBoldText(true);
        dotText.setTextAlign(Paint.Align.CENTER);
        setBackgroundColor(0xFF1A1A1A);
    }

    private float x(double f, float w) {
        return (float) (Math.log(f / F_MIN) / Math.log(F_MAX / F_MIN) * w);
    }

    private float y(double db, float h) {
        double c = Math.max(-DB_RANGE, Math.min(DB_RANGE, db));
        return (float) (h / 2 - c / DB_RANGE * (h / 2 - 6 * density));
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        double fs = AudioEngine.callMode ? 16000 : 48000;
        double fTop = Math.min(F_MAX, fs * 0.499);

        for (int i = 0; i < GRID_F.length; i++) {
            float gx = x(GRID_F[i], w);
            c.drawLine(gx, 0, gx, h, grid);
            c.drawText(GRID_LABEL[i], gx + 3 * density, h - 4 * density, label);
        }
        for (int db = -18; db <= 18; db += 6) {
            float gy = y(db, h);
            c.drawLine(0, gy, w, gy, db == 0 ? zero : grid);
            if (db != 0) c.drawText((db > 0 ? "+" : "") + db, 3 * density, gy - 3 * density, label);
        }

        Eq.design(fs, sections);
        path.reset();
        area.reset();
        float y0 = y(0, h);
        area.moveTo(0, y0);
        int steps = Math.max(64, (int) (w / (2 * density)));
        float lastX = 0;
        for (int i = 0; i <= steps; i++) {
            double f = F_MIN * Math.pow(F_MAX / F_MIN, i / (double) steps);
            if (f > fTop) break;
            float px = x(f, w);
            float py = y(Eq.responseDb(sections, f, fs), h);
            if (i == 0) path.moveTo(px, py); else path.lineTo(px, py);
            area.lineTo(px, py);
            lastX = px;
        }
        area.lineTo(lastX, y0);
        area.close();
        c.drawPath(area, fill);
        c.drawPath(path, curve);

        if (fTop < F_MAX) {
            // Au-delà de la moitié de la fréquence d'échantillonnage (mode appel) : rien ne passe.
            c.drawRect(x(fTop, w), 0, w, h, dead);
        }

        if (!Eq.enabled) return;
        float r = 8 * density;
        for (int i = 0; i < Eq.BANDS; i++) {
            Eq.Band b = Eq.bands[i];
            if (!b.on) continue;
            float bx = x(b.freq, w);
            float by = b.type == Eq.TYPE_NOTCH ? y0 : y(b.gain, h);
            c.drawCircle(bx, by, r, dot);
            c.drawText(String.valueOf(i + 1), bx, by + 3.5f * density, dotText);
        }
    }
}
