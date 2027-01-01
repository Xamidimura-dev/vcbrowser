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
  private boolean busy, desc;
  private int sortKey;
  private LinearLayout header;
  private static final String[] SORTS = {"Név", "Dátum", "Méret", "Típus"};

  @Override protected void onCreate(Bundle s) {
    super.onCreate(s);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setTitle("VC böngésző 0.3");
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
    header = new LinearLayout(this);
    header.setVisibility(View.GONE);
    for (int k = 0; k < SORTS.length; k++) {
      int key = k;
      Button b = new Button(this);
      b.setOnClickListener(x -> { desc = sortKey == key && !desc; sortKey = key; render(); });
      header.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }
    root.addView(header);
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
    runOnUiThread(() -> {
      items = l;
      form.setVisibility(View.GONE);
      header.setVisibility(View.VISIBLE);
      pass.setText("");
      StringBuilder p = new StringBuilder("/");
      path.descendingIterator().forEachRemaining(e -> p.append(e.name).append('/'));
      status.setText(p);
      render();
    });
  }

  private static String ext(String n) {
    int i = n.lastIndexOf('.');
    return i < 0 ? "" : n.substring(i + 1).toLowerCase(Locale.ROOT);
  }

  /** Névsor úgy, hogy a 2 a 10 elé kerüljön. */
  private static int natural(String a, String b) {
    int i = 0, j = 0;
    while (i < a.length() && j < b.length()) {
      char x = a.charAt(i), y = b.charAt(j);
      if (Character.isDigit(x) && Character.isDigit(y)) {
        int s = i, t = j;
        while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
        while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
        int c = new java.math.BigInteger(a.substring(s, i)).compareTo(new java.math.BigInteger(b.substring(t, j)));
        if (c != 0) return c;
      } else {
        int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
        if (c != 0) return c;
        i++;
        j++;
      }
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }

  private void render() {
    Comparator<Vc.Entry> c = (a, b) -> natural(a.name, b.name);
    if (sortKey == 1) c = Comparator.<Vc.Entry>comparingLong(x -> x.time).thenComparing(c);
    if (sortKey == 2) c = Comparator.<Vc.Entry>comparingLong(x -> x.size).thenComparing(c);
    if (sortKey == 3) c = Comparator.<Vc.Entry, String>comparing(x -> ext(x.name)).thenComparing(c);
    if (desc) c = c.reversed();
    items.sort(Comparator.<Vc.Entry, Boolean>comparing(x -> !x.dir).thenComparing(c));
    java.text.SimpleDateFormat date = new java.text.SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.ROOT);
    List<String> names = new ArrayList<>();
    for (Vc.Entry e : items)
      names.add((e.dir ? "📁 " : "") + e.name + "\n" + date.format(new Date(e.time))
          + (e.dir ? "" : "  ·  " + android.text.format.Formatter.formatShortFileSize(this, e.size)));
    list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
    for (int k = 0; k < SORTS.length; k++)
      ((Button) header.getChildAt(k)).setText(SORTS[k] + (k == sortKey ? (desc ? " ▼" : " ▲") : ""));
  }

  private void tap(Vc.Entry e) {
    if (busy) return;
    if (e.dir) { path.push(e); run("Betöltés…", this::show); return; }
    if (Player.isVideo(e.name)) {
      List<Vc.Entry> l = new ArrayList<>(items);
      l.removeIf(x -> x.dir || !Player.isVideo(x.name));
      Player.vc = vc;
      Player.videos = l;
      Player.index = l.indexOf(e);
      startActivity(new Intent(this, Player.class));
      return;
    }
    if (Viewer.isImage(e.name)) {
      List<Vc.Entry> l = new ArrayList<>(items);
      l.removeIf(x -> x.dir || !Viewer.isImage(x.name));
      Viewer.vc = vc;
      Viewer.images = l;
      startActivity(new Intent(this, Viewer.class).putExtra("i", l.indexOf(e)));
      return;
    }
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
    Player.videos = null;
    Player.vc = null;
    Viewer.images = null;
    Viewer.vc = null;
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
