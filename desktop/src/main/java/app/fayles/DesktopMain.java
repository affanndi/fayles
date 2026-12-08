package app.fayles;

import android.content.Context;

import java.awt.Desktop;
import java.io.File;
import java.io.RandomAccessFile;
import java.net.URI;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.JOptionPane;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * Fayles untuk PC. Menjalankan server lokal yang sama dengan versi Android (127.0.0.1, jalur bertoken acak),
 * lalu membuka tampilannya di jendela aplikasi Microsoft Edge / Google Chrome (mode --app, profil sendiri).
 * Tidak ada yang dipasang ke browser pengguna, dan tidak ada port yang terbuka ke jaringan.
 */
public final class DesktopMain {
    private DesktopMain() { }

    static final String VER = System.getProperty("fayles.ver", "1.0");

    /** "1.15" → 15 (nomor build PC). */
    static int build(String v) {
        try { return Integer.parseInt(v.trim().replaceAll("^.*\\.", "").replaceAll("\\D", "")); } catch (Exception e) { return 0; }
    }

    public static void main(String[] args) {
        try {
            run();
        } catch (Throwable t) {
            try { JOptionPane.showMessageDialog(null, "Fayles gagal dibuka:\n" + t, "Fayles", JOptionPane.ERROR_MESSAGE); } catch (Throwable ignored) { }
            System.exit(1);
        }
    }

    private static File dataDir() {
        String appData = System.getenv("APPDATA");
        File base = appData != null ? new File(appData) : new File(System.getProperty("user.home"), ".config");
        File d = new File(base, "Fayles");
        d.mkdirs();
        return d;
    }

    private static void run() throws Exception {
        System.setProperty("java.net.useSystemProxies", "true");
        File dir = dataDir();
        File urlFile = new File(dir, "url.txt");

        // Satu jendela saja: kalau Fayles sudah berjalan, buka lagi jendelanya.
        RandomAccessFile lockRaf = new RandomAccessFile(new File(dir, "fayles.lock"), "rw");
        FileLock lock = lockRaf.getChannel().tryLock();
        if (lock == null) {
            String[] old = urlFile.exists() ? new String(Files.readAllBytes(urlFile.toPath()), StandardCharsets.UTF_8).trim().split("\n") : new String[0];
            String oldUrl = old.length > 0 ? old[0].trim() : "", oldVer = old.length > 1 ? old[1].trim() : "0";
            if (build(VER) > build(oldVer) && !oldUrl.isEmpty()) {
                // Versi lama masih berjalan di latar: minta berhenti, lalu jalankan versi baru ini.
                try { HttpURLConnection c = (HttpURLConnection) new URL(oldUrl + "api/quit").openConnection(); c.setConnectTimeout(2000); c.setReadTimeout(3000); c.getResponseCode(); c.disconnect(); } catch (Exception ignored) { }
                for (int i = 0; i < 16 && lock == null; i++) { Thread.sleep(250); lock = lockRaf.getChannel().tryLock(); }
                if (lock == null) {
                    // Versi lama (≤ 1.14) belum mengenal perintah berhenti: tutup proses Fayles.exe lama.
                    long me = ProcessHandle.current().pid();
                    ProcessHandle.allProcesses().filter(ph -> ph.pid() != me).forEach(ph -> {
                        String cmd = ph.info().command().orElse("");
                        String name = new File(cmd).getName();
                        if (name.equalsIgnoreCase("Fayles.exe")) ph.destroy();
                    });
                    for (int i = 0; i < 24 && lock == null; i++) { Thread.sleep(250); lock = lockRaf.getChannel().tryLock(); }
                }
            }
            if (lock == null) {
                if (!oldUrl.isEmpty()) openWindow(oldUrl, dir, false);
                System.exit(0);
                return;
            }
        }

        makeShortcut(dir);
        LocalServer.desktop = true;
        Np.init();
        LocalServer server = new LocalServer(new Context(dir));
        String url = server.base();
        Files.write(urlFile.toPath(), (url + "\n" + VER).getBytes(StandardCharsets.UTF_8));
        LocalServer.deskHook = DesktopMain::hook;
        LocalServer.discordHook = Discord::update;

        Process p = openWindow(url, dir, true);
        if (p != null) {
            // Jendela aplikasi ditutup = Fayles selesai.
            p.waitFor();
            // Edge/Chrome kadang menyerahkan jendela ke proses lain; tunggu sampai tampilan benar-benar diam.
            idleExit(120_000);
        } else {
            idleExit(300_000);
        }
    }

