package com.gathin.tvhome;

import android.content.ComponentCallbacks2;

/** Memory that affects the picture is released only when Home is not on screen. */
final class MemoryTrimPolicy {
    private MemoryTrimPolicy() {
    }

    /** The wallpaper texture: the one big item (a full-screen bitmap), freed at every real pressure level. */
    static boolean shouldRelease(int level, boolean homeStarted) {
        if (homeStarted) return false;
        return level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
    }

    /**
     * The tiles' banners and icons: a few megabytes for the 5-7 shown, but rebuilding them (PackageManager queries,
     * decodes, the entrance animation) is what a return to Home pays for. On a TV with 1-2 GB the lower levels
     * arrive almost every time another app is open, so tiles go only when the process is about to be killed
     * (docs/perf-optimization-plan.md, #1).
     */
    static boolean shouldReleaseTiles(int level, boolean homeStarted) {
        return !homeStarted && level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE;
    }
}
