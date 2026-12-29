package org.sttbench.micrec;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Re-records clips through the phone's own loudspeaker and microphone.
 *
 * <pre>am start -n org.sttbench.micrec/.MainActivity --es list list.txt [--ei lead_ms 500] [--ei tail_ms 700]</pre>
 *
 * {@code files/in/<list>} names one WAV per line (all in {@code files/in}); each is played on the
 * media stream while an {@link AudioRecord} opened exactly like CleverKeys' AudioCapture
 * (VOICE_RECOGNITION, 16 kHz, mono, 16-bit) records it, and the recording is written to
 * {@code files/out/<same name>}. The recorder starts {@code lead_ms} before playback and stops
 * {@code tail_ms} after it, as a dictation has room sound on both sides. Progress goes to logcat
 * under tag MICREC; "MICREC done" is the last line. A recording made while the activity was not
 * in front is marked "paused=1": Android silences the microphone of an app that is not on top.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "MICREC";
    private static final int SAMPLE_RATE = 16_000;
    /** CleverKeys' AudioCapture.BUFFER_SECONDS. */
    private static final int BUFFER_SECONDS = 4;
    private static final int GAP_MS = 300;

    private volatile boolean paused;
    private TextView status;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        status = new TextView(this);
        status.setTextSize(18);
        status.setPadding(48, 160, 48, 48);
        status.setText("STT microphone test: playing and recording clips.");
        setContentView(status);
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "error no RECORD_AUDIO");
            finish();
            return;
        }
        final String list = getIntent().getStringExtra("list");
        final int leadMs = getIntent().getIntExtra("lead_ms", 500);
        final int tailMs = getIntent().getIntExtra("tail_ms", 700);
        new Thread(() -> runAll(list, leadMs, tailMs), "micrec").start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        paused = true;
        Log.w(TAG, "paused");
    }

    @Override
    protected void onResume() {
        super.onResume();
        paused = false;
    }

    private void runAll(String list, int leadMs, int tailMs) {
        File in = new File(getFilesDir(), "in");
        File out = new File(getFilesDir(), "out");
        out.mkdirs();
        List<String> names = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(new File(in, list).toPath(), StandardCharsets.UTF_8)) {
                if (!line.trim().isEmpty()) names.add(line.trim());
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "error list " + e);
            finishOnMain();
            return;
        }
        int done = 0;
        for (int i = 0; i < names.size(); i++) {
            final String name = names.get(i);
            final String label = (i + 1) + "/" + names.size() + " " + name;
            runOnUiThread(() -> status.setText("STT microphone test\n" + label));
            try {
                Log.i(TAG, "clip " + label + " " + recordOne(new File(in, name), new File(out, name), leadMs, tailMs));
                done++;
            } catch (Exception e) {
                Log.e(TAG, "error clip " + label + " " + e);
            }
            sleep(GAP_MS);
        }
        Log.i(TAG, "done " + done + "/" + names.size());
        finishOnMain();
    }

    private void finishOnMain() {
        runOnUiThread(this::finish);
    }

    /** Plays {@code src} and writes what the microphone heard to {@code dst}; returns a log summary. */
    private String recordOne(File src, File dst, int leadMs, int tailMs) throws Exception {
        boolean wasPaused = paused;
        int minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufBytes = Math.max(minBuf, SAMPLE_RATE * 2 * BUFFER_SECONDS);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            throw new IOException("AudioRecord not initialised");
        }
        final ByteArrayOutputStream pcm = new ByteArrayOutputStream(SAMPLE_RATE * 2 * 30);
        final boolean[] stop = {false};
        MediaPlayer mp = new MediaPlayer();
        try {
            rec.startRecording();
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[3200]; // 100 ms
                while (true) {
                    synchronized (stop) {
                        if (stop[0]) break;
                    }
                    int n = rec.read(buf, 0, buf.length);
                    if (n > 0) pcm.write(buf, 0, n);
                    else if (n < 0) break;
                }
            }, "micrec-read");
            reader.start();
            sleep(leadMs);
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(src.getPath());
            mp.prepare();
            final CountDownLatch ended = new CountDownLatch(1);
            mp.setOnCompletionListener(p -> ended.countDown());
            mp.setOnErrorListener((p, what, extra) -> {
                Log.e(TAG, "error player " + what + " " + extra);
                ended.countDown();
                return true;
            });
            int durationMs = mp.getDuration();
            mp.start();
            boolean completed = ended.await(durationMs + 5_000L, TimeUnit.MILLISECONDS);
            sleep(tailMs);
            synchronized (stop) {
                stop[0] = true;
            }
            reader.join(2_000);
            rec.stop();
            wasPaused |= paused;
            byte[] data = pcm.toByteArray();
            writeWav(dst, data);
            // level check: peak and how many samples sit at full scale (clipping)
            ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            int peak = 0, clipped = 0, n = data.length / 2;
            double sumSq = 0;
            for (int i = 0; i < n; i++) {
                int v = Math.abs(bb.getShort(i * 2));
                if (v > peak) peak = v;
                if (v >= 32_700) clipped++;
                sumSq += (double) v * v;
            }
            return "play_ms=" + durationMs + " samples=" + n + " peak=" + peak + " clipped=" + clipped
                    + " rms=" + Math.round(Math.sqrt(sumSq / Math.max(1, n)))
                    + " completed=" + (completed ? 1 : 0) + " paused=" + (wasPaused ? 1 : 0);
        } finally {
            mp.release();
            rec.release();
        }
    }

    private static void writeWav(File dst, byte[] pcm) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length);
        try (FileOutputStream o = new FileOutputStream(dst)) {
            o.write(h.array());
            o.write(pcm);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
