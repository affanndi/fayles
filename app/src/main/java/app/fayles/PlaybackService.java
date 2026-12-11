package app.fayles;

import android.app.PendingIntent;
import android.content.Intent;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.PresetReverb;
import android.media.audiofx.Virtualizer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.AuxEffectInfo;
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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private static long lastNotifCheck = 0;
    private static long itemMs = 0;

    private java.io.File offlineFile(String id) {
        if (id == null || !id.matches("[\\w-]{11}")) return null;
        java.io.File dir = new java.io.File(getFilesDir(), "offline");
        for (String ext : new String[]{"m4a", "webm"}) { java.io.File f = new java.io.File(dir, id + "." + ext); if (f.isFile() && f.length() > 0) return f; }
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(Np.UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000);
        ResolvingDataSource.Factory resolving = new ResolvingDataSource.Factory(new androidx.media3.datasource.DefaultDataSource.Factory(this, http), new ResolvingDataSource.Resolver() {
            @Override
            public DataSpec resolveDataSpec(DataSpec spec) throws IOException {
                Uri u = spec.uri;
                if ("fayles".equals(u.getScheme())) {
                    String id = u.getLastPathSegment();
                    java.io.File off = offlineFile(id);
                    if (off != null) return spec.withUri(Uri.fromFile(off));
                    return spec.withUri(Uri.parse(Np.audioUrl(id)));
                }
                return spec;
            }
        });
        androidx.media3.exoplayer.DefaultRenderersFactory rf = new androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            @Override
            protected androidx.media3.exoplayer.audio.AudioSink buildAudioSink(android.content.Context c, boolean floatOut, boolean trackParams) {
                return new androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(c)
                        .setAudioProcessors(new androidx.media3.common.audio.AudioProcessor[]{new KaraokeProcessor()})
                        .setEnableAudioTrackPlaybackParams(trackParams)
                        .build();
            }
        };
        player = new ExoPlayer.Builder(this, rf)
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
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_ENDED) maybeExtend(true);
                // Sesi audio bisa berganti saat buffering/format berubah; pastikan efek selalu terpasang & sesuai.
                if (state == Player.STATE_READY) {
                    if (eq == null) attachEq(player.getAudioSessionId()); else applyFx();
                }
            }

            @Override
            public void onAudioSessionIdChanged(int audioSessionId) { attachEq(audioSessionId); }

            @Override
            public void onMediaItemTransition(@Nullable MediaItem item, int reason) {
                countedFor = null;
                itemMs = 0;
                if (item != null) remember(item.mediaId, item.mediaMetadata.title, item.mediaMetadata.artist);
                maybeExtend(false);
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

    // ---------- audio: equalizer, bass, surround, penguat volume, gema ----------
    private static Equalizer eq;
    private static BassBoost bass;
    private static Virtualizer virt;
    private static LoudnessEnhancer loud;
    private static PresetReverb reverb;
    static int eqPreset = 0;
    private static final int[][] PRESETS = {
            {0, 0, 0, 0, 0}, {6, 4, 0, 0, 0}, {-2, 0, 4, 3, 0}, {0, 0, 0, 4, 6},
            {-1, 2, 4, 2, -1}, {5, 3, -1, 3, 5}, {3, 2, 1, 2, 3}, {5, 3, 0, 2, 4}};
    // Pengaturan terakhir dari tampilan (disimpan agar tetap berlaku saat sesi audio berganti).
    static int[] bands = {0, 0, 0, 0, 0};
    static int bassLv = 0, virtLv = 0, loudLv = 0, reverbPreset = 0;

    private static int fxSession = C.AUDIO_SESSION_ID_UNSET;

    static void attachEq(int session) {
        // Sesi 0 = keluaran global: efek di sana sering tidak kena ke pemutar kita. Tunggu sesi valid.
        if (session == 0 || session == C.AUDIO_SESSION_ID_UNSET) return;
        if (session == fxSession && eq != null) { applyFx(); return; }
        fxSession = session;
        releaseFx();
        try { eq = new Equalizer(0, session); } catch (Throwable t) { eq = null; }
        try { bass = new BassBoost(0, session); } catch (Throwable t) { bass = null; }
        try { virt = new Virtualizer(0, session); } catch (Throwable t) { virt = null; }
        try { loud = new LoudnessEnhancer(session); } catch (Throwable t) { loud = null; }
        applyFx();
    }

    private static void releaseFx() {
        try { if (eq != null) eq.release(); } catch (Throwable ignored) { }
        try { if (bass != null) bass.release(); } catch (Throwable ignored) { }
        try { if (virt != null) virt.release(); } catch (Throwable ignored) { }
        try { if (loud != null) loud.release(); } catch (Throwable ignored) { }
        eq = null; bass = null; virt = null; loud = null;
    }

    /** Lama: preset nomor saja. */
    static void setEq(int preset) {
        eqPreset = Math.max(0, Math.min(PRESETS.length - 1, preset));
        bands = PRESETS[eqPreset].clone();
        if (eq == null && player != null) attachEq(player.getAudioSessionId());
        applyFx();
    }

    /** Baru: {bands:[5 dB], bass:0-1000, virt:0-1000, loud:0-1000, reverb:0-6, skipSilence:bool} */
    static void setAudio(JSONObject o) {
        JSONArray b = o.optJSONArray("bands");
        if (b != null) for (int i = 0; i < 5 && i < b.length(); i++) bands[i] = Math.max(-12, Math.min(12, b.optInt(i)));
        bassLv = clamp(o.optInt("bass", bassLv));
        virtLv = clamp(o.optInt("virt", virtLv));
        loudLv = clamp(o.optInt("loud", loudLv));
        reverbPreset = Math.max(0, Math.min(6, o.optInt("reverb", reverbPreset)));
        if (o.has("karaoke")) KaraokeProcessor.enabled = o.optBoolean("karaoke", false);
        if (o.has("karaokeStrength")) KaraokeProcessor.strength = (float) Math.max(0, Math.min(1, o.optDouble("karaokeStrength", 1)));
        if (player != null) {
            player.setSkipSilenceEnabled(o.optBoolean("skipSilence", false));
            if (eq == null) attachEq(player.getAudioSessionId()); else applyFx();
        }
    }

    private static int clamp(int v) { return Math.max(0, Math.min(1000, v)); }

    private static void applyFx() {
        try {
            if (eq != null) {
                boolean flat = true;
                for (int g : bands) if (g != 0) flat = false;
                eq.setEnabled(!flat);
                short n = eq.getNumberOfBands();
                short[] range = eq.getBandLevelRange();
                for (short k = 0; k < n; k++) {
                    float pos = n <= 1 ? 0 : k * 4f / (n - 1f);
                    int lo = (int) Math.floor(pos), hi = Math.min(4, lo + 1);
                    float g = bands[lo] + (bands[hi] - bands[lo]) * (pos - lo);
                    eq.setBandLevel(k, (short) Math.max(range[0], Math.min(range[1], Math.round(g * 100))));
                }
            }
        } catch (Throwable ignored) { }
        try { if (bass != null && bass.getStrengthSupported()) { bass.setStrength((short) bassLv); bass.setEnabled(bassLv > 0); } else if (bass != null) bass.setEnabled(bassLv > 0); } catch (Throwable ignored) { }
        try { if (virt != null) { if (virt.getStrengthSupported()) virt.setStrength((short) virtLv); virt.setEnabled(virtLv > 0); } } catch (Throwable ignored) { }
        try { if (loud != null) { loud.setTargetGain(loudLv); loud.setEnabled(loudLv > 0); } } catch (Throwable ignored) { }
        try {
            if (reverbPreset > 0) {
                if (reverb == null) reverb = new PresetReverb(1, 0);
                reverb.setPreset((short) reverbPreset);
                reverb.setEnabled(true);
                if (player != null) player.setAuxEffectInfo(new AuxEffectInfo(reverb.getId(), 0.6f));
            } else if (reverb != null) {
                if (player != null) player.setAuxEffectInfo(new AuxEffectInfo(AuxEffectInfo.NO_AUX_EFFECT_ID, 0f));
                reverb.release();
                reverb = null;
            }
        } catch (Throwable ignored) { }
    }

    // ---------- putar otomatis (radio pintar) ----------
    // Saat antrean hampir habis, Fayles menambah lagu serupa sendiri (juga saat aplikasi di latar),
    // tanpa mengulang lagu yang sudah ada di antrean atau baru saja diputar.
    static volatile boolean autoplay = true;
    private static final LinkedHashSet<String> recent = new LinkedHashSet<>();
    private static volatile boolean extending;
    private static final ExecutorService bg = Executors.newSingleThreadExecutor();

    static String key(CharSequence title) {
        if (title == null) return "";
        String t = title.toString().toLowerCase(Locale.ROOT)
                .replaceAll("[(\\[][^)\\]]*[)\\]]", " ")
                .replaceAll("\\b(feat|ft)\\..*$", " ")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return t;
    }

    static synchronized void remember(String id, CharSequence title, CharSequence artist) {
        if (id != null && !id.isEmpty()) { recent.remove("i:" + id); recent.add("i:" + id); }
        String k = key(title);
        if (!k.isEmpty()) { recent.remove("t:" + k); recent.add("t:" + k); }
        while (recent.size() > 400) { String first = recent.iterator().next(); recent.remove(first); }
    }

    static void setRecent(JSONArray hist) {
        for (int i = hist.length() - 1; i >= 0; i--) {
            JSONObject o = hist.optJSONObject(i);
            if (o != null) remember(o.optString("id"), o.optString("title"), o.optString("artist"));
        }
    }

    private static synchronized boolean seen(String id, String title) {
        return recent.contains("i:" + id) || recent.contains("t:" + key(title));
    }

    static void maybeExtend(boolean ended) {
        if (player == null || !autoplay || extending) return;
        if (player.getRepeatMode() != Player.REPEAT_MODE_OFF) return;
        int n = player.getMediaItemCount(), i = player.getCurrentMediaItemIndex();
        if (n == 0 || (!ended && n - 1 - i > 2)) return;
        // kunci antrean saat ini
        final Set<String> qIds = new HashSet<>(), qTitles = new HashSet<>();
        final List<String> seeds = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            MediaItem it = player.getMediaItemAt(k);
            qIds.add(it.mediaId);
            qTitles.add(key(it.mediaMetadata.title));
        }
        for (int k = n - 1; k >= 0 && seeds.size() < 4; k--) {
            String id = player.getMediaItemAt(k).mediaId;
            if (id.matches("[\\w-]{11}") && !seeds.contains(id)) seeds.add(id);
        }
        if (seeds.isEmpty()) return;
        extending = true;
        final boolean wasEnded = ended;
        bg.execute(() -> {
            JSONArray add = new JSONArray();
            Map<String, Integer> perArtist = new HashMap<>();
            Set<String> addIds = new HashSet<>(), addTitles = new HashSet<>();
            Map<String, JSONArray> cache = new HashMap<>();
            for (int pass = 0; pass < 2 && add.length() < 3; pass++)
            for (String seed : seeds) {
                if (add.length() >= 12) break;
                try {
                    JSONArray r = cache.get(seed);
                    if (r == null) { r = Yt.next(seed); cache.put(seed, r); }
                    for (int k = 0; k < r.length() && add.length() < 12; k++) {
                        JSONObject o = r.optJSONObject(k);
                        if (o == null) continue;
                        String id = o.optString("id"), tk = key(o.optString("title"));
                        if (!id.matches("[\\w-]{11}") || tk.isEmpty()) continue;
                        if (qIds.contains(id) || qTitles.contains(tk) || addIds.contains(id) || addTitles.contains(tk)) continue;
                        if (pass == 0 && seen(id, o.optString("title"))) continue; // putaran kedua: longgarkan riwayat
                        String ar = o.optString("artist").split(",|&| x |•")[0].trim().toLowerCase(Locale.ROOT);
                        int c = perArtist.containsKey(ar) ? perArtist.get(ar) : 0;
                        if (c >= (pass == 0 ? 2 : 4)) continue; // variasi: maksimal 2 lagu per artis tiap tambahan
                        perArtist.put(ar, c + 1);
                        addIds.add(id); addTitles.add(tk);
                        add.put(o);
                    }
                } catch (Exception ignored) { }
                if (add.length() >= 6) break;
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                extending = false;
                if (player == null || add.length() == 0) return;
                List<MediaItem> list = new ArrayList<>();
                for (int k = 0; k < add.length(); k++) list.add(MainActivity.item(add.optJSONObject(k)));
                int before = player.getMediaItemCount();
                player.addMediaItems(list);
                MainActivity.appendQueueJson(add);
                MainActivity.toUi("faylesQueueAdd", add.toString());
                if (wasEnded || player.getPlaybackState() == Player.STATE_ENDED) {
                    player.seekTo(before, 0);
                    player.prepare();
                    player.play();
                }
            });
        });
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
                // Selama musik diputar, cek pesan & notifikasi tiap 1 menit (lebih cepat dari WorkManager).
                long nowMs = System.currentTimeMillis();
                if (player.isPlaying() && !Notifier.appVisible && nowMs - lastNotifCheck > 60_000) {
                    lastNotifCheck = nowMs;
                    final android.content.Context ctx = getApplicationContext();
                    bg.execute(() -> Notifier.check(ctx));
                }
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
        releaseFx();
        try { if (reverb != null) reverb.release(); } catch (Throwable ignored) { }
        reverb = null;
        if (session != null) { session.release(); session = null; }
        if (player != null) { player.release(); player = null; }
        super.onDestroy();
    }
}
