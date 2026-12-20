package com.gathin.tvhome;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local patch, not upstream: the launcher's one network feature. Streams Apple TV's aerial videos the way Lampa's
 * "aerial" screensaver does: the list is the Aerial project's videos.json on GitHub (cached in the app's files, so
 * it still starts offline after one good fetch), each video a 1080p H.264 stream from Apple's CDN, played muted in
 * shuffled order, with the place name in a label. Needs the INTERNET permission, which the stock launcher
 * deliberately does not have. Used by AerialDream (the system screensaver) and AerialActivity (the Settings grid's
 * Screensaver tile, which starts it straight away).
 */
final class AerialPlayer implements TextureView.SurfaceTextureListener {

    private static final String TAG = "AerialPlayer";
    private static final String LIST_URL = "https://raw.githubusercontent.com/OrangeJedi/Aerial/master/videos.json";
    private static final String CACHE_NAME = "aerial_videos.json";
    /** Give up after this many videos in a row that would not play (no network, a dead link). */
    private static final int MAX_FAILURES = 6;
    /** Abort a stalled prepareAsync() and try the next video rather than leaving a black screen. */
    private static final long PREPARE_TIMEOUT_MS = 12_000L;
    /** Fallback fade-in if a device decoder never emits MEDIA_INFO_VIDEO_RENDERING_START. */
    private static final long RENDER_START_FALLBACK_MS = 400L;

