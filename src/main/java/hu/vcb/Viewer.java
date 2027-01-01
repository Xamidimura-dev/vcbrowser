package hu.vcb;

import android.app.Activity;
import android.graphics.ImageDecoder;
import android.graphics.drawable.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;

/** Képnézegető: csak memóriában dolgozik, nincs előzmény és gyorsítótár. */
public class Viewer extends Activity {
  static Vc vc;
  static List<Vc.Entry> images;

  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private ImageView image;
  private TextView title;
  private LinearLayout bar;
  private int index;
  private volatile int request;

  static boolean isImage(String n) { return n.matches("(?i).*\\.(jpe?g|png|gif|webp|bmp|heic|heif|avif|dng)"); }

  @Override protected void onCreate(Bundle s) {
    super.onCreate(s);
    if (images == null) { finish(); return; }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(0xff000000);
    image = new ImageView(this);
    root.addView(image);
    bar = new LinearLayout(this);
    bar.setBackgroundColor(0x99000000);
    bar.setPadding(16, 64, 16, 8);
    button("◀", -1);
    title = new TextView(this);
    title.setTextColor(-1);
    bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
    button("▶", 1);
    root.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
    ScaleGestureDetector pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
      @Override public boolean onScale(ScaleGestureDetector d) { zoom(image.getScaleX() * d.getScaleFactor()); return true; }
    });
    GestureDetector touch = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
      @Override public boolean onSingleTapConfirmed(MotionEvent e) {
        bar.setVisibility(bar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        return true;
      }
      @Override public boolean onDoubleTap(MotionEvent e) { zoom(image.getScaleX() > 1 ? 1 : 3); return true; }
      @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
        image.setTranslationX(image.getTranslationX() - dx);
        image.setTranslationY(image.getTranslationY() - dy);
        zoom(image.getScaleX());
        return true;
      }
      @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
        if (image.getScaleX() == 1 && Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 800) show(index + (vx < 0 ? 1 : -1));
        return true;
      }
    });
    root.setOnTouchListener((v, ev) -> { pinch.onTouchEvent(ev); touch.onTouchEvent(ev); return true; });
    setContentView(root);
    getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
    show(getIntent().getIntExtra("i", 0));
  }

  private void button(String label, int step) {
    Button b = new Button(this);
    b.setText(label);
    b.setOnClickListener(v -> show(index + step));
    bar.addView(b);
  }

  private void zoom(float z) {
    z = Math.max(1, Math.min(8, z));
    image.setScaleX(z);
    image.setScaleY(z);
    float x = image.getWidth() * (z - 1) / 2, y = image.getHeight() * (z - 1) / 2;
    image.setTranslationX(Math.max(-x, Math.min(x, image.getTranslationX())));
    image.setTranslationY(Math.max(-y, Math.min(y, image.getTranslationY())));
  }

  private void show(int i) {
    if (i < 0 || i >= images.size()) return;
    index = i;
    int r = ++request;
    Vc.Entry e = images.get(i);
    zoom(1);
    image.setImageDrawable(null);
    title.setText((i + 1) + "/" + images.size() + "  " + e.name);
    io.execute(() -> {
      if (r != request) return;
      try {
        Vc.Data d = vc.open(e);
        if (d.size > 150 << 20) throw new IOException("Túl nagy kép");
        byte[] b = new byte[(int) d.size];
        int p = 0;
        while (p < b.length) p += d.read(p, b, p, Math.min(1 << 20, b.length - p));
        Drawable img = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(b)), (dec, info, src) -> {
          int max = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
          if (max > 4096) dec.setTargetSampleSize((max + 4095) / 4096);
        });
        runOnUiThread(() -> {
          if (r != request) return;
          image.setImageDrawable(img);
          if (img instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) img).start();
        });
      } catch (Throwable x) {
        runOnUiThread(() -> { if (r == request) title.setText("Hiba: " + x.getMessage()); });
      }
    });
  }

  @Override protected void onDestroy() {
    io.shutdownNow();
    super.onDestroy();
  }
}
