package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Local patch: "Wallpaper > Choose from files" copies the picked picture into the launcher's wallpapers/ folder,
 * next to the ones a theme puts there, so Home, the picker, the slideshow and the backup treat it like any other.
 * A JPEG, PNG or WebP up to 10 MB is copied as it is; anything else Android can decode (BMP, GIF, HEIF), or a larger
 * file, is scaled to fit 3840 x 2160 and saved as a JPEG. There is one own wallpaper at a time: the pictures straight in
 * wallpapers/ (the GitHub groups live in sub-folders) are the own ones, and a new pick replaces them.
 */
final class WallpaperImport {
    private static final long MAX_COPY_BYTES = 10 * 1024 * 1024;
    private static final int MAX_W = 3840, MAX_H = 2160;

    private WallpaperImport() {}

    /** Whether the file browser lists this file as a picture. */
    static boolean pickable(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")
                || n.endsWith(".bmp") || n.endsWith(".gif") || n.endsWith(".heic") || n.endsWith(".heif");
    }

    /** The name the picture has in wallpapers/ (the wallpaper choice), or null when it cannot be used. */
    static String copy(Context context, File source) {
        File dir = Config.dir(context);
        if (dir == null || source == null || !source.isFile()) return null;
        File root = new File(dir, ThemeFiles.WALLPAPERS);
        if (!root.isDirectory() && !root.mkdirs()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(source.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        String name = source.getName();
        int dot = name.lastIndexOf('.');
        String base = (dot > 0 ? name.substring(0, dot) : name).replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (base.isEmpty() || base.startsWith(".")) base = "wallpaper" + base;
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        boolean asIs = source.length() <= MAX_COPY_BYTES
                && (ext.equals("jpg") || ext.equals("jpeg") || ext.equals("png") || ext.equals("webp"));
        if (!asIs) ext = "jpg";

        // The same picture picked again is the same file, not a copy beside it.
        File same = new File(root, base + "." + ext);
        if (asIs && same.isFile() && same.length() == source.length()) {
            removeOwn(root, same);
            return same.getName();
        }
        File target = unique(root, base, ext);
        File partial = new File(root, "." + target.getName() + ".part");
        try {
            if (asIs) {
                try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(partial)) {
                    byte[] buffer = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            } else {
                BitmapFactory.Options o = new BitmapFactory.Options();
                int sample = 1;
                while (bounds.outWidth / (sample * 2) >= MAX_W || bounds.outHeight / (sample * 2) >= MAX_H) sample *= 2;
                o.inSampleSize = sample;
                Bitmap bitmap = BitmapFactory.decodeFile(source.getPath(), o);
                if (bitmap == null) return null;
                float scale = Math.min(1f, Math.min(MAX_W / (float) bitmap.getWidth(), MAX_H / (float) bitmap.getHeight()));
                if (scale < 1f) {
                    Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                            Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
                    if (scaled != bitmap) bitmap.recycle();
                    bitmap = scaled;
                }
                try (OutputStream out = new FileOutputStream(partial)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) return null;
                } finally {
                    bitmap.recycle();
                }
            }
            removeOwn(root, partial);   // the new one replaces the old ones, only now that it is complete
            if (!partial.renameTo(target)) return null;
            return target.getName();
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            partial.delete();
        }
    }

    /** The own wallpapers: the pictures straight in wallpapers/, by name. */
    static Set<String> ownNames(Context context) {
        Set<String> names = new HashSet<>();
        File dir = Config.dir(context);
        File[] top = dir == null ? null : new File(dir, ThemeFiles.WALLPAPERS).listFiles();
        if (top != null) for (File f : top) if (isOwn(f)) names.add(f.getName());
        return names;
    }

    private static boolean isOwn(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return f.isFile() && !n.startsWith(".") && (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp"));
    }

    /** Deletes every own wallpaper but keep. */
    private static void removeOwn(File root, File keep) {
        File[] top = root.listFiles();
        if (top != null) for (File f : top) if (isOwn(f) && !f.equals(keep)) f.delete();
    }

    /** base.ext, or base (2).ext and so on, a name no picture of a group folder has (the own ones go away). */
    private static File unique(File root, String base, String ext) {
        Set<String> taken = new HashSet<>();
        for (File f : WallpaperRotation.images(root)) {
            if (!root.equals(f.getParentFile())) taken.add(f.getName());
        }
        String name = base + "." + ext;
        for (int i = 2; taken.contains(name); i++) name = base + " (" + i + ")." + ext;
        return new File(root, name);
    }
}
