package hu.vcb;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.*;
import android.system.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public class Main extends Activity {
  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private final List<Uri> keys = new ArrayList<>();
  private final Deque<Vc.Entry> path = new ArrayDeque<>();
  private List<Vc.Entry> items = new ArrayList<>();
  private Uri volume;
  private Vc vc;
  private Vc.Entry export;
  private LinearLayout form, root;
  private ListView list;
  private TextView status;
  private EditText pass, pim;
  private boolean busy;

  @Override protected void onCreate(Bundle s) {
    super.onCreate(s);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    root = column();
    root.setOnApplyWindowInsetsListener((v, in) -> {
      android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
      v.setPadding(i.left + 32, i.top + 16, i.right + 32, i.bottom);
      return in;
    });
    status = new TextView(this);
    root.addView(status);
    form = column();
    button("Kötet kiválasztása", () -> pick(1));
    pass = field("Jelszó", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    pim = field("PIM (üres = alapértelmezett)", InputType.TYPE_CLASS_NUMBER);
    button("Kulcsfájl hozzáadása", () -> pick(2));
    button("Megnyitás", this::open);
    root.addView(form);
    list = new ListView(this);
    list.setOnItemClickListener((a, v, p, id) -> tap(items.get(p)));
    list.setOnItemLongClickListener((a, v, p, id) -> {
      if (!busy && !items.get(p).dir) save(items.get(p));
      return true;
    });
    root.addView(list);
    setContentView(root);
    getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
  }

  private LinearLayout column() {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(LinearLayout.VERTICAL);
    return l;
  }

  private void button(String text, Runnable r) {
    Button b = new Button(this);
    b.setText(text);
    b.setOnClickListener(v -> { if (!busy) r.run(); });
    form.addView(b);
  }

  private EditText field(String hint, int type) {
    EditText e = new EditText(this);
    e.setHint(hint);
    e.setInputType(type);
    form.addView(e);
    return e;
  }

  private void pick(int code) {
    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), code);
  }

  @Override protected void onActivityResult(int code, int result, Intent data) {
    if (result != RESULT_OK || data == null) return;
    Uri u = data.getData();
    if (code == 1) { volume = u; status.setText("Kötet: " + u.getLastPathSegment()); }
    if (code == 2) { keys.add(u); status.setText("Kulcsfájlok száma: " + keys.size()); }
    if (code == 3 && export != null) {
      Vc.Entry e = export;
      run("Mentés…", () -> {
        try (OutputStream o = getContentResolver().openOutputStream(u)) { vc.copy(e, o); }
        ui("Mentve: " + e.name);
      });
    }
  }

  interface Job { void run() throws Exception; }

  private void run(String msg, Job j) {
    busy = true;
    status.setText(msg);
    io.execute(() -> {
      try { j.run(); } catch (Throwable t) { ui("Hiba: " + t.getMessage()); }
      runOnUiThread(() -> busy = false);
    });
  }

  private void ui(String s) { runOnUiThread(() -> status.setText(s)); }

  /** pread, ha a szolgáltató tud pozicionálni; különben (cső) soros olvasás. */
  private Vc.Src source(Uri u) throws Exception {
    ParcelFileDescriptor p = getContentResolver().openFileDescriptor(u, "r");
    boolean seek = true;
    try { Os.lseek(p.getFileDescriptor(), 0, OsConstants.SEEK_CUR); } catch (ErrnoException e) { seek = false; }
    if (seek) return (pos, b, off, len) -> {
      while (len > 0) {
        int n = Os.pread(p.getFileDescriptor(), b, off, len, pos);
        if (n <= 0) throw new EOFException("Váratlan fájlvég");
        pos += n; off += n; len -= n;
      }
    };
    p.close();
    return new Vc.Src() {
      InputStream in;
      long cur;
      public void read(long pos, byte[] b, int off, int len) throws Exception {
        if (in == null || pos < cur) {
          if (in != null) in.close();
          in = getContentResolver().openInputStream(u);
          cur = 0;
        }
        while (cur < pos) {
          long n = in.skip(pos - cur);
          if (n <= 0) { if (in.read() < 0) throw new EOFException(); n = 1; }
          cur += n;
        }
        new DataInputStream(in).readFully(b, off, len);
        cur += len;
      }
    };
  }

  private void open() {
    if (volume == null) { status.setText("Előbb válassz kötetet"); return; }
    byte[] pw = pass.getText().toString().getBytes(StandardCharsets.UTF_8);
    if (pw.length == 0 && keys.isEmpty()) { status.setText("Adj meg jelszót vagy kulcsfájlt"); return; }
    int n;
    try { n = pim.length() == 0 ? 0 : Integer.parseInt(pim.getText().toString()); }
    catch (NumberFormatException e) { status.setText("Hibás PIM"); return; }
    run("Kulcs származtatása, ez eltarthat egy ideig…", () -> {
      List<InputStream> ks = new ArrayList<>();
      for (Uri k : keys) ks.add(getContentResolver().openInputStream(k));
      vc = Vc.open(source(volume), Vc.keyfile(pw, ks), n);
      show();
    });
  }

  private void show() throws Exception {
    List<Vc.Entry> l = vc.list(path.peek());
    List<String> names = new ArrayList<>();
    for (Vc.Entry e : l) names.add(e.dir ? "📁 " + e.name : e.name + "  (" + android.text.format.Formatter.formatShortFileSize(this, e.size) + ")");
    runOnUiThread(() -> {
      items = l;
      form.setVisibility(View.GONE);
      pass.setText("");
      list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
      StringBuilder s = new StringBuilder("/");
      path.descendingIterator().forEachRemaining(e -> s.append(e.name).append('/'));
      status.setText(s);
    });
  }

  private void tap(Vc.Entry e) {
    if (busy) return;
    if (e.dir) { path.push(e); run("Betöltés…", this::show); return; }
    run("Megnyitás…", () -> {
      Uri u = Share.add(vc.open(e), e.name);
      runOnUiThread(() -> view(u, e.name));
    });
  }

  private void view(Uri u, String name) {
    try {
      startForegroundService(new Intent(this, Keep.class));
      startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, Share.mime(name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
      status.setText("Megnyitva: " + name);
    } catch (ActivityNotFoundException x) { status.setText("Nincs alkalmazás ehhez a fájltípushoz"); }
    catch (IllegalStateException x) { status.setText("Koppints újra a fájlra"); }
  }

  private void close() {
    Share.clear();
    stopService(new Intent(this, Keep.class));
  }

  @Override protected void onDestroy() {
    if (isFinishing()) close();
    super.onDestroy();
  }

  private void save(Vc.Entry e) {
    export = e;
    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, e.name), 3);
  }

  private void back() {
    if (busy) return;
    if (vc != null && !path.isEmpty()) { path.pop(); run("Betöltés…", this::show); }
    else if (vc != null) { close(); recreate(); }
    else finish();
  }
}
