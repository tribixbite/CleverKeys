package org.kbbench.host;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsAnimation;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * Keyboard-bench host activity (scripts/kb-bench). One EditText, the same for every keyboard:
 * inputType text + autoCorrect + capSentences + multiLine (a messaging field), no suggestions
 * suppressed, no app-side autofill. Everything the harness needs is logged under tag KBB with
 * System.nanoTime() (CLOCK_MONOTONIC, the clock the injector also prints), one event per line:
 *
 *   KBB TXT <nanos> <compStart> <compEnd> <selEnd> <escaped text>   after every text change
 *   KBB INS <nanos> <imeVisible 0|1> <imeBottomPx> <navBarPx>       every insets dispatch
 *   KBB ANIM_START|ANIM_END <nanos> <imeVisible 0|1> <imeBottomPx>  IME insets animation
 *   KBB TOUCH <nanos> <action> <eventTimeMs>                        touches on the field
 *   KBB FOCUS <nanos> <0|1>                                         field focus changes
 *   KBB PLAY_START|PLAY_END <nanos> <asset>                         voice clip playback
 *
 * The IME insets turn visible only once the window manager has seen the IME window drawn
 * (ImeInsetsSourceProvider waits for the IME surface), so INS vis=1 marks "keyboard drawn"
 * the same way for every keyboard; ANIM_END marks it fully slid in.
 *
 * Control broadcasts (am broadcast -p org.kbbench.host -a <action>):
 *   org.kbbench.CLEAR            setText("") (TextView restarts the IME input: a clean state)
 *   org.kbbench.HIDE             hide the keyboard and clear the field's focus
 *   org.kbbench.DUMP             log the current text (TXT) and IME insets (INS) lines
 *   org.kbbench.PLAY --es asset voice/<name>.wav   play a bundled clip through the speaker
 *   org.kbbench.STOP             stop playback
 */
public class MainActivity extends Activity {
    private static final String TAG = "KBB";
    private EditText field;
    private MediaPlayer player;

    /** Escape text so one log line always holds the whole field (newlines, backslashes). */
    private static String esc(CharSequence s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else b.append(c);
        }
        return b.toString();
    }

    private void logText() {
        Editable e = field.getText();
        Log.i(TAG, "TXT " + System.nanoTime() + " " + BaseInputConnection.getComposingSpanStart(e)
                + " " + BaseInputConnection.getComposingSpanEnd(e) + " " + field.getSelectionEnd()
                + " |" + esc(e) + "|");
    }

    /** "imeVisible imeBottomPx navBarBottomPx" (the nav bar height lets the harness keep its
     *  probe taps off the navigation buttons). */
    private static String imeState(WindowInsets in) {
        boolean vis = in.isVisible(WindowInsets.Type.ime());
        int bottom = in.getInsets(WindowInsets.Type.ime()).bottom;
        int nav = in.getInsets(WindowInsets.Type.navigationBars()).bottom;
        return (vis ? "1" : "0") + " " + bottom + " " + nav;
    }

    private final BroadcastReceiver control = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (a == null) return;
            switch (a) {
                case "org.kbbench.CLEAR":
                    field.setText("");
                    logText();
                    break;
                case "org.kbbench.HIDE": {
                    InputMethodManager imm = getSystemService(InputMethodManager.class);
                    imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
                    field.clearFocus();
                    Log.i(TAG, "HIDDEN " + System.nanoTime());
                    break;
                }
                case "org.kbbench.DUMP": {
                    logText();
                    WindowInsets in = field.getRootView().getRootWindowInsets();
                    if (in != null) Log.i(TAG, "INS " + System.nanoTime() + " " + imeState(in));
                    break;
                }
                case "org.kbbench.PLAY":
                    play(i.getStringExtra("asset"));
                    break;
                case "org.kbbench.STOP":
                    stopPlayback();
                    break;
                default:
                    break;
            }
        }
    };

    private void stopPlayback() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    /** Play a clip bundled in the APK's assets through the loudspeaker (media stream). */
    private void play(String asset) {
        stopPlayback();
        if (asset == null) return;
        try (AssetFileDescriptor fd = getAssets().openFd(asset)) {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
            mp.setOnCompletionListener(m -> {
                Log.i(TAG, "PLAY_END " + System.nanoTime() + " " + asset);
                stopPlayback();
            });
            mp.prepare();
            player = mp;
            Log.i(TAG, "PLAY_START " + System.nanoTime() + " " + asset);
            mp.start();
        } catch (Exception ex) {
            Log.w(TAG, "PLAY_FAIL " + System.nanoTime() + " " + asset + " " + ex);
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        // Draw edge to edge so the app receives IME insets (and their animation) itself.
        getWindow().setDecorFitsSystemWindows(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(18, 18, 18));
        root.setGravity(Gravity.TOP);

        field = new EditText(this);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setTextColor(Color.WHITE);
        field.setTextSize(18f);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setMinLines(4);
        field.setBackgroundColor(Color.rgb(40, 40, 40));
        field.setContentDescription("kbbench-field");

        TextView note = new TextView(this);
        note.setText("KB Bench host: field above. Controlled over adb (scripts/kb-bench).");
        note.setTextColor(Color.GRAY);
        note.setPadding(24, 24, 24, 24);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(24, 24, 24, 0);
        root.addView(field, lp);
        root.addView(note);
        setContentView(root);

        root.setOnApplyWindowInsetsListener((v, in) -> {
            int top = in.getInsets(WindowInsets.Type.systemBars()).top;
            v.setPadding(0, top, 0, 0);
            Log.i(TAG, "INS " + System.nanoTime() + " " + imeState(in));
            return in;
        });
        root.setWindowInsetsAnimationCallback(new WindowInsetsAnimation.Callback(
                WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            @Override
            public void onPrepare(WindowInsetsAnimation a) {
                if ((a.getTypeMask() & WindowInsets.Type.ime()) != 0)
                    Log.i(TAG, "ANIM_PREPARE " + System.nanoTime());
            }

            @Override
            public WindowInsetsAnimation.Bounds onStart(WindowInsetsAnimation a,
                                                        WindowInsetsAnimation.Bounds b) {
                if ((a.getTypeMask() & WindowInsets.Type.ime()) != 0)
                    Log.i(TAG, "ANIM_START " + System.nanoTime() + " " + a.getDurationMillis());
                return b;
            }

            @Override
            public WindowInsets onProgress(WindowInsets in, List<WindowInsetsAnimation> running) {
                return in;
            }

            @Override
            public void onEnd(WindowInsetsAnimation a) {
                if ((a.getTypeMask() & WindowInsets.Type.ime()) != 0) {
                    WindowInsets in = root.getRootWindowInsets();
                    Log.i(TAG, "ANIM_END " + System.nanoTime() + " "
                            + (in == null ? "? ?" : imeState(in)));
                }
            }
        });

        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { logText(); }
        });
        field.setOnTouchListener((v, ev) -> {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_UP)
                Log.i(TAG, "TOUCH " + System.nanoTime() + " " + act + " " + ev.getEventTime());
            return false;
        });
        field.setOnFocusChangeListener((v, has) ->
                Log.i(TAG, "FOCUS " + System.nanoTime() + " " + (has ? 1 : 0)));

        IntentFilter f = new IntentFilter();
        for (String a : new String[]{"org.kbbench.CLEAR", "org.kbbench.HIDE", "org.kbbench.DUMP",
                "org.kbbench.PLAY", "org.kbbench.STOP"}) f.addAction(a);
        registerReceiver(control, f, Context.RECEIVER_EXPORTED);
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(control);
        stopPlayback();
        super.onDestroy();
    }
}
