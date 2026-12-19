# 📸 Pro Road Cam — Standalone Android App

The APK contains the **whole app** (camera, stamping, album, routes, bulk upload, dark/light mode).
**No server / website is needed.** Photos are stored on the phone, the album details in the app's database.

```
public/                 the app UI (bundled into the APK at build time)
android/                Android shell (WebView, signed, auto-versioned)
.github/workflows/      build-apk.yml → builds RoadCam.apk + publishes a GitHub Release
server.js, fly.toml …   OPTIONAL old web server (not used by the APK)
```

## Build the APK
1. Push this folder to a **public** GitHub repo.
2. **Actions → Build Android APK → Run workflow**  (it also runs on every push to `android/` or `public/`).
3. Download **RoadCam.apk** from the **Releases** page and install it.

## Inside the app
- **Everything works offline** – capture, stamp, album, routes, bulk, re-stamp, delete.
- **Save / Share** from the preview or album → gallery (`Pictures/RoadCam`) or any app.
- **Theme**: 🌓 button (Auto → Dark → Light). Camera view always stays dark.
- **Settings → Android App**: Check update · Update · **Re-install app** · Clear cache.
  Builds are all signed with the same key, so updates install **over** the app and your album is kept.
- **Export** (album menu) saves a JSON list of photo details to `Download/RoadCam`.

⚠ Album photos live in the app's private storage. **Uninstalling the app deletes them** – use *Save* to
copy photos to the gallery first, and use *Re-install app* (not uninstall) to repair the app.
