/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.lyrics;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import com.music.spotui.audio.SoundSupply;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

/**
 * Keeps the memory of the hidden app small while it plays or waits.
 *
 * <p>Android moves the memory of an app that nobody uses into compressed swap, where it takes about
 * a third of the room. It leaves out apps with a playing media service, although most of what such
 * an app holds belongs to its screens. This class does the same for the app itself once its screen
 * has been hidden for a while. The app counts as smaller at once; the system takes the room for
 * others when it needs it. What the player uses comes back by itself within milliseconds and stays.
 * A return ends the work at once, and the pages it needs come back as they are used.
 *
 * <p>While a pass runs, every thread that touches moved memory waits for it. On some phones that
 * adds up to more than the sound the output holds, and the song breaks up for seconds. So a pass
 * runs only while no sound depends on the app: when everything is paused, or while the phone's
 * audio chip plays from its own memory.
 */
final class HiddenPages implements Application.ActivityLifecycleCallbacks {
    private static final String LOG_TAG = "SpicyMemory";

    /** Giving memory back again is worth its processor time once this much has gathered. */
    static final long WORTH_KIB = 12L * 1024;

    /**
     * How often a playing song has its code pages released. The kernel maps the pages around each
     * one that is used, so the player soon holds twice what it needs. A release takes about 10 ms.
     */
    static final long RELEASE_EVERY_MS = 30_000L;

    /**
     * How often the size of the code pages is looked at in between. Preparing the next song and
     * starting it use many more for a moment, which are released at the next look.
     */
    static final long LOOK_EVERY_MS = 10_000L;

    /**
     * How long own memory is left alone after a look. A pass goes through all of it, whatever it
     * gains, and what is back this long after a pass is in use.
     */
    static final long COMPRESS_EVERY_MS = 60_000L;

    /** What the class reads and does in the process; tests replace it. */
    interface Memory {
        /** The resident memory that belongs to no file, in KiB. */
        long ownKib();

        /** The resident pages of files and shared memory, in KiB. */
        long codeKib();

        /** Compresses the process's own memory while it is allowed to and returns the gain in KiB. */
        long compress();

        void allowCompress(boolean allowed);

        void releaseCode();

        boolean appShown();

        /** Whether the app has to deliver sound now (see {@link com.music.spotui.audio.SoundSupply}). */
        boolean feedsSound();

        long now();
    }

    /** The one of this process; tests replace it. */
    static volatile HiddenPages instance = new HiddenPages(new ProcessMemory());
    private static boolean installed;

    private final Memory memory;

    /**
     * Whether the app has settled since the listener left, so that nothing of its screens is in use.
     * Changes only while this object is locked.
     */
    private volatile boolean settled;

    /** Whether the first pass of this hidden period is still to come, because the sound needed the app. */
    private volatile boolean firstPassWaits;

    private final Leftover own = new Leftover();
    private volatile long ownSeenAt;

    /** When the code pages were last looked at and released, and their size after the release. */
    private volatile long codeSeenAt;
    private volatile long codeReleasedAt;
    private volatile long restingCodeKib;

    /**
     * What the player itself uses, as the first look after a release shows it, or -1 before the first
     * one. The least of several looks counts, because a song may just be getting prepared; what is
     * back even after a release for that reason is in use.
     */
    private volatile long playingCodeKib = -1;
    private volatile boolean releasedSinceLook;
    private volatile boolean releasedForAJump;

    HiddenPages(Memory memory) {
        this.memory = memory;
    }

    static synchronized void install(Application application) {
        if (installed || application == null) return;
        installed = true;
        application.registerActivityLifecycleCallbacks(instance);
        SoundSupply.onNeeded = () -> instance.soundNeeded();
    }

    /**
     * Compresses the app's memory for the first time since the listener left, or as soon as the
     * sound allows it. The caller has just released the code pages. For a worker thread.
     */
    void compress() {
        codeReleased();
        playingCodeKib = -1;
        if (!settle()) return;
        firstPass();
    }

    /**
     * Compresses again what later work, such as a change of song, has left behind. Does nothing
     * before {@link #compress}, while the sound needs the app or while there is little to gain. For
     * a worker thread.
     */
    void compressAgain() {
        long now = memory.now();
        if (!settled || memory.feedsSound() || now - ownSeenAt < COMPRESS_EVERY_MS) return;
        if (firstPassWaits) {
            firstPass();
            return;
        }
        ownSeenAt = now;
        if (own.isWorthAPass(memory.ownKib())) pass();
    }

    private void firstPass() {
        firstPassWaits = !pass();
        ownSeenAt = memory.now();
        own.begin(memory.ownKib());
    }

    /** The files whose code pages may go now: the app's classes only while it stays hidden. */
    int releasableFiles() {
        return settled ? NativeMemory.ALL_FILES_AND_CLASSES : NativeMemory.ALL_FILES;
    }

    /** Returns whether the pass came to its end. */
    private boolean pass() {
        if (!begin()) return false;
        long resident = memory.ownKib();
        long begun = SystemClock.currentThreadTimeMillis();
        long moved = memory.compress();
        Log.i(LOG_TAG, "Hidden memory compressed " + moved + " KiB, own resident " + resident + " -> " + memory.ownKib()
                + " processorMs=" + (SystemClock.currentThreadTimeMillis() - begun));
        return !memory.feedsSound();
    }

