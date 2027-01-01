package hu.vcb;

import android.app.Activity;
import android.os.*;
import android.text.format.DateUtils;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.util.List;
import org.videolan.libvlc.*;
import org.videolan.libvlc.util.VLCVideoLayout;

/** Beépített lejátszó (libVLC). Nem ír a tárhelyre, csak memóriában pufferel. */
public class Player extends Activity {
  static Vc vc;
  static List<Vc.Entry> videos;
  static int index;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private LibVLC lib;
  private MediaPlayer mp;
  private VLCVideoLayout screen;
  private ParcelFileDescriptor fd;
  private TextView title, time;
  private SeekBar seek;
  private LinearLayout bar, buttons;
  private long resume;
  private int request;
  private boolean dragging, ended;

  static boolean isVideo(String n) {
    return n.matches("(?i).*\\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v|mpg|mpeg|ts|m2ts|mts|vob|3gp|ogv|divx|asf|rm|rmvb)") || Share.mime(n).startsWith("video/");
  }

  @Override protected void onCreate(Bundle s) {
    super.onCreate(s);
    if (videos == null) { finish(); return; }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    FrameLayout root = new FrameLayout(this);
    screen = new VLCVideoLayout(this);
    root.addView(screen);
    bar = new LinearLayout(this);
    bar.setOrientation(LinearLayout.VERTICAL);
    bar.setBackgroundColor(0x99000000);
    bar.setPadding(32, 16, 32, 48);
    title = text();
    time = text();
    seek = new SeekBar(this);
    bar.addView(seek);
    buttons = new LinearLayout(this);
    bar.addView(buttons);
    button("⏮", () -> play(index - 1, 0));
    button("−10s", () -> mp.setTime(Math.max(0, mp.getTime() - 10000)));
    button("⏯", () -> { if (ended) play(index, 0); else if (mp.isPlaying()) mp.pause(); else mp.play(); });
    button("+10s", () -> mp.setTime(mp.getTime() + 10000));
    button("⏭", () -> play(index + 1, 0));
    root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
    screen.setOnClickListener(v -> bar.setVisibility(bar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
    setContentView(root);
    getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());

    lib = new LibVLC(this);
    mp = new MediaPlayer(lib);
    mp.setEventListener(e -> {
      if (e.type == MediaPlayer.Event.EndReached) { ended = true; ui.post(() -> play(index + 1, 0)); }
      if (e.type == MediaPlayer.Event.EncounteredError) ui.post(() -> title.setText("Ez a fájl nem játszható le"));
    });
    seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      public void onProgressChanged(SeekBar b, int p, boolean user) {}
      public void onStartTrackingTouch(SeekBar b) { dragging = true; }
      public void onStopTrackingTouch(SeekBar b) { dragging = false; mp.setTime(b.getProgress()); }
    });
    ui.post(new Runnable() {
      public void run() {
        long t = Math.max(0, mp.getTime()), len = Math.max(0, mp.getLength());
        if (!dragging) { seek.setMax((int) len); seek.setProgress((int) t); }
        time.setText(DateUtils.formatElapsedTime(t / 1000) + " / " + DateUtils.formatElapsedTime(len / 1000));
        ui.postDelayed(this, 500);
      }
    });
  }

  private TextView text() {
    TextView t = new TextView(this);
    t.setTextColor(-1);
    bar.addView(t);
    return t;
  }

  private void button(String label, Runnable r) {
    Button b = new Button(this);
    b.setText(label);
    b.setOnClickListener(v -> r.run());
    buttons.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
  }

  private static void close(ParcelFileDescriptor p) {
    try { if (p != null) p.close(); } catch (IOException e) { /* már zárva */ }
  }

  private void play(int i, long at) {
    if (i < 0 || i >= videos.size()) return;
    index = i;
    ended = false;
    Vc.Entry e = videos.get(i);
    int r = ++request;
    mp.stop();
    title.setText((i + 1) + "/" + videos.size() + "  " + e.name);
    new Thread(() -> {
      try {
        ParcelFileDescriptor next = getContentResolver().openFileDescriptor(Share.add(vc.open(e), e.name), "r");
        ui.post(() -> {
          if (r != request || isDestroyed()) { close(next); return; }
          close(fd);
          fd = next;
          Media m = new Media(lib, fd.getFileDescriptor());
          m.setHWDecoderEnabled(true, false);
          if (at > 0) m.addOption(":start-time=" + at / 1000);
          mp.setMedia(m);
          m.release();
          mp.play();
        });
      } catch (Exception x) { ui.post(() -> title.setText("Hiba: " + x.getMessage())); }
    }).start();
  }

  @Override protected void onStart() {
    super.onStart();
    mp.attachViews(screen, null, false, false);
    play(index, resume);
  }

  @Override protected void onStop() {
    resume = ended ? 0 : Math.max(0, mp.getTime());
    request++;
    mp.stop();
    mp.detachViews();
    close(fd);
    fd = null;
    super.onStop();
  }

  @Override protected void onDestroy() {
    ui.removeCallbacksAndMessages(null);
    if (mp != null) { mp.release(); lib.release(); }
    super.onDestroy();
  }
}
