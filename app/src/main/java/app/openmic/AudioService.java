package app.openmic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * Service au premier plan : l'écoute continue écran éteint ou dans une autre app.
 * S'arrête tout seul si le casque se déconnecte (sinon : larsen dans le haut-parleur).
 */
public class AudioService extends Service implements AudioEngine.Listener {

    static final String ACTION_START = "app.openmic.START";
    static final String ACTION_STOP = "app.openmic.STOP";
    static final String ACTION_RESTART = "app.openmic.RESTART";
    private static final String CHANNEL_ID = "openmic";
    private static final int NOTIF_ID = 1;

    /** Vrai tant que l'écoute est en cours (lu par l'interface). */
    static volatile boolean active = false;

    private final Handler main = new Handler(Looper.getMainLooper());
    private AudioEngine engine;
    private BroadcastReceiver noisyReceiver;
    private PowerManager.WakeLock wakeLock;

    @Override
    public void onCreate() {
        super.onCreate();
        Settings.load(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_RESTART.equals(action)) {
            // Changement de mode (normal / appel, micro) pendant l'écoute.
            if (engine != null) {
                engine.stop();
                engine = new AudioEngine(this, this);
                engine.start();
            } else {
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            stopEverything();
            return START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIF_ID, buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(NOTIF_ID, buildNotification());
            }
        } catch (RuntimeException e) {
            AudioEngine.status = "Android a refusé de démarrer l'écoute : " + e.getMessage();
            stopEverything();
            return START_NOT_STICKY;
        }
        if (engine == null) {
            active = true;
            registerNoisyReceiver();
            acquireWakeLock();
            engine = new AudioEngine(this, this);
            engine.start();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onEngineStopped(final String reason) {
        main.post(new Runnable() {
            @Override
            public void run() {
                stopEverything();
            }
        });
    }

    private void stopEverything() {
        active = false;
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        unregisterNoisyReceiver();
        releaseWakeLock();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        active = false;
        if (engine != null) {
            engine.stop();
            engine = null;
        }
        unregisterNoisyReceiver();
        releaseWakeLock();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- casque débranché

    private void registerNoisyReceiver() {
        if (noisyReceiver != null) return;
        noisyReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                    AudioEngine.status = "Casque déconnecté : écoute arrêtée.";
                    stopEverything();
                }
            }
        };
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(noisyReceiver, filter);
        }
    }

    private void unregisterNoisyReceiver() {
        if (noisyReceiver == null) return;
        try {
            unregisterReceiver(noisyReceiver);
        } catch (IllegalArgumentException ignored) { }
        noisyReceiver = null;
    }

    // ---------------------------------------------------------------- veille

    private void acquireWakeLock() {
        if (wakeLock != null) return;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openmic:listen");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire(6L * 60 * 60 * 1000); // 6 h maximum
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
    }

    // ---------------------------------------------------------------- notification

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Écoute en cours",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent openIntent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stopIntent = new Intent(this, AudioService.class).setAction(ACTION_STOP);
        PendingIntent stop = PendingIntent.getService(this, 1, stopIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_mic)
                .setContentTitle("OpenMic écoute")
                .setContentText("Le micro du téléphone passe dans ton casque.")
                .setContentIntent(open)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat_mic), "Arrêter", stop).build());
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }
}
