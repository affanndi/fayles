package android.content;

import android.content.res.AssetManager;

import java.io.File;

/** Pengganti kecil Context Android untuk versi PC (hanya yang dipakai Fayles). */
public class Context {
    public static final int MODE_PRIVATE = 0;
    private final File dir;
    private final AssetManager assets = new AssetManager();

    public Context(File dir) { this.dir = dir; dir.mkdirs(); }

    public Context getApplicationContext() { return this; }

    public AssetManager getAssets() { return assets; }

    public File getFilesDir() { return dir; }

    public SharedPreferences getSharedPreferences(String name, int mode) { return new SharedPreferences(new File(dir, name + ".properties")); }
}
