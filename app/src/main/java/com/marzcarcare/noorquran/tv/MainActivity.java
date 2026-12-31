package com.marzcarcare.noorquran.tv;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioManager;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.mp3.Mp3Extractor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Noor Quran TV — plays Quran recitation from a USB pendrive, fully offline.
 * The screens are drawn by assets/index.html (WebView); this class finds the
 * mp3 files on the pendrive and plays them: ExoPlayer first (exact jumps in VBR mp3s), then the TV's own players.
 *
 * Pendrive layout:  NoorQuranTV/<Reciter_Folder>/001.mp3 … 114.mp3
 */
@OptIn(markerClass = UnstableApi.class)
public class MainActivity extends Activity {

    static final String ROOT = "NoorQuranTV";
    static final String[] KNOWN = {"Mishary_Alafasy", "Yasser_Al_Dosari", "Islam_Sobhi"};
    static final Pattern MP3 = Pattern.compile("^0*(\\d{1,3})\\.mp3$", Pattern.CASE_INSENSITIVE);

    WebView web;
    final Handler ui = new Handler(Looper.getMainLooper());
    ExoPlayer player;                 // used on the main thread only
    volatile boolean playing = false; // sound is really coming out now
    volatile int duration = 0;
    // last known position + when it was read, so the screen (another thread) can ask at any time
    final Object lock = new Object();
    int posBase = 0;
    long posAt = 0;
    String currentSrc = null;
    volatile String mountedAt = null; // pendrive place announced by the TV

    final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // The TV tells us here where it put the pendrive
            if (Intent.ACTION_MEDIA_MOUNTED.equals(i.getAction()) && i.getData() != null) mountedAt = i.getData().getPath();
            // Give the TV a moment to finish mounting/scanning the pendrive
            ui.postDelayed(() -> js("window.onUsbChanged&&onUsbChanged()"), 1500);
            ui.postDelayed(() -> js("window.onUsbChanged&&onUsbChanged()"), 6000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);

