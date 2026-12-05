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

/**
 * Fayles untuk PC. Menjalankan server lokal yang sama dengan versi Android (127.0.0.1, jalur bertoken acak),
 * lalu membuka tampilannya di jendela aplikasi Microsoft Edge / Google Chrome (mode --app, profil sendiri).
 * Tidak ada yang dipasang ke browser pengguna, dan tidak ada port yang terbuka ke jaringan.
 */
public final class DesktopMain {
    private DesktopMain() { }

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
            if (urlFile.exists()) openWindow(new String(Files.readAllBytes(urlFile.toPath()), StandardCharsets.UTF_8).trim(), dir, false);
            System.exit(0);
            return;
        }

        makeShortcut(dir);
        LocalServer.desktop = true;
        Np.init();
        LocalServer server = new LocalServer(new Context(dir));
        String url = server.base();
        Files.write(urlFile.toPath(), url.getBytes(StandardCharsets.UTF_8));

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
            if (flag.exists() || exe == null || !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return;
            String desk = System.getenv("USERPROFILE") + "\\Desktop\\Fayles.lnk";
            if (new File(desk).exists()) { flag.createNewFile(); return; }
            String ps = "$s=(New-Object -ComObject WScript.Shell).CreateShortcut([Environment]::GetFolderPath('Desktop')+'\\Fayles.lnk');"
                    + "$s.TargetPath='" + exe.replace("'", "''") + "';$s.WorkingDirectory='" + new File(exe).getParent().replace("'", "''") + "';"
                    + "$s.IconLocation='" + exe.replace("'", "''") + ",0';$s.Description='Fayles - musik tanpa iklan';$s.Save()";
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (p.waitFor() == 0) flag.createNewFile();
        } catch (Throwable ignored) { }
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
