package app.fayles;

import android.app.PendingIntent;
import android.content.Intent;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

/**
 * Pemutar native (ExoPlayer) di layanan latar depan: musik tetap jalan saat aplikasi ditutup,
 * dengan kontrol di notifikasi, layar kunci, dan headset. Antrean ada di sini, bukan di tampilan.
 */
public class PlaybackService extends MediaSessionService {
    static ExoPlayer player;
    private static MediaSession session;
    private final Handler h = new Handler(Looper.getMainLooper());

    // Statistik dengar yang dikumpulkan walau tampilan sedang tidak aktif.
    static final Map<String, long[]> listen = new HashMap<>(); // id -> {ms, plays}
    static final long[] hours = new long[24];
    private static String countedFor = null;
    private static long itemMs = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Np.UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000);
        ResolvingDataSource.Factory resolving = new ResolvingDataSource.Factory(http, new ResolvingDataSource.Resolver() {
            @Override
            public DataSpec resolveDataSpec(DataSpec spec) throws IOException {
                Uri u = spec.uri;
                if ("fayles".equals(u.getScheme())) {
                    String id = u.getLastPathSegment();
                    return spec.withUri(Uri.parse(Np.audioUrl(id)));
                }
                return spec;
            }
        });
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(resolving))
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException error) {
                MediaItem cur = player.getCurrentMediaItem();
                String id = cur == null ? null : cur.mediaId;
                if (id != null) Np.forget(id);
                MainActivity.toUi("faylesPlayerError", JSONObject.quote(friendly(error)));
                // Lewati lagu yang gagal supaya antrean tetap jalan.
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem();
                    player.prepare();
                    player.play();
                }
            }

            @Override
            public void onAudioSessionIdChanged(int audioSessionId) { attachEq(audioSessionId); }

            @Override
            public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                countedFor = null;
                itemMs = 0;
                if (pauseAtEnd && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    pauseAtEnd = false;
                    player.pause();
                    MainActivity.toUi("faylesToast", JSONObject.quote("Timer tidur: selamat istirahat"));
                }
            }
        });
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, player).setSessionActivity(open).build();
        attachEq(player.getAudioSessionId());
        h.post(tick);
    }

    static String friendly(PlaybackException e) {
        Throwable t = e.getCause();
        while (t != null && t.getCause() != null && !(t instanceof IOException && t.getMessage() != null)) t = t.getCause();
        String m = t != null && t.getMessage() != null ? t.getMessage() : e.getErrorCodeName();
        return "Lagu gagal diputar: " + m;
    }

    // ---------- equalizer ----------
    private static Equalizer eq;
    private static BassBoost bass;
    static int eqPreset = 0;
    private static final int[][] PRESETS = {
            {0, 0, 0, 0, 0}, {6, 4, 0, 0, 0}, {-2, 0, 4, 3, 0}, {0, 0, 0, 4, 6},
            {-1, 2, 4, 2, -1}, {5, 3, -1, 3, 5}, {3, 2, 1, 2, 3}, {5, 3, 0, 2, 4}};

    static void attachEq(int session) {
        try {
            if (eq != null) eq.release();
            if (bass != null) bass.release();
            eq = new Equalizer(0, session);
            bass = new BassBoost(0, session);
            applyEq();
        } catch (Throwable t) { eq = null; bass = null; }
    }

    static void setEq(int preset) {
        eqPreset = Math.max(0, Math.min(PRESETS.length - 1, preset));
        if (eq == null && player != null) attachEq(player.getAudioSessionId());
        applyEq();
    }

    private static void applyEq() {
        if (eq == null) return;
        try {
            int[] g = PRESETS[eqPreset];
            boolean flat = eqPreset == 0;
            eq.setEnabled(!flat);
            short bands = eq.getNumberOfBands();
            short[] range = eq.getBandLevelRange();
            for (short b = 0; b < bands; b++) {
                int idx = bands <= 1 ? 0 : Math.round(b * (g.length - 1f) / (bands - 1f));
                int mb = Math.max(range[0], Math.min(range[1], g[idx] * 100));
                eq.setBandLevel(b, (short) mb);
            }
            if (bass != null && bass.getStrengthSupported()) {
                bass.setEnabled(eqPreset == 1 || eqPreset == 5 || eqPreset == 7);
                bass.setStrength((short) (eqPreset == 1 ? 600 : 350));
            }
        } catch (Throwable ignored) { }
    }

    // ---------- timer tidur ----------
    static boolean pauseAtEnd;
    private static Runnable sleepTask;
    private static final Handler sleepH = new Handler(Looper.getMainLooper());

    static void setSleep(long ms) {
        if (sleepTask != null) sleepH.removeCallbacks(sleepTask);
        sleepTask = null;
        pauseAtEnd = ms == -1;
        if (ms > 0) {
            sleepTask = () -> {
                if (player != null) player.pause();
                MainActivity.toUi("faylesToast", JSONObject.quote("Timer tidur: selamat istirahat"));
            };
            sleepH.postDelayed(sleepTask, ms);
        }
    }

    // ---------- status & statistik ----------
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (player != null) {
                MediaItem cur = player.getCurrentMediaItem();
                if (player.isPlaying() && cur != null) {
                    long[] r = listen.get(cur.mediaId);
                    if (r == null) { r = new long[2]; listen.put(cur.mediaId, r); }
                    r[0] += 500;
                    itemMs += 500;
                    hours[Calendar.getInstance().get(Calendar.HOUR_OF_DAY)] += 500;
                    if (itemMs >= 30000 && !cur.mediaId.equals(countedFor)) { countedFor = cur.mediaId; r[1]++; }
                }
                MainActivity.pushState();
            }
            h.postDelayed(this, 500);
        }
    };

    static String state() {
        try {
            JSONObject o = new JSONObject();
            if (player == null) return o.put("ready", false).toString();
            MediaItem cur = player.getCurrentMediaItem();
            o.put("ready", true)
                    .put("i", player.getCurrentMediaItemIndex())
                    .put("n", player.getMediaItemCount())
                    .put("id", cur == null ? "" : cur.mediaId)
                    .put("t", Math.max(0, player.getCurrentPosition()) / 1000.0)
                    .put("d", player.getDuration() == C.TIME_UNSET ? 0 : player.getDuration() / 1000.0)
                    .put("p", player.getPlayWhenReady())
                    .put("buf", player.getPlaybackState() == Player.STATE_BUFFERING)
                    .put("ended", player.getPlaybackState() == Player.STATE_ENDED)
                    .put("rep", player.getRepeatMode())
                    .put("shuf", player.getShuffleModeEnabled());
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    static synchronized String drainListen() {
        try {
            JSONObject songs = new JSONObject();
            for (Map.Entry<String, long[]> e : listen.entrySet()) {
                songs.put(e.getKey(), new JSONArray().put(e.getValue()[0]).put(e.getValue()[1]));
            }
            JSONArray hr = new JSONArray();
            for (int i = 0; i < 24; i++) { hr.put(hours[i]); hours[i] = 0; }
            listen.clear();
            return new JSONObject().put("songs", songs).put("hours", hr).toString();
        } catch (Exception e) { return "{}"; }
    }

    @Nullable
    @Override
    public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) { return session; }

    @Override
    public void onTaskRemoved(@Nullable Intent rootIntent) {
        if (player == null || !player.getPlayWhenReady() || player.getMediaItemCount() == 0) stopSelf();
    }

    @Override
    public void onDestroy() {
        h.removeCallbacksAndMessages(null);
        try { if (eq != null) eq.release(); if (bass != null) bass.release(); } catch (Throwable ignored) { }
        eq = null; bass = null;
        if (session != null) { session.release(); session = null; }
        if (player != null) { player.release(); player = null; }
        super.onDestroy();
    }
}
