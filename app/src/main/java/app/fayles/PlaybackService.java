package app.fayles;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

/** Layanan latar depan agar musik tetap berputar saat aplikasi diminimalkan, plus kontrol di notifikasi. */
public class PlaybackService extends Service {
    static final String ACT_UPDATE = "app.fayles.UPDATE", ACT_CMD = "app.fayles.CMD", CH = "playback";
    static PlaybackService inst;
    private boolean playing;
    private String title = "Fayles", artist = "";

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CH, "Pemutaran", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && ACT_CMD.equals(i.getAction())) {
            String cmd = i.getStringExtra("cmd");
            if ("close".equals(cmd)) {
                MainActivity.command("pause");
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
            MainActivity.command(cmd);
            post();
        } else if (i != null) {
            update(i.getBooleanExtra("playing", true), i.getStringExtra("title"), i.getStringExtra("artist"));
        } else {
            post();
        }
        return START_NOT_STICKY;
    }

    void update(boolean p, String t, String a) {
        playing = p;
        if (t != null && !t.isEmpty()) title = t;
        if (a != null) artist = a;
        post();
    }

    private PendingIntent cmd(String c, int code) {
        Intent i = new Intent(this, PlaybackService.class).setAction(ACT_CMD).putExtra("cmd", c);
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Action act(int icon, String label, String c, int code) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, cmd(c, code)).build();
    }

    private void post() {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentText(artist)
                .setContentIntent(open)
                .setOngoing(playing)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setColor(0xFF6C8CFF)
                .addAction(act(R.drawable.ic_prev, "Sebelumnya", "prev", 1))
                .addAction(act(playing ? R.drawable.ic_pause : R.drawable.ic_play, playing ? "Jeda" : "Putar", "toggle", 2))
                .addAction(act(R.drawable.ic_next, "Berikutnya", "next", 3))
                .addAction(act(R.drawable.ic_close, "Tutup", "close", 4))
                .setStyle(new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2))
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, n);
    }

    @Override
    public void onDestroy() {
        inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
