package hu.vcb;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.*;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** A kötet fájljai más alkalmazásoknak, kimásolás nélkül, tekerhetően. */
public class Share extends ContentProvider {
  private static final Map<String, Vc.Data> files = new ConcurrentHashMap<>();

  static Uri add(Vc.Data d, String name) {
    String id = UUID.randomUUID().toString();
    files.put(id, d);
    return new Uri.Builder().scheme("content").authority("hu.vcb.files").appendPath(id).appendPath(name).build();
  }

  static void clear() { files.clear(); }

  static String mime(String name) {
    String t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
    return t != null ? t : "*/*";
  }

  private Vc.Data data(Uri u) throws FileNotFoundException {
    Vc.Data d = files.get(u.getPathSegments().get(0));
    if (d == null) throw new FileNotFoundException();
    return d;
  }

  @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) throw new FileNotFoundException("Csak olvasható");
    Vc.Data d = data(u);
    HandlerThread t = new HandlerThread("read");
    t.start();
    try {
      return getContext().getSystemService(StorageManager.class).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
        final byte[] buf = new byte[1 << 20];
        long start;
        int n;
        @Override public long onGetSize() { return d.size; }
        @Override public int onRead(long off, int size, byte[] out) throws ErrnoException {
          try {
            int done = 0;
            while (done < size && off + done < d.size) {
              long p = off + done;
              if (p < start || p >= start + n) {
                n = 0;
                start = p;
                n = d.read(p, buf, 0, buf.length);
              }
              int k = (int) Math.min(size - done, start + n - p);
              System.arraycopy(buf, (int) (p - start), out, done, k);
              done += k;
            }
            return done;
          } catch (Exception e) { throw new ErrnoException("onRead", OsConstants.EIO); }
        }
        @Override public void onRelease() { t.quitSafely(); }
      }, new Handler(t.getLooper()));
    } catch (IOException e) { t.quitSafely(); throw new FileNotFoundException(e.getMessage()); }
  }

  @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
    if (p == null) p = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
    MatrixCursor c = new MatrixCursor(p);
    try {
      Vc.Data d = data(u);
      Object[] row = new Object[p.length];
      for (int i = 0; i < p.length; i++) {
        if (OpenableColumns.DISPLAY_NAME.equals(p[i])) row[i] = u.getLastPathSegment();
        if (OpenableColumns.SIZE.equals(p[i])) row[i] = d.size;
      }
      c.addRow(row);
    } catch (FileNotFoundException e) { /* üres eredmény */ }
    return c;
  }

  @Override public boolean onCreate() { return true; }
  @Override public String getType(Uri u) { return mime(u.getLastPathSegment()); }
  @Override public Uri insert(Uri u, ContentValues v) { return null; }
  @Override public int delete(Uri u, String s, String[] a) { return 0; }
  @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
