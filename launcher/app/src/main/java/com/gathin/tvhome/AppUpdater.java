package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Local patch, not upstream: updates the launcher from its GitHub releases, the way SmartTube UI Mod does. The
 * manifest is update/liquidos.json in the repository, in SmartTube's format:
 * <pre>
 * {
 *   "package": { "downloadUrlList": ["https://github.com/.../liquidOS-0.9.16.apk"] },
 *   "Beta 0.9.16": { "versionCode": 16, "changelog": ["..."], "changelog_ru": ["..."] },
 *   "Beta 0.9.15": { ... }
 * }
 * </pre>
 * The newest versionCode wins; the changelog shown is every version newer than the installed one, in the app's
 * language when there is a changelog_xx for it. Home checks at most every {@link #INTERVAL_MS} when the automatic
 * check is on (Launcher settings, About), and offers each new version once a day until it is installed. The APK is
 * downloaded to the app's cache, checked to be this package with a higher versionCode, and handed to the system's
 * package installer; Android itself refuses one signed with a different key.
 */
final class AppUpdater {
    private static final String TAG = "AppUpdater";
    static final String MANIFEST_URL = "https://raw.githubusercontent.com/KirillCh143/liquidOS/main/update/liquidos.json";
    private static final long INTERVAL_MS = 6 * 60 * 60 * 1000L;
    /** "Later" on Home's offer: the same version is offered again after this long. */
    private static final long SNOOZE_MS = 24 * 60 * 60 * 1000L;
    private static final int MAX_APK_BYTES = 64 * 1024 * 1024;

    static final String AUTO_KEY = "update_auto_check";
    private static final String LAST_CHECK_KEY = "update_last_check";
    private static final String SNOOZED_CODE_KEY = "update_snoozed_code";
    private static final String SNOOZED_AT_KEY = "update_snoozed_at";
    /** The newest versionCode the last good check found on GitHub (0: none newer); the red dots follow it. */
    private static final String AVAILABLE_KEY = "update_available_code";
    /** The rest of that release, so "Install update" in Settings can install it without asking GitHub again. */
    private static final String AVAILABLE_NAME_KEY = "update_available_name";
    private static final String AVAILABLE_URLS_KEY = "update_available_urls";
    private static final String AVAILABLE_LOG_KEY = "update_available_changelog";

    static final class Release {
        final String versionName;
        final int versionCode;
        final List<String> changelog;
        final List<String> urls;

        Release(String versionName, int versionCode, List<String> changelog, List<String> urls) {
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.changelog = changelog;
            this.urls = urls;
        }
    }

    interface CheckListener {
        /** release is null when the installed version is the newest; error is true when the check failed. */
        void onResult(Release release, boolean error);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;
    /** The release waiting while the person allows "Install unknown apps"; installed on their return. */
    private static Release pending;

    private AppUpdater() {}

    /** A newer version was found and is not installed yet: Home's clock pill, the quick panel's Home screen tile
     *  and About in Launcher settings carry a red dot (UpdateBadge). */
    static boolean hasUpdate(Context context) {
        return prefs(context).getInt(AVAILABLE_KEY, 0) > currentVersionCode(context);
    }

    private static void remember(Context context, Release found) {
        SharedPreferences.Editor e = prefs(context).edit();
        if (found == null) {
            e.putInt(AVAILABLE_KEY, 0).remove(AVAILABLE_NAME_KEY).remove(AVAILABLE_URLS_KEY).remove(AVAILABLE_LOG_KEY);
        } else {
            e.putInt(AVAILABLE_KEY, found.versionCode).putString(AVAILABLE_NAME_KEY, found.versionName)
                    .putString(AVAILABLE_URLS_KEY, android.text.TextUtils.join("\n", found.urls))
                    .putString(AVAILABLE_LOG_KEY, android.text.TextUtils.join("\n", found.changelog));
        }
        e.apply();
    }

    /** Settings' "Install update": the release the last check found, straight to the download and the installer;
     *  without one on record, a check as before. */
    static void installAvailable(Activity activity, Runnable done) {
        SharedPreferences p = prefs(activity);
        String urls = p.getString(AVAILABLE_URLS_KEY, "");
        if (!hasUpdate(activity) || urls.isEmpty()) {
            checkNow(activity, done);
            return;
        }
        String log = p.getString(AVAILABLE_LOG_KEY, "");
        install(activity, new Release(p.getString(AVAILABLE_NAME_KEY, ""), p.getInt(AVAILABLE_KEY, 0),
                log.isEmpty() ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(log.split("\n"))),
                new ArrayList<>(java.util.Arrays.asList(urls.split("\n")))));
    }

    static boolean autoCheck(Context context) {
        return prefs(context).getBoolean(AUTO_KEY, true);
    }

    static void setAutoCheck(Context context, boolean on) {
        prefs(context).edit().putBoolean(AUTO_KEY, on).apply();
    }

    /** Home's quiet check: only with the automatic check on, not more often than INTERVAL_MS, and a found version
     *  is offered only if it was not put off with "Later" in the last day. Nothing is said when there is nothing. */
    static void checkFromHome(Activity home, Runnable changed) {
        SharedPreferences p = prefs(home);
        long now = System.currentTimeMillis();
        if (!autoCheck(home) || busy || now - p.getLong(LAST_CHECK_KEY, 0) < INTERVAL_MS) return;
        check(home, (release, error) -> {
            if (error) return;   // try again on a later resume, after INTERVAL_MS
            p.edit().putLong(LAST_CHECK_KEY, System.currentTimeMillis()).apply();
            if (changed != null) changed.run();
            if (release == null || home.isFinishing() || home.isDestroyed() || !home.hasWindowFocus()) return;
            if (p.getInt(SNOOZED_CODE_KEY, 0) == release.versionCode
                    && System.currentTimeMillis() - p.getLong(SNOOZED_AT_KEY, 0) < SNOOZE_MS) return;
            offer(home, release, true);
        });
    }

    /** Settings' "Check for updates": always asks the server, and says what it found. */
    static void checkNow(Activity activity, Runnable done) {
        if (busy) return;
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
        check(activity, (release, error) -> {
            if (done != null) done.run();   // after the found version is recorded, so a red dot can follow it
            if (activity.isFinishing() || activity.isDestroyed()) return;
            if (error) {
                Toast.makeText(activity, R.string.update_check_failed, Toast.LENGTH_LONG).show();
                return;
            }
            prefs(activity).edit().putLong(LAST_CHECK_KEY, System.currentTimeMillis()).apply();
            if (release == null) Toast.makeText(activity, R.string.update_latest, Toast.LENGTH_LONG).show();
            else offer(activity, release, false);
        });
    }

    /** The newer version with its changelog, and Install / Later. */
    static void offer(Activity activity, Release release, boolean fromHome) {
        StringBuilder text = new StringBuilder();
        for (String line : release.changelog) {
            if (text.length() > 0) text.append("\n\n");
            text.append("•  ").append(line);
        }
        if (text.length() == 0) text.append(activity.getString(R.string.update_no_changelog));
        new AlertDialog.Builder(activity, R.style.SettingsDialog)
                .setTitle(activity.getString(R.string.update_found_title, release.versionName))
                .setMessage(text)
                .setPositiveButton(R.string.update_install, (d, w) -> install(activity, release))
                .setNegativeButton(R.string.update_later, (d, w) -> {
                    if (fromHome) {
                        prefs(activity).edit().putInt(SNOOZED_CODE_KEY, release.versionCode)
                                .putLong(SNOOZED_AT_KEY, System.currentTimeMillis()).apply();
                    }
                })
                .show();
    }

    /** Downloads the APK and opens the system installer with it. */
    static void install(Activity activity, Release release) {
        if (busy) return;
        Context app = activity.getApplicationContext();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !app.getPackageManager().canRequestPackageInstalls()) {
            // "Install unknown apps" is off for the launcher: the TV's own switch for it, then Install again.
            Toast.makeText(activity, R.string.update_allow_install, Toast.LENGTH_LONG).show();
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + app.getPackageName())));
                pending = release;
                return;
            } catch (RuntimeException e) {
                // No such screen on this TV: the package installer asks for the permission itself.
            }
        }
        busy = true;
        Toast.makeText(activity, R.string.update_downloading, Toast.LENGTH_LONG).show();
        new Thread(() -> {
            File apk = null;
            for (String url : release.urls) {
                apk = download(app, url, release.versionCode);
                if (apk != null) break;
            }
            final File ready = apk;
            MAIN.post(() -> {
                busy = false;
                if (ready == null) {
                    Toast.makeText(app, R.string.update_download_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                Uri uri = UpdateFileProvider.uriFor(app, ready);
                Intent intent = new Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try {
                    app.startActivity(intent);
                } catch (RuntimeException e) {
                    Log.w(TAG, "No package installer", e);
                    Toast.makeText(app, R.string.not_available, Toast.LENGTH_LONG).show();
                }
            });
        }, "AppUpdate").start();
    }

    /** Called from onResume: back from "Install unknown apps" with it now allowed, the update goes on by itself. */
    static void resumePending(Activity activity) {
        Release release = pending;
        if (release == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        pending = null;
        if (activity.getPackageManager().canRequestPackageInstalls()) install(activity, release);
    }

    // ---- the manifest ----------------------------------------------------------------------------

    private static void check(Context context, CheckListener listener) {
        busy = true;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            Release release = null;
            boolean error = false;
            try {
                File test = new File(app.getFilesDir(), TEST_MANIFEST);
                byte[] bytes = debuggable(app) && test.isFile() ? readFile(test)
                        : get(MANIFEST_URL + "?t=" + System.currentTimeMillis() / 60000, 1024 * 1024, null);
                if (bytes == null) error = true;
                else release = parse(app, new String(bytes, StandardCharsets.UTF_8));
            } catch (Exception e) {
                Log.w(TAG, "Update check failed", e);
                error = true;
            }
            final Release found = release;
            final boolean failed = error;
            MAIN.post(() -> {
                busy = false;
                if (!failed) remember(app, found);
                listener.onResult(found, failed);
            });
        }, "AppUpdateCheck").start();
    }

    /** The newest release in the manifest if it is newer than this build, else null. */
    static Release parse(Context context, String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject pkg = root.optJSONObject("package");
        List<String> urls = new ArrayList<>();
        if (pkg != null) {
            JSONArray list = pkg.optJSONArray("downloadUrlList");
            if (list != null) for (int i = 0; i < list.length(); i++) urls.add(list.getString(i));
            String one = pkg.optString("downloadUrl", "");
            if (!one.isEmpty()) urls.add(one);
        }
        int current = currentVersionCode(context);
        String lang = Lang.current(context);
        if (lang == null || lang.isEmpty()) lang = Locale.getDefault().getLanguage();
        int dash = lang.indexOf('-');
        if (dash > 0) lang = lang.substring(0, dash);
        String latestName = null;
        int latestCode = 0;
        // Newest first, so the changelog reads from the newest version down.
        List<JSONObject> newer = new ArrayList<>();
        List<Integer> newerCodes = new ArrayList<>();
        for (Iterator<String> keys = root.keys(); keys.hasNext(); ) {
            String name = keys.next();
            JSONObject version = root.optJSONObject(name);
            if (version == null || !version.has("versionCode")) continue;
            int code = version.getInt("versionCode");
            if (code > latestCode) {
                latestCode = code;
                latestName = name;
            }
            if (code > current) {
                int at = 0;
                while (at < newerCodes.size() && newerCodes.get(at) > code) at++;
                newer.add(at, version);
                newerCodes.add(at, code);
            }
        }
        if (latestName == null || latestCode <= current || urls.isEmpty()) return null;
        List<String> changelog = new ArrayList<>();
        for (JSONObject version : newer) {
            JSONArray lines = version.optJSONArray("changelog_" + lang);
            if (lines == null) lines = version.optJSONArray("changelog");
            if (lines != null) for (int i = 0; i < lines.length(); i++) changelog.add(lines.getString(i));
        }
        return new Release(latestName, latestCode, changelog, urls);
    }

    @SuppressWarnings("deprecation")
    static int currentVersionCode(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return Integer.MAX_VALUE;   // never offer anything if we cannot tell what we are
        }
    }

    // ---- the APK ---------------------------------------------------------------------------------

    /** The APK in cache/updates/, or null when it could not be had or is not a newer build of this package. */
    @SuppressWarnings("deprecation")
    private static File download(Context context, String url, int versionCode) {
        File dir = new File(context.getCacheDir(), UpdateFileProvider.DIR);
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        File apk = new File(dir, "liquidOS-" + versionCode + ".apk");
        try {
            if (url.startsWith("file://") && debuggable(context)) {
                // Debug builds only: an APK put in the app's files with run-as, for testing the whole update.
                try (InputStream in = new java.io.FileInputStream(new File(Uri.parse(url).getPath()));
                     FileOutputStream out = new FileOutputStream(apk)) {
                    byte[] buffer = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            } else if (get(url, MAX_APK_BYTES, apk) == null) {
                return null;
            }
            PackageInfo info = context.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            if (info == null || !context.getPackageName().equals(info.packageName)
                    || info.versionCode <= currentVersionCode(context)) {
                Log.w(TAG, "Not a newer build of this package: " + url);
                apk.delete();
                return null;
            }
            return apk;
        } catch (Exception e) {
            Log.w(TAG, "Download failed: " + url, e);
            apk.delete();
            return null;
        }
    }

    /** GET with redirects (GitHub's release links go to another host); into a file when one is given, else bytes.
     *  Null on any HTTP error or when the body is larger than max. */
    private static byte[] get(String address, int max, File into) throws Exception {
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "liquidOS-launcher");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = c.getHeaderField("Location");
                    if (location == null) return null;
                    url = new URL(url, location);
                    if (!"https".equals(url.getProtocol())) return null;
                    continue;
                }
                if (code != 200) return null;
                try (InputStream in = c.getInputStream()) {
                    byte[] buffer = new byte[16 * 1024];
                    int n, total = 0;
                    if (into != null) {
                        try (FileOutputStream out = new FileOutputStream(into)) {
                            while ((n = in.read(buffer)) > 0) {
                                total += n;
                                if (total > max) return null;
                                out.write(buffer, 0, n);
                            }
                        }
                        return new byte[0];
                    }
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    while ((n = in.read(buffer)) > 0) {
                        total += n;
                        if (total > max) return null;
                        bytes.write(buffer, 0, n);
                    }
                    return bytes.toByteArray();
                }
            } finally {
                c.disconnect();
            }
        }
        return null;
    }

    /** Debug builds read the manifest from files/update_test.json when it is there (adb shell run-as), so the
     *  update can be tried on an emulator before a release is published. Release builds never look. */
    private static final String TEST_MANIFEST = "update_test.json";

    private static boolean debuggable(Context context) {
        return (context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    private static byte[] readFile(File file) throws java.io.IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) bytes.write(buffer, 0, n);
            return bytes.toByteArray();
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
    }
}