        web = new WebView(this);
        web.setBackgroundColor(0xFF12110F);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "NQ");
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        web.requestFocus(View.FOCUS_DOWN);

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_MEDIA_MOUNTED);
        f.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        f.addAction(Intent.ACTION_MEDIA_REMOVED);
        f.addAction(Intent.ACTION_MEDIA_EJECT);
        f.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
        f.addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED);
        f.addDataScheme("file");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbReceiver, f);

        askPermission();
    }

    // Some TVs show a newer Android number than they really have, so the old and the new permission are both asked for
    static final String[] READ = {Manifest.permission.READ_EXTERNAL_STORAGE, "android.permission.READ_MEDIA_AUDIO"};
    boolean askedByButton = false;

    void askPermission() {
        if (Build.VERSION.SDK_INT < 23 || hasPermission()) return;
        try { requestPermissions(READ, 7); } catch (Exception e) { if (askedByButton) openAppSettings(); }
    }

    boolean granted(String p) { return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    boolean hasPermission() { return granted(READ[0]) || granted(READ[1]) || allFiles(); }

    boolean allFiles() {
        try { return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager(); } catch (Throwable t) { return false; }
    }

    /** "Allow" button: the normal question first; when the TV does not show it, the TV's own settings page. */
    void allowPressed() {
        askedByButton = true;
        if (!hasPermission()) askPermission();
        else if (Build.VERSION.SDK_INT >= 30 && !allFiles()) {
            // allowed, yet the files stay closed: "All files access" is the last key on newer Android
            try { startActivity(new Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION", Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { openAppSettings(); }
        } else openAppSettings();
    }

    void openAppSettings() {
        askedByButton = false;
        try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception e) {
            try { startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS)); } catch (Exception ignored) {}
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        boolean byButton = askedByButton;
        askedByButton = false;
        if (byButton && !hasPermission()) openAppSettings();
        js("window.onUsbChanged&&onUsbChanged()");
    }

    void js(final String code) {
        ui.post(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    // ---------- remote control keys ----------
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        String k = null;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK: k = "playpause"; break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: k = "play"; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP: k = "pause"; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_CHANNEL_UP: k = "nextsurah"; break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_CHANNEL_DOWN: k = "prevsurah"; break;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: k = "nextayah"; break;
            case KeyEvent.KEYCODE_MEDIA_REWIND: k = "prevayah"; break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_GUIDE: k = "menu"; break;
        }
        if (k != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) js("window.NQkey&&NQkey('" + k + "')");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("window.NQback?NQback():false", v -> {
            if (!"true".equals(v)) {
                stopAudio();
                finish();
            }
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving the app (Home button): remember the place and pause
        js("window.NQleave&&NQleave()");
        pauseAudio();
    }

    @Override
    protected void onResume() {
        super.onResume();
        js("window.onUsbChanged&&onUsbChanged()");
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) {}
        currentSrc = null;
        ui.removeCallbacks(ticker);
        quiet();
        if (player != null) { player.release(); player = null; }
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }

    // ---------- audio ----------
    void setPos(long ms) {
        synchronized (lock) { posBase = (int) Math.max(0, ms); posAt = SystemClock.elapsedRealtime(); }
    }

    int getPos() {
        synchronized (lock) {
            // the reading is refreshed 10 times a second; never run ahead more than half a second
            return playing ? posBase + (int) Math.min(500, SystemClock.elapsedRealtime() - posAt) : posBase;
        }
    }

    // Three ways to make sound. Cheap TVs often miss a part one of them needs, so when one fails the next is tried:
    // EXO = ExoPlayer (most exact), SYS = the TV's own player, WEB = the player inside the web screen (own mp3 decoder)
    static final int EXO = 1, SYS = 2, WEB = 3;
    static final String[] ENGINE = {"-", "exo", "tv", "web"};
    int engine = 0;                     // in use now (main thread only)
    int goodEngine = EXO;               // the one that last worked on this TV
    boolean wantPlay = false;
    MediaPlayer sys;
    boolean sysReady = false;           // sys knows the file; before that it accepts no commands
    final ArrayDeque<Object[]> plan = new ArrayDeque<>();        // {engine, src} still to try
    final Map<String, Set<String>> same = new ConcurrentHashMap<>(); // "reciter/surah" -> every address of that file
    volatile String audioLog = "";

    final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (currentSrc == null) return;
            try {
                if (engine == EXO && player != null) {
                    setPos(player.getCurrentPosition());
                    long d = player.getDuration();
                    if (d != C.TIME_UNSET && d > 0) duration = (int) d;
                } else if (engine == SYS && sys != null && playing) setPos(sys.getCurrentPosition());
            } catch (Exception ignored) {}
            ui.postDelayed(this, 100);
        }
    };

    ExoPlayer player() {
        if (player != null) return player;
        // Index seeking: reads every mp3 frame up to the wanted place, so the voice is exactly where the
        // position says. (Other ways only guess inside VBR files, and the word highlight goes out of step.)
        DefaultExtractorsFactory ex = new DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING);
        player = new ExoPlayer.Builder(this, new DefaultMediaSourceFactory(this, ex)).build();
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false);
        player.setWakeMode(C.WAKE_MODE_LOCAL);
        player.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean is) {
                if (engine != EXO) return;
                setPos(player.getCurrentPosition());
                if (is) started(); else playing = false;
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (engine == EXO && state == Player.STATE_ENDED && currentSrc != null) js("window.onAudio&&onAudio('ended')");
            }
            @Override public void onPlayerError(PlaybackException e) {
                Throwable t = e.getCause();
                failed(EXO, e.getErrorCodeName() + (t == null ? "" : " " + t.getClass().getSimpleName() + " " + t.getMessage()));
            }
        });
        return player;
    }

    void started() {
        ui.removeCallbacks(tooSlow);
        goodEngine = engine;
        playing = true;
        keepScreenOn(true);
        js("window.onAudio&&onAudio('playing')");
    }

    void failed(int which, String why) {
        if (which != engine || currentSrc == null) return; // an old one, already given up
        note(ENGINE[which] + ": " + why);
        playing = false;
        final int at = getPos();
        quiet();
        ui.post(() -> { if (currentSrc != null && engine == 0) tryNext(at); });
    }

    void note(String line) {
        if (line.length() > 160) line = line.substring(0, 160);
        if (audioLog.length() < 900) audioLog += (audioLog.isEmpty() ? "" : " | ") + line;
    }

    final Runnable tooSlow = () -> failed(engine, "no sound after 20 s");

    /** Silence whichever player is in use. */
    void quiet() {
        ui.removeCallbacks(tooSlow);
        int was = engine;
        engine = 0;
        playing = false;
        if (was == EXO && player != null) { player.stop(); player.clearMediaItems(); }
        if (sys != null) { try { sys.release(); } catch (Exception ignored) {} sys = null; }
        if (was == WEB) js("window.NQweb&&NQweb.stop()");
    }

    void tryNext(int ms) {
        Object[] p = plan.poll();
        if (p == null) {
            currentSrc = null;
            keepScreenOn(false);
            js("window.onAudio&&onAudio('error')");
            return;
        }
        String src = (String) p[1];
        engine = (Integer) p[0];
        setPos(ms);
        if (engine != goodEngine || !audioLog.isEmpty()) ui.postDelayed(tooSlow, 20000);
        try {
            Uri uri = src.startsWith("content:") ? Uri.parse(src) : Uri.fromFile(new File(src));
            if (engine == EXO) {
                ExoPlayer x = player();
                x.setMediaItem(MediaItem.fromUri(uri), ms);
                x.setPlayWhenReady(wantPlay);
                x.prepare();
            } else if (engine == SYS) startSys(src, uri, ms);
            else js("NQweb.start(" + JSONObject.quote(uri.toString()) + "," + ms + "," + wantPlay + ")");
        } catch (Exception e) {
            failed(engine, e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    void startSys(String src, Uri uri, final int ms) throws Exception {
        final MediaPlayer m = new MediaPlayer();
        sys = m;
        sysReady = false;
        m.setAudioStreamType(AudioManager.STREAM_MUSIC);
        m.setOnErrorListener((x, a, b) -> { if (x == sys) failed(SYS, "error " + a + "/" + b); return true; });
        m.setOnCompletionListener(x -> {
            if (x != sys || currentSrc == null) return;
            playing = false;
            js("window.onAudio&&onAudio('ended')");
        });
        m.setOnSeekCompleteListener(x -> { if (x == sys) sysGo(); });
        m.setOnPreparedListener(x -> {
            if (x != sys) return;
            sysReady = true;
            if (x.getDuration() > 0) duration = x.getDuration();
            int at = getPos(); // the user may have moved meanwhile
            if (at > 0) sysSeek(at); else sysGo();
        });
        if (src.startsWith("content:")) m.setDataSource(this, uri);
        else {
            boolean open = false;
            try (FileInputStream in = new FileInputStream(src)) { m.setDataSource(in.getFD()); open = true; }
            catch (Exception e) { note("open: " + e.getMessage()); }
            if (!open) { m.reset(); m.setDataSource(src); } // the TV's player may be allowed where the app is not
        }
        m.prepareAsync();
    }

    void sysGo() {
        try {
            setPos(sys.getCurrentPosition());
            if (wantPlay) { sys.start(); started(); }
        } catch (Exception e) { failed(SYS, String.valueOf(e)); }
    }

    void sysSeek(int ms) {
        playing = false;
        setPos(ms);
        if (!sysReady) return; // onPrepared goes to this place
        try {
            if (Build.VERSION.SDK_INT >= 26) sys.seekTo((long) ms, MediaPlayer.SEEK_CLOSEST); else sys.seekTo(ms);
        } catch (Exception e) { failed(SYS, String.valueOf(e)); }
    }

    void seekAudio(int ms) {
        if (currentSrc == null) return;
        setPos(ms);
        if (engine == EXO && player != null) player.seekTo(ms);
        else if (engine == SYS && sys != null) sysSeek(ms);
        else if (engine == WEB) js("NQweb.seek(" + ms + ")");
    }

    void resumeAudio() {
        if (currentSrc == null) return;
        wantPlay = true;
        if (engine == EXO && player != null) player.play();
        else if (engine == SYS && sys != null) { if (sysReady && !playing) sysGo(); }
        else if (engine == WEB) js("NQweb.go()");
    }

    /** News from the web player (index.html). */
    void webNews(String ev, int ms, int len) {
        if (engine != WEB || currentSrc == null) return;
        if (len > 0) duration = len;
        if (ev.equals("pos")) { setPos(ms); return; }
        if (ev.equals("playing")) { setPos(ms); started(); return; }
        if (ev.equals("wait")) { setPos(ms); playing = false; return; }
        if (ev.equals("ended")) { playing = false; js("window.onAudio&&onAudio('ended')"); return; }
        failed(WEB, ev);
    }

    void playAudio(final String src, final int startMs) {
        ui.post(() -> {
            wantPlay = true;
            if (src.equals(currentSrc) && engine != 0) {
                boolean was = playing;
                seekAudio(startMs);
                if (engine != SYS) resumeAudio();
                if (was && engine == EXO) js("window.onAudio&&onAudio('playing')");
            } else {
                quiet();
                plan.clear();
                audioLog = "";
                duration = 0;
                currentSrc = src;
                Set<String> all = new LinkedHashSet<>();
                all.add(src);
                for (Set<String> g : same.values()) if (g.contains(src)) { all.addAll(g); break; }
                for (int e : new int[]{goodEngine, EXO, SYS, WEB}) {
                    if (e == goodEngine && !plan.isEmpty()) continue;
                    for (String a : all) plan.add(new Object[]{e, a});
                }
                tryNext(startMs);
                readLength(src);
            }
            keepScreenOn(true);
            ui.removeCallbacks(ticker);
            ui.post(ticker);
        });
    }

    /** Total length for the progress bar (the player itself may not know it for some mp3s). */
    void readLength(final String src) {
        new Thread(() -> {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                if (src.startsWith("content:")) r.setDataSource(MainActivity.this, Uri.parse(src));
                else r.setDataSource(src);
                String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                final int ms = d == null ? 0 : Integer.parseInt(d);
                ui.post(() -> { if (duration == 0 && src.equals(currentSrc)) duration = ms; });
            } catch (Exception ignored) {
            } finally {
                try { r.release(); } catch (Exception ignored) {}
            }
        }).start();
    }

    void pauseAudio() {
        ui.post(() -> {
            wantPlay = false;
            if (engine == EXO && player != null) { player.pause(); setPos(player.getCurrentPosition()); }
            else if (engine == SYS && sysReady) try { if (sys.isPlaying()) { sys.pause(); setPos(sys.getCurrentPosition()); } } catch (Exception ignored) {}
            else if (engine == WEB) js("NQweb.pause()");
            playing = false;
            keepScreenOn(false);
        });
    }

    void stopAudio() {
        ui.post(() -> {
            currentSrc = null;
            wantPlay = false;
            plan.clear();
            ui.removeCallbacks(ticker);
            quiet();
            keepScreenOn(false);
        });
    }

    void keepScreenOn(final boolean on) {
        ui.post(() -> {
            if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }

    // ---------- finding the pendrive ----------
    Set<File> storageRoots() {
        Set<File> roots = new LinkedHashSet<>();
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
                for (StorageVolume v : sm.getStorageVolumes()) {
                    File d = null;
                    if (Build.VERSION.SDK_INT >= 30) try { d = v.getDirectory(); } catch (Throwable ignored) {}
                    if (d == null) {
                        try { d = (File) v.getClass().getMethod("getPathFile").invoke(v); } catch (Exception ignored) {}
                    }
                    if (d != null) roots.add(d);
                }
            }
        } catch (Exception ignored) {}
        try {
            File[] dirs = getExternalFilesDirs(null);
            if (dirs != null) for (File d : dirs) {
                if (d == null) continue;
                String p = d.getAbsolutePath();
                int i = p.indexOf("/Android/");
                if (i > 0) roots.add(new File(p.substring(0, i)));
            }
        } catch (Exception ignored) {}
        if (mountedAt != null) roots.add(new File(mountedAt));
        for (String m : mountPoints()) roots.add(new File(m));
        for (String base : new String[]{"/storage", "/mnt/media_rw", "/mnt/usb", "/mnt/usb_storage", "/mnt/usbhost", "/mnt/udisk", "/mnt/sdcard", "/mnt"}) {
            try {
                File[] list = new File(base).listFiles();
                if (list != null) for (File d : list) {
                    String n = d.getName();
                    if (n.equals("self") || n.equals("emulated")) continue;
                    if (d.isDirectory()) roots.add(d);
                }
            } catch (Exception ignored) {}
        }
        // Some TVs do not let apps list /mnt or /storage, but the pendrive itself can still be opened by name
        for (String p : new String[]{"/mnt/usb", "/mnt/usbhost", "/mnt/udisk", "/mnt", "/storage"})
            for (String n : new String[]{"sda1", "sda", "sda/sda1", "sdb1", "sdb", "sdb/sdb1", "sdc1", "udisk", "udisk0", "udisk1", "usb", "usb0", "usb1", "usbdisk", "usbotg", "usbhost", "usbhost1", "external_storage/sda1"}) {
                File d = new File(p, n);
                try { if (d.isDirectory()) roots.add(d); } catch (Exception ignored) {}
            }
        try { roots.add(Environment.getExternalStorageDirectory()); } catch (Exception ignored) {}
        return roots;
    }

    /** Every place where this TV has a drive connected, from the system's own mount list. */
    Set<String> mountPoints() {
        Set<String> out = new LinkedHashSet<>();
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/self/mounts"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] w = line.split(" ");
                if (w.length < 3) continue;
                String at = w[1].replace("\\040", " "), type = w[2].toLowerCase();
                boolean disk = type.contains("fat") || type.contains("ntfs") || type.equals("fuseblk") || type.contains("ufsd");
                boolean place = at.startsWith("/mnt/") || at.startsWith("/storage/") || at.startsWith("/media/");
                if (at.startsWith("/storage/emulated") || at.startsWith("/storage/self") || at.startsWith("/mnt/runtime")
                        || at.startsWith("/mnt/user") || at.startsWith("/mnt/pass_through") || at.startsWith("/mnt/installer")
                        || at.startsWith("/mnt/androidwritable") || at.startsWith("/mnt/vendor")) continue;
                if (disk || place) out.add(at);
            }
        } catch (Exception ignored) {}
        return out;
    }

    /** The NoorQuranTV folder on this drive, or up to two folders deeper (some TVs add /sda/sda1). */
    File findBase(File dir, int depth) {
        File base = new File(dir, ROOT);
        if (base.isDirectory()) return base;
        File[] list = dir.listFiles();
        if (list == null) return null;
        for (File d : list) if (d.getName().equalsIgnoreCase(ROOT) && d.isDirectory()) return d;
        if (depth <= 0 || list.length > 60) return null;
        for (File d : list) {
            String n = d.getName();
            if (n.startsWith(".") || n.equals("Android") || n.equals("emulated") || n.equals("self") || !d.isDirectory()) continue;
            File b = findBase(d, depth - 1);
            if (b != null) return b;
        }
        return null;
    }

    // ---------- "Choose folder": the user points to the pendrive with the TV's own file picker ----------
    static final int PICK = 21;

    void pickFolder() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, PICK);
        } catch (Exception e) {
            js("window.onPick&&onPick('none')"); // this TV has no file picker
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != PICK) return;
        if (result != RESULT_OK || data == null || data.getData() == null) { js("window.onPick&&onPick('cancel')"); return; }
        Uri tree = data.getData();
        try { getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
        getSharedPreferences("usb", MODE_PRIVATE).edit().putString("tree", tree.toString()).apply();
        js("window.onPick&&onPick('ok')");
    }

    /** {id, name, "d" for a folder, size} of everything inside one folder of the chosen place */
    List<String[]> children(Uri tree, String id) {
        List<String[]> out = new ArrayList<>();
        String[] proj = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE};
        try (Cursor c = getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), proj, null, null, null)) {
            if (c != null) while (c.moveToNext())
                out.add(new String[]{c.getString(0), String.valueOf(c.getString(1)), DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)) ? "d" : "", String.valueOf(c.getLong(3))});
        } catch (Exception ignored) {}
        return out;
    }

    /** Works whether the user chose the pendrive, the NoorQuranTV folder, or one reciter's folder. */
    void scanTree(Map<String, JSONObject> folders) {
        String saved = getSharedPreferences("usb", MODE_PRIVATE).getString("tree", null);
        if (saved == null) return;
        try {
            Uri tree = Uri.parse(saved);
            String id = DocumentsContract.getTreeDocumentId(tree);
            List<String[]> top = children(tree, id);
            for (String[] d : top) if (d[2].equals("d") && d[1].equalsIgnoreCase(ROOT)) { id = d[0]; top = children(tree, id); break; }
            String own = id.substring(Math.max(id.lastIndexOf('/'), id.lastIndexOf(':')) + 1);
            for (String[] d : top) {
                if (!d[2].equals("d")) { if (!own.isEmpty()) addFromStore(folders, ROOT + "/" + own, d[1], docUri(tree, d[0]), Long.parseLong(d[3])); continue; }
                if (d[1].startsWith(".") || d[1].equals("Android") || d[1].equals("LOST.DIR")) continue;
                for (String[] m : children(tree, d[0]))
                    if (!m[2].equals("d")) addFromStore(folders, ROOT + "/" + d[1], m[1], docUri(tree, m[0]), Long.parseLong(m[3]));
            }
        } catch (Exception ignored) {}
    }

    static String docUri(Uri tree, String id) { return DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(); }

    /** Plain facts about this TV, to photograph when the pendrive is not found. */
    String tvDetails() {
        StringBuilder b = new StringBuilder();
        b.append("TV: ").append(Build.MANUFACTURER).append(" / ").append(Build.MODEL).append("\n");
        b.append("Android shown: ").append(Build.VERSION.RELEASE).append(" · real level: API ").append(Build.VERSION.SDK_INT).append("\n");
        b.append("Permission: storage ").append(granted(READ[0]) ? "yes" : "NO").append(", audio ").append(granted(READ[1]) ? "yes" : "NO").append(", all files ").append(allFiles() ? "yes" : "NO").append(" · Announced: ").append(mountedAt == null ? "-" : mountedAt).append("\n");
        b.append("Chosen folder: ").append(getSharedPreferences("usb", MODE_PRIVATE).getString("tree", "-")).append("\n");
        try {
            if (Build.VERSION.SDK_INT >= 24) for (StorageVolume v : ((StorageManager) getSystemService(Context.STORAGE_SERVICE)).getStorageVolumes())
                b.append("Volume: ").append(v.getDescription(this)).append(" · ").append(v.getState()).append("\n");
        } catch (Exception ignored) {}
        b.append("Open test: ").append(same.isEmpty() ? "no files seen" : lockedWhy.isEmpty() ? "OK" : lockedWhy).append("\n");
        b.append("Mounts: ").append(mountPoints()).append("\n");
        for (File r : storageRoots()) {
            String[] l = null;
            try { l = r.list(); } catch (Exception ignored) {}
            b.append(r.getAbsolutePath()).append(" → ").append(l == null ? "locked" : l.length + " items").append(findBase(r, 2) != null ? " ✓ " + ROOT : "").append("\n");
        }
        return b.toString();
    }

    /** {"folders":{"Mishary_Alafasy":{"1":["/storage/ABCD-1234/NoorQuranTV/Mishary_Alafasy/001.mp3",839808],…}}, "roots":[…], "perm":true} */
    String scanUsb() {
        Map<String, JSONObject> folders = new LinkedHashMap<>();
        same.clear();
        JSONArray seenRoots = new JSONArray();
        // 1) Direct folder listing (works on most TVs)
        for (File r : storageRoots()) {
            try {
                File base = findBase(r, 2);
                if (base == null) continue;
                File[] subs = base.listFiles();
                if (subs == null || subs.length == 0) {
                    // The folder opens but cannot be listed: try the known reciters by name
                    subs = new File[KNOWN.length];
                    for (int i = 0; i < KNOWN.length; i++) subs[i] = new File(base, KNOWN[i]);
                }
                seenRoots.put(r.getAbsolutePath());
                for (File sub : subs) {
                    if (!sub.isDirectory()) continue;
                    File[] files = sub.listFiles();
                    if (files == null || files.length == 0) {
                        files = new File[114];
                        for (int i = 0; i < 114; i++) files[i] = new File(sub, String.format(Locale.US, "%03d.mp3", i + 1));
                    }
                    for (File f : files) {
                        Matcher m = MP3.matcher(f.getName());
                        if (!m.matches() || !f.isFile()) continue;
                        int n = Integer.parseInt(m.group(1));
                        if (n < 1 || n > 114) continue;
                        JSONObject o = folders.get(sub.getName());
                        if (o == null) { o = new JSONObject(); folders.put(sub.getName(), o); }
                        remember(sub.getName(), n, f.getAbsolutePath());
                        if (!o.has(String.valueOf(n))) o.put(String.valueOf(n), new JSONArray().put(f.getAbsolutePath()).put(f.length()));
                    }
                }
            } catch (Exception ignored) {}
        }
        // 2) Android's media library (needed on new Android versions)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                for (String vol : MediaStore.getExternalVolumeNames(this)) {
                    Uri uri = MediaStore.Audio.Media.getContentUri(vol);
                    String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE};
                    try (Cursor c = getContentResolver().query(uri, proj, MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?", new String[]{ROOT + "/%"}, null)) {
                        if (c == null) continue;
                        while (c.moveToNext()) addFromStore(folders, c.getString(1), c.getString(2), ContentUris.withAppendedId(uri, c.getLong(0)).toString(), c.getLong(3));
                    } catch (Exception ignored) {}
                }
            } else {
                Uri uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE};
                try (Cursor c = getContentResolver().query(uri, proj, MediaStore.MediaColumns.DATA + " LIKE ?", new String[]{"%/" + ROOT + "/%"}, null)) {
                    if (c != null) while (c.moveToNext()) {
                        String path = c.getString(1);
                        if (path == null) continue;
                        int i = path.indexOf("/" + ROOT + "/");
                        String rel = path.substring(i + 1, path.lastIndexOf('/') + 1);
                        addFromStore(folders, rel, path.substring(path.lastIndexOf('/') + 1), path, c.getLong(2));
                    }
                } catch (Exception ignored) {}
            }
        } catch (Throwable ignored) {}
        // 3) The folder the user chose by hand (also when the files are seen but the TV refuses to open them)
        lockedWhy = folders.isEmpty() ? "" : whyLocked();
        if (folders.isEmpty() || !lockedWhy.isEmpty()) {
            scanTree(folders);
            lockedWhy = folders.isEmpty() ? "" : whyLocked();
        }
        try {
            JSONObject out = new JSONObject();
            JSONObject fo = new JSONObject();
            for (Map.Entry<String, JSONObject> e : folders.entrySet()) fo.put(e.getKey(), e.getValue());
            out.put("folders", fo);
            out.put("roots", seenRoots);
            out.put("perm", hasPermission());
            out.put("locked", !lockedWhy.isEmpty());
            out.put("sdk", Build.VERSION.SDK_INT);
            return out.toString();
        } catch (Exception e) {
            return "{\"folders\":{}}";
        }
    }

    volatile String lockedWhy = ""; // files are seen, but none of them can be opened: the TV's answer

    /** Really opens a file or two. Seeing a file name does not mean that the TV lets us read it. */
    String whyLocked() {
        String why = "";
        int tried = 0;
        for (Set<String> g : same.values()) {
            for (String src : new ArrayList<>(g)) {
                try (InputStream in = src.startsWith("content:") ? getContentResolver().openInputStream(Uri.parse(src)) : new FileInputStream(src)) {
                    if (in != null && in.read() >= 0) return "";
                    why = "empty file " + src;
                } catch (Exception e) { why = e.getClass().getSimpleName() + " " + e.getMessage(); }
            }
            if (++tried >= 3) break;
        }
        return why;
    }

    /** The same file can have several addresses on a TV; if one cannot be opened, another often can. */
    void remember(String folder, int n, String src) {
        String k = folder + "/" + n;
        Set<String> g = same.get(k);
        if (g == null) { g = Collections.synchronizedSet(new LinkedHashSet<>()); same.put(k, g); }
        if (g.size() < 8) g.add(src);
    }

    void addFromStore(Map<String, JSONObject> folders, String rel, String name, String src, long size) {
        try {
            if (rel == null || name == null) return;
            String[] parts = rel.split("/");
            if (parts.length < 2 || !parts[0].equalsIgnoreCase(ROOT)) return;
            Matcher m = MP3.matcher(name);
            if (!m.matches()) return;
            int n = Integer.parseInt(m.group(1));
            if (n < 1 || n > 114) return;
            JSONObject o = folders.get(parts[1]);
            if (o == null) { o = new JSONObject(); folders.put(parts[1], o); }
            remember(parts[1], n, src);
            if (!o.has(String.valueOf(n))) o.put(String.valueOf(n), new JSONArray().put(src).put(size));
        } catch (Exception ignored) {}
    }

    // ---------- one-time word timing download (QUA, straight from their GitHub release) ----------
    static final String QUA = "https://github.com/QUD-Technologies/quranic-universal-audio/releases/latest/download/";
    static final Pattern SLUG = Pattern.compile("^[a-z0-9_]+$");
    volatile boolean quaBusy = false;

    File quaFile(String slug) { return new File(getFilesDir(), "qua_" + slug + ".json"); }

    void quaDownload(final String slug) {
        if (!SLUG.matcher(slug).matches() || quaBusy) return;
        quaBusy = true;
        new Thread(() -> {
            boolean ok = false;
            File tmp = new File(getFilesDir(), "qua.part");
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(QUA + slug + ".zip").openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                if (c.getResponseCode() == 200) try (ZipInputStream z = new ZipInputStream(c.getInputStream())) {
                    ZipEntry e;
                    while ((e = z.getNextEntry()) != null) {
                        if (!e.getName().endsWith("word_timestamps.json.gz")) continue;
                        GZIPInputStream g = new GZIPInputStream(z);
                        try (FileOutputStream o = new FileOutputStream(tmp)) {
                            byte[] buf = new byte[65536];
                            int n;
                            while ((n = g.read(buf)) > 0) o.write(buf, 0, n);
                        }
                        ok = tmp.length() > 100000 && tmp.renameTo(quaFile(slug));
                        break;
                    }
                }
            } catch (Exception ex) {
                ok = false;
            } finally {
                if (c != null) c.disconnect();
                if (!ok) tmp.delete();
                quaBusy = false;
            }
            js("window.onQua&&onQua(" + ok + ")");
        }).start();
    }

    // ---------- bridge used by index.html ----------
    class Bridge {
        @JavascriptInterface public String scan() { return scanUsb(); }
        @JavascriptInterface public void pick() { ui.post(MainActivity.this::pickFolder); }
        @JavascriptInterface public String details() { return tvDetails(); }
        @JavascriptInterface public boolean hasPerm() { return hasPermission(); }
        @JavascriptInterface public void askPerm() { ui.post(MainActivity.this::allowPressed); }

        @JavascriptInterface public void quaFetch(String slug) { quaDownload(slug); }
        @JavascriptInterface public String quaRead(String slug) {
            if (!SLUG.matcher(slug).matches()) return "";
            try (InputStream in = new FileInputStream(quaFile(slug))) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return b.toString("UTF-8");
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface public String asset(String path) {
            try (InputStream in = getAssets().open(path)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return b.toString("UTF-8");
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface public void play(String src, int ms) { playAudio(src, Math.max(0, ms)); }
        @JavascriptInterface public void pause() { pauseAudio(); js("window.onAudio&&onAudio('paused')"); }
        @JavascriptInterface public void resume() {
            ui.post(MainActivity.this::resumeAudio);
        }
        @JavascriptInterface public void stop() { stopAudio(); }
        @JavascriptInterface public void seek(int ms) {
            setPos(ms);
            ui.post(() -> seekAudio(Math.max(0, ms)));
        }
        @JavascriptInterface public void web(String ev, int ms, int len) { ui.post(() -> webNews(ev, ms, len)); }
        @JavascriptInterface public String audioLog() { return ENGINE[engine] + (audioLog.isEmpty() ? "" : " · " + audioLog); }
        @JavascriptInterface public int pos() { return getPos(); }
        @JavascriptInterface public int dur() { return duration; }
        @JavascriptInterface public boolean isPlaying() { return playing; }
        @JavascriptInterface public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName + " (build " + getPackageManager().getPackageInfo(getPackageName(), 0).versionCode + ")"; }
            catch (Exception e) { return ""; }
        }
        @JavascriptInterface public void exit() {
            ui.post(() -> {
                stopAudio();
                finish();
                // some TVs apply a new permission only when the app starts completely fresh
                if (!lockedWhy.isEmpty()) ui.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 400);
            });
        }
    }
}
