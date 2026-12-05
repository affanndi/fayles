package android.content;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/** Penyimpanan pengaturan sederhana di file (pengganti SharedPreferences Android). */
public class SharedPreferences {
    private final File file;
    private final Properties p = new Properties();

    SharedPreferences(File f) {
        file = f;
        if (f.exists()) try (InputStream in = new FileInputStream(f)) { p.load(in); } catch (Exception ignored) { }
    }

    public synchronized String getString(String k, String d) { return p.getProperty(k, d); }

    public Editor edit() { return new Editor(); }

    public class Editor {
        public Editor putString(String k, String v) { synchronized (SharedPreferences.this) { if (v == null) p.remove(k); else p.setProperty(k, v); } return this; }
        public void apply() { commit(); }
        public boolean commit() {
            synchronized (SharedPreferences.this) {
                try (OutputStream o = new FileOutputStream(file)) { p.store(o, "Fayles"); return true; } catch (Exception e) { return false; }
            }
        }
    }
}
