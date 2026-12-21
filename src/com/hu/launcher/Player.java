package com.hu.launcher;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

/** Transport actions. Works even without notification access (falls back to media keys). */
final class Player {
    static void playPause(Context c) {
        MediaController mc = MediaListener.controller(c);
        if (mc != null && MediaListener.isPlaying(mc.getPlaybackState())) {
            stopResume();
            mc.getTransportControls().pause();
        } else if (mc != null && (MediaListener.SPOTIFY.equals(mc.getPackageName()) || hasTitle(mc))) {
            stopResume();
            mc.getTransportControls().play();
        } else if (mc == null && musicActive(c)) { // no notification access, something is playing
            stopResume();
            key(c, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        } else if (!resumeSpotify(c)) { // nothing to resume but Spotify (dead, or no session)
            if (mc != null) mc.getTransportControls().play(); else key(c, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        }
    }

    static void next(Context c) {
        stopResume();
        MediaController mc = MediaListener.controller(c);
        if (mc != null) mc.getTransportControls().skipToNext(); else key(c, KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    static void prev(Context c) {
        stopResume();
        MediaController mc = MediaListener.controller(c);
        if (mc != null) mc.getTransportControls().skipToPrevious(); else key(c, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    static boolean hasSpotify(Context c) {
        return c.getPackageManager().getLaunchIntentForPackage(MediaListener.SPOTIFY) != null;
    }

    private static boolean hasTitle(MediaController mc) {
        MediaMetadata md = mc.getMetadata();
        String t = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
        return t != null && !t.isEmpty();
    }

    private static boolean musicActive(Context c) {
        return ((AudioManager) c.getSystemService(Context.AUDIO_SERVICE)).isMusicActive();
    }

    /** Opens the player app; for Spotify, then taps its mini-player to reach Now Playing. */
    static void open(Context c) {
        MediaController mc = MediaListener.controller(c);
        String pkg = mc == null ? MediaListener.SPOTIFY : mc.getPackageName();
        if (MediaListener.SPOTIFY.equals(pkg)) {
            // Spotify ignores its old "player.SHOW" action and its session/notification intents
            // open Home (checked on the unit), so open it normally and tap the mini-player.
            MediaMetadata md = mc == null ? null : mc.getMetadata();
            String title = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
            if (launch(c, MediaListener.SPOTIFY)) { AutoClicker.openNowPlaying(MediaListener.SPOTIFY, title); return; }
        }
        if (mc != null) {
            PendingIntent pi = mc.getSessionActivity();
            if (pi != null) {
                try { pi.send(); return; } catch (PendingIntent.CanceledException ignored) { }
            }
            if (launch(c, mc.getPackageName())) return;
        }
        launch(c, MediaListener.SPOTIFY);
    }

    static boolean launch(Context c, String pkg) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) return false;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { c.startActivity(i); return true; } catch (RuntimeException e) { return false; }
    }

    private static void key(Context c, int code) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
    }

    // ---- starting Spotify from cold ------------------------------------------------------------

    private static final Handler H = new Handler(Looper.getMainLooper());
    private static Resume resume; // the attempt in progress, if any

    private static void stopResume() { if (resume != null) resume.end(); }

    private static boolean resumeSpotify(Context ctx) {
        Context c = ctx.getApplicationContext();
        if (!hasSpotify(c)) return false;
        if (resume == null) (resume = new Resume(c)).start(); // extra taps while it loads are ignored
        return true;
    }

    /**
     * Spotify was killed or has no session. Each step runs only if the one before didn't get music
     * going: 1. bind its MediaBrowserService (the route Android Auto uses) and send play;
     * 2. after 4 s, or at once if it refuses us, a media button aimed at Spotify alone;
     * 3. after 5 s more, open Spotify (only if home is still in front) and press play again.
     * Checks once a second, and only while an attempt is running.
     */
    private static final class Resume implements Runnable {
        private final Context c;
        private MediaBrowser browser;
        private MediaController session;
        private int secs, buttonAt = -1, openedAt = -1;

        Resume(Context c) { this.c = c; }

        void start() {
            ComponentName svc = SpotifyKeeper.mediaService(c);
            H.postDelayed(this, 1000);
            if (svc == null) { button(); return; }
            try {
                browser = new MediaBrowser(c, svc, new MediaBrowser.ConnectionCallback() {
                    @Override public void onConnected() {
                        if (resume != Resume.this) return;
                        session = new MediaController(c, browser.getSessionToken());
                        session.getTransportControls().prepare();
                        session.getTransportControls().play();
                    }
                    @Override public void onConnectionFailed() { if (resume == Resume.this && buttonAt < 0) button(); }
                }, null);
                browser.connect();
            } catch (RuntimeException e) {
                button();
            }
        }

        @Override public void run() {
            secs++;
            MediaController live = MediaListener.controller(c);
            boolean playing = musicActive(c)
                    || (session != null && MediaListener.isPlaying(session.getPlaybackState()))
                    || (live != null && MediaListener.SPOTIFY.equals(live.getPackageName())
                            && MediaListener.isPlaying(live.getPlaybackState()));
            if (playing) { end(); return; }
            if (buttonAt < 0) {
                if (secs >= 4) button();
            } else if (openedAt < 0) {
                if (secs - buttonAt >= 5) {
                    // The user has moved on to another app: don't jump in front of it.
                    if (MediaListener.listener == null || !launch(c, MediaListener.SPOTIFY)) { end(); return; }
                    openedAt = secs;
                }
            } else if (secs - openedAt == 4) {
                button();
            } else if (secs - openedAt >= 8) {
                end();
                return;
            }
            H.postDelayed(this, 1000);
        }

        /** A play key delivered to Spotify's own receiver, which starts its process if need be. */
        private void button() {
            buttonAt = secs;
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                c.sendBroadcast(new Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(MediaListener.SPOTIFY)
                        .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES | Intent.FLAG_RECEIVER_FOREGROUND)
                        .putExtra(Intent.EXTRA_KEY_EVENT,
                                new KeyEvent(now, now, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0)));
            }
        }

        void end() {
            H.removeCallbacks(this);
            if (resume == this) resume = null;
            MediaBrowser b = browser;
            if (b != null) H.postDelayed(() -> { try { b.disconnect(); } catch (RuntimeException ignored) { } }, 5000);
        }
    }

    private Player() { }
}