    /** Sekali saja: buat pintasan Fayles di Desktop (berguna untuk versi portable). */
    private static void makeShortcut(File dir) {
        try {
            File flag = new File(dir, "pintasan.ok");
            String exe = System.getProperty("jpackage.app-path");
            if (exe == null || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return;
            String mark = VER + "|" + exe;
            String prev = flag.exists() ? new String(Files.readAllBytes(flag.toPath()), StandardCharsets.UTF_8).trim() : "";
            if (prev.equals(mark)) return;
            // Pintasan lama boleh diganti hanya oleh versi yang sama atau lebih baru.
            if (prev.contains("|") && build(prev.substring(0, prev.indexOf('|'))) > build(VER)) return;
            String ps = "$s=(New-Object -ComObject WScript.Shell).CreateShortcut([Environment]::GetFolderPath('Desktop')+'\\Fayles.lnk');"
                    + "$s.TargetPath='" + exe.replace("'", "''") + "';$s.WorkingDirectory='" + new File(exe).getParent().replace("'", "''") + "';"
                    + "$s.IconLocation='" + exe.replace("'", "''") + ",0';$s.Description='Fayles - musik tanpa iklan';$s.Save()";
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (p.waitFor() == 0) Files.write(flag.toPath(), mark.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }

    /* ---------- Pembaruan otomatis versi PC ---------- */
    private static volatile String upState = "idle", upErr = "";
    private static volatile int upPct;
    private static volatile JSONObject latest;
    private static volatile long latestAt;

    static String hook(String what) {
        try {
            if (what.startsWith("quit|")) {
                new Thread(() -> { try { Thread.sleep(300); } catch (InterruptedException ignored) { } System.exit(0); }).start();
                return "{\"ok\":true}";
            }
            if (what.endsWith("|POST")) {
                JSONObject l = latestRelease();
                if (l == null || build(l.optString("ver")) <= build(VER)) return new JSONObject().put("ok", false).put("message", "Sudah versi terbaru").toString();
                if (!"download".equals(upState) && !"launch".equals(upState)) {
                    upState = "download"; upPct = 0; upErr = "";
                    new Thread(() -> download(l), "fayles-update").start();
                }
                return new JSONObject().put("ok", true).toString();
            }
            JSONObject l = latestRelease();
            JSONObject o = new JSONObject().put("ok", true).put("ver", VER).put("state", upState).put("pct", upPct).put("error", upErr);
            if (l != null) o.put("latest", l.optString("ver")).put("newer", build(l.optString("ver")) > build(VER)).put("page", l.optString("page"));
            return o.toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    /** Rilis PC terbaru (tag pc-v1.N) dari GitHub, disimpan 1 jam. */
    private static JSONObject latestRelease() {
        if (latest != null && System.currentTimeMillis() - latestAt < 3600_000L) return latest;
        String repo = BuildConfig.REPO;
        if (repo.isEmpty()) return null;
        try {
            Map<String, String> h = new HashMap<>();
            h.put("Accept", "application/vnd.github+json");
            h.put("User-Agent", "Fayles-PC");
            String s = Yt.http("GET", "https://api.github.com/repos/" + repo + "/releases?per_page=30", null, h);
            if (s == null) return latest;
            JSONArray rels = new JSONArray(s);
            JSONObject best = null;
            for (int k = 0; k < rels.length(); k++) {
                JSONObject r = rels.optJSONObject(k);
                if (r == null || r.optBoolean("draft") || r.optBoolean("prerelease")) continue;
                String tag = r.optString("tag_name");
                if (!tag.startsWith("pc-v")) continue;
                String setup = "";
                JSONArray as = r.optJSONArray("assets");
                if (as != null) for (int i = 0; i < as.length(); i++) {
                    JSONObject a = as.optJSONObject(i);
                    String n = a == null ? "" : a.optString("name");
                    if (n.startsWith("Fayles-PC-Setup-") && n.endsWith(".exe")) setup = a.optString("browser_download_url");
                }
                String v = tag.substring(4);
                if (best == null || build(v) > build(best.optString("ver")))
                    best = new JSONObject().put("ver", v).put("setup", setup).put("page", r.optString("html_url"));
            }
            latest = best;
            latestAt = System.currentTimeMillis();
        } catch (Exception ignored) { }
        return latest;
    }

    private static void download(JSONObject l) {
        try {
            String src = l.optString("setup");
            String repo = BuildConfig.REPO;
            // Hanya unduh pemasang resmi dari rilis repo Fayles sendiri.
            if (src.isEmpty() || !src.startsWith("https://github.com/" + repo + "/releases/download/")) throw new Exception("Pemasang tidak ditemukan di rilis");
            File out = new File(System.getProperty("java.io.tmpdir"), "Fayles-PC-Setup-" + l.optString("ver").replaceAll("[^0-9.]", "") + ".exe");
            URL u = new URL(src);
            HttpURLConnection c = null;
            for (int hop = 0; hop < 6; hop++) {
                c = (HttpURLConnection) u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "Fayles-PC");
                int code = c.getResponseCode();
                if (code / 100 == 3) {
                    URL next = new URL(u, c.getHeaderField("Location"));
                    if (!"https".equals(next.getProtocol())) throw new Exception("Alamat unduhan tidak aman");
                    c.disconnect();
                    u = next;
                    continue;
                }
                if (code != 200) throw new Exception("Unduhan gagal (" + code + ")");
                break;
            }
            long total = c.getContentLengthLong(), got = 0;
            try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fo.write(buf, 0, n);
                    got += n;
                    if (total > 0) upPct = (int) (got * 100 / total);
                }
            }
            if (got < 1_000_000) throw new Exception("File pembaruan tidak lengkap");
            upState = "launch";
            upPct = 100;
            new ProcessBuilder("cmd", "/c", "start", "", out.getAbsolutePath()).start();
            Thread.sleep(2500);
            System.exit(0);
        } catch (Exception e) {
            upErr = String.valueOf(e.getMessage());
            upState = "error";
        }
    }

    private static void idleExit(long idleMs) throws InterruptedException {
        while (true) {
            Thread.sleep(15_000);
            if (System.currentTimeMillis() - LocalServer.lastHit > idleMs) System.exit(0);
        }
    }

    /** Buka jendela aplikasi. Mengembalikan proses browser bila memakai profil khusus Fayles. */
    private static Process openWindow(String url, File dir, boolean first) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> browsers = new ArrayList<>();
        if (os.contains("win")) {
            String pf = System.getenv("ProgramFiles"), pf86 = System.getenv("ProgramFiles(x86)"), local = System.getenv("LOCALAPPDATA");
            for (String root : new String[]{pf86, pf, local}) {
                if (root == null) continue;
                browsers.add(root + "\\Microsoft\\Edge\\Application\\msedge.exe");
                browsers.add(root + "\\Google\\Chrome\\Application\\chrome.exe");
                browsers.add(root + "\\BraveSoftware\\Brave-Browser\\Application\\brave.exe");
            }
        } else if (os.contains("mac")) {
            browsers.add("/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge");
            browsers.add("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
        } else {
            for (String b : new String[]{"/usr/bin/microsoft-edge", "/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/chromium-browser"}) browsers.add(b);
        }
        File profile = new File(dir, "jendela");
        for (String b : browsers) {
            if (!new File(b).isFile()) continue;
            try {
                List<String> cmd = new ArrayList<>();
                cmd.add(b);
                cmd.add("--app=" + url);
                cmd.add("--user-data-dir=" + profile.getAbsolutePath());
                cmd.add("--no-first-run");
                cmd.add("--no-default-browser-check");
                cmd.add("--disable-features=Translate");
                cmd.add("--autoplay-policy=no-user-gesture-required");
                if (first) cmd.add("--window-size=1280,820");
                return new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            } catch (Exception ignored) { }
        }
        try { Desktop.getDesktop().browse(new URI(url)); } catch (Exception e) {
            JOptionPane.showMessageDialog(null, "Buka alamat ini di browser:\n" + url, "Fayles", JOptionPane.INFORMATION_MESSAGE);
        }
        return null;
    }
}