    /** Whether enough code pages have gathered while a song plays to release them again. */
    boolean codeIsBack() {
        long now = memory.now();
        if (!settled || now - codeSeenAt < LOOK_EVERY_MS) return false;
        codeSeenAt = now;
        long code = memory.codeKib();
        if (releasedSinceLook) {
            releasedSinceLook = false;
            playingCodeKib = playingCodeKib < 0 || releasedForAJump ? code : Math.min(playingCodeKib, code);
        }
        releasedForAJump = code - playingCodeKib >= 2 * WORTH_KIB;
        return releasedForAJump || now - codeReleasedAt >= RELEASE_EVERY_MS && code - restingCodeKib >= WORTH_KIB;
    }

    /** Releases the code pages again. For a worker thread. */
    void releaseCode() {
        long begun = SystemClock.currentThreadTimeMillis();
        long before = memory.codeKib();
        memory.releaseCode();
        codeReleased();
        Log.i(LOG_TAG, "Code pages released while a song plays, resident " + before + " -> " + restingCodeKib
                + " KiB processorMs=" + (SystemClock.currentThreadTimeMillis() - begun));
    }

    private void codeReleased() {
        codeReleasedAt = codeSeenAt = memory.now();
        restingCodeKib = memory.codeKib();
        releasedSinceLook = true;
    }

    /** Notes that the screens are out of use, unless the listener is back. */
    private synchronized boolean settle() {
        if (memory.appShown()) return false;
        settled = true;
        return true;
    }

    /**
     * Allows a pass unless the listener is back or the sound needs the app. {@link #returned} and
     * {@link #soundNeeded} wait for this decision, so either comes first and is seen here, or ends
     * the pass that starts.
     */
    private synchronized boolean begin() {
        if (!settled || memory.appShown() || memory.feedsSound()) return false;
        memory.allowCompress(true);
        return true;
    }

    /** Ends the hidden period and a pass that still runs. */
    synchronized void returned() {
        if (!settled) return;
        settled = false;
        firstPassWaits = false;
        memory.allowCompress(false);
    }

    /** Ends a pass that still runs, because the app has to deliver sound from now on. */
    synchronized void soundNeeded() {
        if (settled) memory.allowCompress(false);
    }

    @Override
    public void onActivityPreCreated(Activity activity, Bundle state) {
        returned();
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle state) {
        returned();
    }

    @Override
    public void onActivityPreStarted(Activity activity) {
        returned();
    }

    @Override
    public void onActivityStarted(Activity activity) {
        returned();
    }

    @Override
    public void onActivityResumed(Activity activity) {
        returned();
    }

    @Override
    public void onActivityPaused(Activity activity) {}

    @Override
    public void onActivityStopped(Activity activity) {}

    @Override
    public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

    @Override
    public void onActivityDestroyed(Activity activity) {}

    /**
     * Tells memory that is in use from what finished work left behind. What is back at the next look
     * after a pass is in use, and compressing it again would only cost time.
     */
    private static final class Leftover {
        /** The size in use, in KiB, as far as it is known. */
        private long inUse;

        /** The size before the last pass, until the next look, or -1. */
        private long before = -1;

        /** Begins with what is resident straight after a pass, in KiB. */
        synchronized void begin(long kib) {
            inUse = kib;
            before = -1;
        }

        /** Whether so much more than is in use is resident that a pass is worth it. */
        synchronized boolean isWorthAPass(long kib) {
            if (kib - inUse < WORTH_KIB) {
                inUse = Math.min(inUse, kib);
                before = -1;
                return false;
            }
            if (before < 0) {
                before = kib;
                return true;
            }
            inUse = Math.min(before, kib);
            before = -1;
            return false;
        }
    }

    /** The memory of this process. */
    private static final class ProcessMemory implements Memory {
        private static final long PAGE_KIB = Os.sysconf(OsConstants._SC_PAGESIZE) / 1024;

        @Override
        public long ownKib() {
            long[] pages = residentPages();
            return (pages[0] - pages[1]) * PAGE_KIB;
        }

        @Override
        public long codeKib() {
            return residentPages()[1] * PAGE_KIB;
        }

        @Override
        public long compress() {
            return NativeMemory.pageOut();
        }

        @Override
        public void allowCompress(boolean allowed) {
            NativeMemory.allowPageOut(allowed);
        }

        @Override
        public void releaseCode() {
            NativeMemory.dropClean(NativeMemory.ALL_FILES_AND_CLASSES);
        }

        @Override
        public boolean appShown() {
            return SpicyPerformance.analyze();
        }

        @Override
        public boolean feedsSound() {
            return SoundSupply.getNeeded();
        }

        @Override
        public long now() {
            return SystemClock.elapsedRealtime();
        }

        /** The number of resident pages, and how many of them belong to files or shared memory. */
        private static long[] residentPages() {
            try (BufferedReader sizes = new BufferedReader(new FileReader("/proc/self/statm"), 128)) {
                String[] pages = sizes.readLine().split(" ");
                return new long[] {Long.parseLong(pages[1]), Long.parseLong(pages[2])};
            } catch (IOException | RuntimeException unavailable) {
                return new long[2];
            }
        }
    }
}
