package io.github.osamudazai666.skipintro;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Process;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** One optional analysis per playing file. Publish copies, never mutate catalog or chapter results. */
public final class AudioScan implements Runnable {
    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "SkipIntro-audio");
        thread.setDaemon(true);
        return thread;
    });
    private static String playing;
    private static boolean canSeekCredits;
    private static volatile AudioScan current;
    private static volatile boolean compare = true, quiet = true;

    private final PlayerInfo info;
    private final Lookup.Times original;
    private final boolean credits;
    private volatile Lookup.Times found;
    private volatile AudioSource source;
    private Future<?> task;

    /** Called by the patch only if the corresponding Morphe option is turned off. */
    public static void disableComparison() { compare = false; }
    public static void disableQuiet() { quiet = false; }

    private AudioScan(PlayerInfo info, Lookup.Times original) {
        this.info = info;
        this.original = original;
        credits = canSeekCredits;
    }

    static synchronized void playing(String key, boolean seekCredits) {
        if (Objects.equals(playing, key) && canSeekCredits == seekCredits) return;
        cancel();
        playing = key;
        canSeekCredits = seekCredits;
    }

    private static void cancel() {
        AudioScan old = current;
        current = null;
        if (old != null) {
            AudioSource open = old.source;
            if (open != null) open.close();
            old.task.cancel(true);
        }
    }

    static synchronized void request(PlayerInfo info, Lookup.Times times) {
        if ((!compare && !quiet) || info.streamUrl == null || times == null || times.durationMs < 60000
            || times.durationMs > 86400000 || !info.key().equals(playing)) return;
        if (current != null) {
            if (Math.abs(current.original.durationMs - times.durationMs) <= 2000) return;
            cancel();
        }
        AudioScan scan = new AudioScan(info, times);
        current = scan;
        scan.task = worker.submit(scan);
    }

    static Lookup.Times apply(String key, Lookup.Times original) {
        AudioScan scan = current;
        if (scan == null || original == null || !scan.info.key().equals(key)) return original;
        // A second unsuccessful lookup creates a new empty object. Keep an existing local
        // match through retries, but give any new catalog or chapter timings priority.
        if (scan.original != original && (!original.isEmpty() || !scan.original.isEmpty()
            || original.durationMs != scan.original.durationMs)) return original;
        Lookup.Times result = scan.found;
        return result == null ? original : result;
    }

    private boolean eligible(long end) {
        return quiet && end >= 3000 && end < original.durationMs - 3000;
    }

    @Override public void run() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            Context app = App.context();
            if (app == null || current != this) return;
            ConnectivityManager network = app.getSystemService(ConnectivityManager.class);
            if (network == null || network.isActiveNetworkMetered()) return;
            AudioHistory history = compare ? AudioHistory.forVideo(app.getCacheDir(), VideoId.parse(info)) : null;
            boolean intro = history != null && (original.introStartMs < 0 || credits && original.introIsRecap);
            // The older player's credits control jumps to the next episode. Never link an estimate to it.
            boolean outro = history != null && credits && original.outroStartMs < 0;
            boolean early = eligible(original.introEndMs) || credits && eligible(original.recapEndMs);
            boolean late = credits && (eligible(original.outroEndMs) || eligible(original.previewEndMs));
            if (!intro && !outro && !early && !late) return;
            try (AudioSource file = new AudioSource(info.streamUrl, network);
                 AudioDecoder decoder = new AudioDecoder(file)) {
                source = file;
                if (current != this || !decoder.open(original.durationMs)) return;
                Lookup.Times result = new Lookup.Times(original);
                if (early) {
                    result.introEndMs = pause(decoder, result.introStartMs, result.introEndMs);
                    if (credits) result.recapEndMs = pause(decoder, result.recapStartMs, result.recapEndMs);
                    found = new Lookup.Times(result);
                }
                if (intro && match(decoder, history, result, true)) found = new Lookup.Times(result);
                if (late) {
                    result.outroEndMs = pause(decoder, result.outroStartMs, result.outroEndMs);
                    result.previewEndMs = pause(decoder, result.previewStartMs, result.previewEndMs);
                    found = new Lookup.Times(result);
                }
                if (outro && match(decoder, history, result, false)) found = result;
            }
        } catch (IOException | RuntimeException ignored) {
            // Unsupported files, network limits or decoder contention leave the original buttons usable.
            // Exceptions can contain private stream URLs, so don't log them.
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            source = null;
        }
    }

    private long pause(AudioDecoder decoder, long start, long end) throws IOException {
        if (!eligible(end)) return end;
        long target = decoder.read(end - 2500, 3100, false).quietEnd(end);
        return target >= start + 3000 ? target : end;
    }

    private boolean match(AudioDecoder decoder, AudioHistory history, Lookup.Times times, boolean opening)
            throws IOException, InterruptedException {
        int length = (int) Math.min(times.durationMs / 2, opening ? 180000 : 120000);
        long from = opening ? 0 : times.durationMs - length;
        AudioMatch.Window window = decoder.read(from, length, true);
        byte[] print = window.fingerprint();
        if (current != this) return false;
        AudioMatch hit = history.remember(opening, print);
        if (hit == null || current != this || hit.endMs >= print.length / 3 * 100 - 300) return false;
        long start = from + hit.startMs;
        long end = hit.target(window, quiet);
        if (opening) {
            if (times.introIsRecap) {
                if (!credits || start < times.introEndMs) return false;
                times.recapStartMs = times.introStartMs;
                times.recapEndMs = times.introEndMs;
                times.introIsRecap = false;
            }
            times.introStartMs = start;
            times.introEndMs = end;
        } else {
            if (times.previewStartMs >= 0 && end > times.previewStartMs) return false;
            times.outroStartMs = start;
            times.outroEndMs = end;
        }
        return true;
    }
}
