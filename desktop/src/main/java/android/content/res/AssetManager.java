package android.content.res;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/** Membaca file tampilan (index.html, gambar) dari dalam paket aplikasi PC. */
public class AssetManager {
    public InputStream open(String name) throws IOException {
        if (name.contains("..")) throw new FileNotFoundException(name);
        InputStream in = AssetManager.class.getResourceAsStream("/assets/" + name);
        if (in == null) throw new FileNotFoundException(name);
        return in;
    }
}
