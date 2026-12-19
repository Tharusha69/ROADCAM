package com.mbm.roadcam;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-app update / re-install.
 * Looks at the newest GitHub Release of this repo, downloads RoadCam.apk and hands it to the
 * Android package installer. The APK is signed with the same key every time, so it installs
 * OVER the current app and all app data (login, settings, local storage) is kept.
 */
class Updater {

    private final MainActivity act;
    private final AppBridge bridge;
    private volatile boolean busy = false;

    Updater(MainActivity act, AppBridge bridge) { this.act = act; this.bridge = bridge; }

    // -------------------------------------------------------------- check
    void check() {
        new Thread(() -> {
            try {
                bridge.callJs("_onUpdate", fetchLatest().toString());
            } catch (Exception e) {
                bridge.callJs("_onUpdate", err(e.getMessage()));
            }
        }, "rc-check").start();
    }

    private JSONObject fetchLatest() throws Exception {
        String repo = BuildConfig.GITHUB_REPO;
        if (repo == null || repo.isEmpty()) throw new Exception("GitHub repo is not configured in this build");

        HttpURLConnection c = (HttpURLConnection) new URL("https://api.github.com/repos/" + repo + "/releases/latest").openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "RoadCam-App/" + BuildConfig.VERSION_NAME);
        int code = c.getResponseCode();
        if (code == 404) throw new Exception("No release published yet (run the GitHub workflow first)");
        if (code != 200) throw new Exception("GitHub answered HTTP " + code);

        StringBuilder sb = new StringBuilder();
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n, "UTF-8"));
        }
        JSONObject rel = new JSONObject(sb.toString());
        String tag = rel.optString("tag_name", "");
        String body = rel.optString("body", "");

        String apk = null; long size = 0;
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").toLowerCase().endsWith(".apk")) {
                    apk = a.optString("browser_download_url");
                    size = a.optLong("size");
                    break;
                }
            }
        }
        if (apk == null) throw new Exception("Latest release has no APK file");

        int latestCode = 0;
        Matcher m = Pattern.compile("versionCode\\s*=\\s*(\\d+)").matcher(body);
        if (m.find()) latestCode = Integer.parseInt(m.group(1));
        else {
            Matcher t = Pattern.compile("(\\d+)$").matcher(tag);
            if (t.find()) latestCode = Integer.parseInt(t.group(1));
        }

        JSONObject o = new JSONObject();
        o.put("tag", tag);
        o.put("versionName", tag.startsWith("v") ? tag.substring(1) : tag);
        o.put("versionCode", latestCode);
        o.put("url", apk);
        o.put("size", size);
        o.put("newer", latestCode > BuildConfig.VERSION_CODE);
        return o;
    }

    // -------------------------------------------------------------- install / re-install
    void install(final boolean force) {
        if (busy) return;

        // Android asks once for "Install unknown apps" permission for this app
        if (!act.getPackageManager().canRequestPackageInstalls()) {
            act.runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + act.getPackageName()));
                    act.startActivity(i);
                } catch (Exception ignored) { }
            });
            bridge.callJs("_onInstall", err("Allow \"Install unknown apps\" for Pro Road Cam, come back and tap again"));
            return;
        }

        busy = true;
        new Thread(() -> {
            try {
                JSONObject latest = fetchLatest();
                if (!force && !latest.optBoolean("newer")) {
                    bridge.callJs("_onInstall", err("Already on the latest version"));
                    return;
                }
                File apk = download(latest.getString("url"), latest.optLong("size"));
                verify(apk);
                launchInstaller(apk);
                bridge.callJs("_onInstall", "{\"ok\":true}");
            } catch (Exception e) {
                bridge.callJs("_onInstall", err(e.getMessage()));
            } finally {
                busy = false;
            }
        }, "rc-install").start();
    }

    private File download(String url, long expected) throws Exception {
        File dir = new File(act.getCacheDir(), "apk");
        if (!dir.exists()) dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        File out = new File(dir, "RoadCam.apk");

        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();   // follows GitHub's https redirect
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "RoadCam-App/" + BuildConfig.VERSION_NAME);
        if (c.getResponseCode() != 200) throw new Exception("Download failed (HTTP " + c.getResponseCode() + ")");
        long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : expected;

        long done = 0; int lastPct = -1;
        try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                done += n;
                int pct = total > 0 ? (int) (done * 100 / total) : -1;
                if (pct != lastPct) { lastPct = pct; bridge.progress(pct, "Downloading"); }
            }
        }
        if (total > 0 && out.length() != total) throw new Exception("Download incomplete, try again");
        return out;
    }

    /** Make sure the file is a real APK of THIS app (same package) before handing it to Android. */
    private void verify(File apk) throws Exception {
        PackageManager pm = act.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        if (pi == null) throw new Exception("Downloaded file is not a valid APK");
        if (!act.getPackageName().equals(pi.packageName)) throw new Exception("APK belongs to a different app");
    }

    private void launchInstaller(File apk) {
        final Uri uri = FileProvider.getUriForFile(act, act.getPackageName() + ".fileprovider", apk);
        act.runOnUiThread(() -> {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        });
    }

    private static String err(String m) {
        try { return new JSONObject().put("error", m == null ? "Unknown error" : m).toString(); }
        catch (Exception e) { return "{\"error\":\"error\"}"; }
    }
}