    /** Single-threaded worker so MediaPlayer.release() never blocks UI and never races the next Surface connect. */
    private static final ExecutorService RELEASE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AerialRelease");
        t.setDaemon(true);
        return t;
    });

    private final Context context;
    private final TextureView texture;
    private final TextView label;
    /** Called on the main thread when no video can be played at all (no list or repeated playback failures). */
    private final Runnable onUnavailable;

    private static final class Video {
        final String url, label;
        Video(String url, String label) {
            this.url = url;
            this.label = label;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Video> videos = new ArrayList<>();
    private SurfaceTexture surfaceTexture;
    private Surface surface;
    private AerialDataSource dataSource;
    private MediaPlayer player;
    private boolean running;
    private boolean revealed;
    private int index, failures, playGen;

    private final Runnable prepareWatchdog = () -> {
        if (!running || player == null) return;
        Log.w(TAG, "Prepare timed out after " + PREPARE_TIMEOUT_MS + " ms, trying next video");
        failures++;
        playNext();
    };

    private final Runnable revealFallback = this::revealVideo;

    AerialPlayer(Context context, TextureView texture, TextView label, Runnable onUnavailable) {
        this.context = context;
        this.texture = texture;
        this.label = label;
        this.onUnavailable = onUnavailable;
        if (texture.isAvailable()) {
            surfaceTexture = texture.getSurfaceTexture();
        }
        texture.setSurfaceTextureListener(this);
    }

    void start() {
        running = true;
        failures = 0;
        final int startGen = ++playGen;
        if (surfaceTexture == null && texture.isAvailable()) {
            surfaceTexture = texture.getSurfaceTexture();
        }
        final File cache = new File(context.getFilesDir(), CACHE_NAME);
        new Thread(() -> {
            List<Video> list = parse(read(cache));
            boolean fromCache = !list.isEmpty();
            if (!fromCache) {
                String fresh = download();
                if (fresh != null) {
                    write(cache, fresh);
                    list = parse(fresh);
                }
            }
            final List<Video> ready = list;
            main.post(() -> {
                if (!running || startGen != playGen) return;
                if (ready.isEmpty()) {
                    if (onUnavailable != null) onUnavailable.run();
                    return;
                }
                videos.clear();
                videos.addAll(ready);
                Collections.shuffle(videos);
                index = 0;
                playNext();
            });
            if (fromCache) {
                // Started from the cache; refresh it for next time.
                String fresh = download();
                if (fresh != null) write(cache, fresh);
            }
        }, "AerialList").start();
    }

    void stop() {
        running = false;
        playGen++;
        releasePlayer(null);
    }

    private void playNext() {
        if (!running || videos.isEmpty() || surfaceTexture == null) return;
        if (failures >= MAX_FAILURES) {
            Log.w(TAG, "Giving up after " + failures + " failed videos");
            running = false;
            playGen++;
            label.setText("");
            releasePlayer(null);
            if (onUnavailable != null) onUnavailable.run();
            return;
        }
        final int gen = ++playGen;
        releasePlayer(() -> startVideo(gen));
    }

    private void startVideo(int gen) {
        if (!running || gen != playGen || videos.isEmpty() || surfaceTexture == null) return;
        Video video = videos.get(index++ % videos.size());
        final long startedAt = SystemClock.elapsedRealtime();
        revealed = false;
        texture.animate().cancel();
        texture.setAlpha(0f);

        MediaPlayer mp = new MediaPlayer();
        Surface surf = new Surface(surfaceTexture);
        AerialDataSource ds = new AerialDataSource(context, video.url);
        player = mp;
        surface = surf;
        dataSource = ds;
        try {
            mp.setSurface(surf);
            mp.setVolume(0f, 0f);
            mp.setDataSource(ds);
            mp.setOnPreparedListener(p -> {
                if (p != player) return;
                main.removeCallbacks(prepareWatchdog);
                failures = 0;
                label.setText(video.label);
                Log.i(TAG, "Prepared " + video.label + " in "
                        + (SystemClock.elapsedRealtime() - startedAt) + " ms");
                p.start();
                main.postDelayed(revealFallback, RENDER_START_FALLBACK_MS);
            });
            mp.setOnInfoListener((p, what, extra) -> {
                if (p != player) return false;
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    Log.i(TAG, "First frame of " + video.label + " in "
                            + (SystemClock.elapsedRealtime() - startedAt) + " ms");
                    revealVideo();
                }
                return false;
            });
            mp.setOnCompletionListener(p -> {
                if (p != player) return;
                texture.animate().alpha(0f).setDuration(500).withEndAction(this::playNext).start();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                if (p != player) return true;
                main.removeCallbacks(prepareWatchdog);
                main.removeCallbacks(revealFallback);
                Log.w(TAG, "Cannot play " + video.url + " (" + what + ", " + extra + ")");
                failures++;
                main.post(this::playNext);
                return true;
            });
            main.postDelayed(prepareWatchdog, PREPARE_TIMEOUT_MS);
            mp.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "Failed to start " + video.url + ": " + e.getMessage());
            failures++;
            main.post(this::playNext);
        }
    }

    private void revealVideo() {
        main.removeCallbacks(revealFallback);
        if (revealed || !running || player == null) return;
        revealed = true;
        texture.animate().alpha(1f).setDuration(700).start();
    }

    /**
     * Aborts any in-flight HTTP I/O immediately and releases MediaPlayer + Surface off the main thread.
     * When {@code onDone} is non-null it is posted back to the main thread after release finishes, so the
     * next MediaPlayer never connects to the SurfaceTexture's BufferQueue before the old one disconnects.
     */
    private void releasePlayer(Runnable onDone) {
        main.removeCallbacks(prepareWatchdog);
        main.removeCallbacks(revealFallback);
        texture.animate().cancel();

        final MediaPlayer mp = player;
        final Surface surf = surface;
        final AerialDataSource ds = dataSource;
        player = null;
        surface = null;
        dataSource = null;

        if (mp == null && surf == null && ds == null) {
            if (onDone != null) onDone.run();
            return;
        }
        RELEASE_EXECUTOR.execute(() -> {
            if (ds != null) {
                try {
                    ds.close();
                } catch (RuntimeException ignored) {
                }
            }
            if (mp != null) {
                try {
                    mp.release();
                } catch (RuntimeException ignored) {
                }
            }
            if (surf != null) {
                try {
                    surf.release();
                } catch (RuntimeException ignored) {
                }
            }
            if (onDone != null) main.post(onDone);
        });
    }

    // ---- the video list --------------------------------------------------------------------------

    /** videos.json: one object per video, with its place (accessibilityLabel + name) and src.H2641080p. */
    private static List<Video> parse(String json) {
        List<Video> out = new ArrayList<>();
        if (json == null) return out;
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                JSONObject src = o.optJSONObject("src");
                String url = src == null ? "" : src.optString("H2641080p", "");
                if (url.startsWith("http://sylvan.apple.com/")) url = "https://" + url.substring("http://".length());
                // HTTPS only: the host now redirects plain HTTP to HTTPS, and network_security_config.xml trusts
                // Apple's root CA for it, which Android's store lacks.
                if (!url.startsWith("https://sylvan.apple.com/")) continue;
                String place = o.optString("accessibilityLabel", "");
                String name = o.optString("name", "");
                String text = place.isEmpty() ? name : name.isEmpty() ? place : place + " – " + name;
                out.add(new Video(url, text));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String download() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(LIST_URL).openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(15000);
            if (connection.getResponseCode() != 200) return null;
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    bytes.write(buffer, 0, n);
                    if (bytes.size() > 4 * 1024 * 1024) return null;   // far bigger than the real list
                }
                String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                return parse(text).isEmpty() ? null : text;   // keep only a list that parses
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String read(File file) {
        if (!file.isFile() || file.length() > 4 * 1024 * 1024) return null;
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int total = 0, n;
            while (total < bytes.length && (n = in.read(bytes, total, bytes.length - total)) > 0) total += n;
            return new String(bytes, 0, total, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(File file, String text) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    // ---- TextureView.SurfaceTextureListener ------------------------------------------------------

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
        surfaceTexture = st;
        if (running && !videos.isEmpty() && player == null) playNext();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) { }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        surfaceTexture = null;
        playGen++;
        releasePlayer(null);
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) { }
}
