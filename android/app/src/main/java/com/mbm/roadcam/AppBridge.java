package com.mbm.roadcam;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Everything the web page can call through window.AndroidApp */
public class AppBridge {

    private final MainActivity act;
    private final WebView web;
    private final Updater updater;

    private static class Incoming { File file; String name; String mime; OutputStream out; }
    private final Map<String, Incoming> incoming = new HashMap<>();
    private final List<File> shareQueue = new ArrayList<>();

    AppBridge(MainActivity act, WebView web) {
        this.act = act;
        this.web = web;
        this.updater = new Updater(act, this);
    }

    // ---------------------------------------------------------------- info / theme
    @JavascriptInterface
    public String info() {
        try {
            JSONObject o = new JSONObject();
            o.put("versionName", BuildConfig.VERSION_NAME);
            o.put("versionCode", BuildConfig.VERSION_CODE);
            o.put("repo", BuildConfig.GITHUB_REPO);
            o.put("standalone", true);
            o.put("sdk", Build.VERSION.SDK_INT);
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    /** true = the app runs on its own (bundled web app, photos stored on the phone, no server) */
    @JavascriptInterface
    public boolean standalone() { return true; }

    @JavascriptInterface
    public boolean systemIsDark() { return act.isSystemDark(); }

    @JavascriptInterface
    public void setTheme(final String mode) {
        act.runOnUiThread(() -> act.applyBarColors("dark".equals(mode)));
    }

    @JavascriptInterface
    public void toast(final String msg) {
        act.runOnUiThread(() -> Toast.makeText(act, msg, Toast.LENGTH_SHORT).show());
    }

    @JavascriptInterface
    public void clearCache() {
        act.runOnUiThread(() -> { web.clearCache(true); Toast.makeText(act, "Cache cleared", Toast.LENGTH_SHORT).show(); });
    }

    // ---------------------------------------------------------------- file transfer (chunked)
    @JavascriptInterface
    public String fileBegin(String name, String mime) {
        try {
            File dir = new File(act.getCacheDir(), "incoming");
            if (!dir.exists()) dir.mkdirs();
            Incoming in = new Incoming();
            in.name = safeName(name);
            in.mime = (mime == null || mime.isEmpty()) ? "application/octet-stream" : mime;
            in.file = new File(dir, UUID.randomUUID().toString());
            in.out = new FileOutputStream(in.file);
            String tok = UUID.randomUUID().toString();
            synchronized (incoming) { incoming.put(tok, in); }
            return tok;
        } catch (Exception e) { return "ERR " + e.getMessage(); }
    }

    @JavascriptInterface
    public void fileChunk(String token, String b64) {
        Incoming in; synchronized (incoming) { in = incoming.get(token); }
        if (in == null) return;
        try { in.out.write(Base64.decode(b64, Base64.DEFAULT)); } catch (Exception ignored) { }
    }

    @JavascriptInterface
    public String fileEnd(String token, String mode) {
        Incoming in; synchronized (incoming) { in = incoming.remove(token); }
        if (in == null) return "ERR unknown token";
        try {
            in.out.close();
            if ("store".equals(mode)) {                      // keep inside the app (album photos)
                File dir = new File(act.getFilesDir(), "uploads");
                if (!dir.exists()) dir.mkdirs();
                File dst = new File(dir, in.name);
                if (!in.file.renameTo(dst)) { copy(in.file, dst); in.file.delete(); }
                return "OK";
            }
            if ("queue".equals(mode)) {
                File dir = new File(act.getCacheDir(), "share");
                if (!dir.exists()) dir.mkdirs();
                File dst = new File(dir, in.name);
                if (dst.exists()) dst = new File(dir, System.currentTimeMillis() + "_" + in.name);
                if (!in.file.renameTo(dst)) { copy(in.file, dst); in.file.delete(); }
                synchronized (shareQueue) { shareQueue.add(dst); }
                return "OK";
            }
            String where = saveToGallery(in);
            in.file.delete();
            return "OK " + where;
        } catch (Exception e) {
            in.file.delete();
            return "ERR " + e.getMessage();
        }
    }

    @JavascriptInterface
    public void deleteStored(String name) {
        try {
            File f = new File(new File(act.getFilesDir(), "uploads"), new File(name).getName());
            if (f.isFile()) f.delete();
        } catch (Exception ignored) { }
    }

    @JavascriptInterface
    public void clearQueue() {
        synchronized (shareQueue) {
            for (File f : shareQueue) f.delete();
            shareQueue.clear();
        }
    }

    @JavascriptInterface
    public void shareQueued(final String title) {
        final List<File> files;
        synchronized (shareQueue) { files = new ArrayList<>(shareQueue); }
        if (files.isEmpty()) return;
        act.runOnUiThread(() -> {
            try {
                String auth = act.getPackageName() + ".fileprovider";
                ArrayList<Uri> uris = new ArrayList<>();
                boolean allImages = true;
                for (File f : files) {
                    uris.add(FileProvider.getUriForFile(act, auth, f));
                    if (!f.getName().toLowerCase().matches(".*\\.(jpe?g|png|webp)$")) allImages = false;
                }
                Intent i;
                if (uris.size() == 1) {
                    i = new Intent(Intent.ACTION_SEND);
                    i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                } else {
                    i = new Intent(Intent.ACTION_SEND_MULTIPLE);
                    i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                }
                i.setType(allImages ? "image/*" : "*/*");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                android.content.ClipData clip = android.content.ClipData.newRawUri("", uris.get(0));
                for (int k = 1; k < uris.size(); k++) clip.addItem(new android.content.ClipData.Item(uris.get(k)));
                i.setClipData(clip);
                act.startActivity(Intent.createChooser(i, title == null ? "Share" : title));
            } catch (Exception e) {
                Toast.makeText(act, "Share failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
    }

    // ---------------------------------------------------------------- update / reinstall
    @JavascriptInterface
    public void checkUpdate() { updater.check(); }

    @JavascriptInterface
    public void installUpdate(boolean force) { updater.install(force); }

    // ---------------------------------------------------------------- JS callbacks
    void callJs(final String fn, final String jsonArg) {
        final String js = "window.RCNative&&RCNative." + fn + "(" + JSONObject.quote(jsonArg) + ")";
        act.runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    void progress(final int pct, final String text) {
        final String js = "window.RCNative&&RCNative._onProgress(" + pct + "," + JSONObject.quote(text) + ")";
        act.runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    // ---------------------------------------------------------------- helpers
    private static String safeName(String n) {
        if (n == null || n.trim().isEmpty()) n = "RoadCam_" + System.currentTimeMillis() + ".jpg";
        return n.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static void copy(File a, File b) throws Exception {
        try (InputStream in = new FileInputStream(a); OutputStream out = new FileOutputStream(b)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Photos -> Pictures/RoadCam, anything else (zip) -> Download/RoadCam. */
    private String saveToGallery(Incoming in) throws Exception {
        boolean image = in.mime.startsWith("image/");
        String folder = image ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_DOWNLOADS;

        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver cr = act.getContentResolver();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, in.name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, in.mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder + "/RoadCam");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri collection = image
                    ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri uri = cr.insert(collection, v);
            if (uri == null) throw new Exception("MediaStore insert failed");
            try (InputStream src = new FileInputStream(in.file); OutputStream dst = cr.openOutputStream(uri)) {
                byte[] buf = new byte[65536]; int n;
                while ((n = src.read(buf)) > 0) dst.write(buf, 0, n);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, v, null, null);
            return folder + "/RoadCam/" + in.name;
        }

        // Android 8 - 9 (needs WRITE_EXTERNAL_STORAGE, requested at start-up)
        File dir = new File(Environment.getExternalStoragePublicDirectory(folder), "RoadCam");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("Cannot create " + dir);
        File dst = new File(dir, in.name);
        copy(in.file, dst);
        android.media.MediaScannerConnection.scanFile(act, new String[]{dst.getAbsolutePath()}, new String[]{in.mime}, null);
        return dst.getAbsolutePath();
    }
}
