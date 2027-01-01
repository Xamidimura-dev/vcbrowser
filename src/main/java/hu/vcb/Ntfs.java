package hu.vcb;

import java.io.IOException;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** NTFS, csak olvasás. */
class Ntfs {
  private final Vc v;
  private final int csize, rsize;
  private Vc.Data mft;

  Ntfs(Vc v, ByteBuffer boot) throws Exception {
    this.v = v;
    int bps = boot.getShort(11) & 0xffff, spc = boot.get(13) & 255;
    csize = bps * (spc > 128 ? 1 << (256 - spc) : spc);
    int r = boot.get(64);
    rsize = r < 0 ? 1 << -r : r * csize;
    mft = new Vc.Data(v);
    mft.add(boot.getLong(48) * csize, rsize);
    mft.size = mft.valid = rsize;
    mft = data(0, 0x80, "");
  }

  private static ByteBuffer wrap(byte[] d) { return ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); }

  private static String str(ByteBuffer b, int off, int chars) {
    return new String(b.array(), off, chars * 2, StandardCharsets.UTF_16LE);
  }

  private static ByteBuffer fix(byte[] d, int magic) throws IOException {
    ByteBuffer b = wrap(d);
    if (b.getInt(0) != magic) throw new IOException("Sérült NTFS rekord");
    int u = b.getShort(4) & 0xffff, c = b.getShort(6) & 0xffff;
    for (int i = 1; i < c && i * 512 <= d.length; i++) b.putShort(i * 512 - 2, b.getShort(u + 2 * i));
    return b;
  }

  private ByteBuffer record(long n) throws Exception {
    byte[] d = new byte[rsize];
    mft.read(n * rsize, d, 0, rsize);
    return fix(d, 0x454C4946);
  }

  private static List<Integer> attrs(ByteBuffer b, int type, String name) {
    List<Integer> r = new ArrayList<>();
    for (int o = b.getShort(20) & 0xffff; o + 24 <= b.capacity() && b.getInt(o) != -1; ) {
      int len = b.getInt(o + 4);
      if (len <= 0) break;
      if (b.getInt(o) == type && str(b, o + (b.getShort(o + 10) & 0xffff), b.get(o + 9) & 255).equals(name)) r.add(o);
      o += len;
    }
    return r;
  }

  private void load(Vc.Data f, ByteBuffer b, int o) throws IOException {
    if (b.getInt(o) == 0x80 && (b.getShort(o + 12) & 0x40ff) != 0)
      throw new IOException("Tömörített vagy titkosított NTFS fájl nem támogatott");
    if (b.get(o + 8) == 0) {
      int len = b.getInt(o + 16), at = o + (b.getShort(o + 20) & 0xffff);
      f.resident = Arrays.copyOfRange(b.array(), at, at + len);
      f.size = f.valid = len;
      return;
    }
    long vcn = b.getLong(o + 16), lcn = 0, pos = vcn * csize;
    if (vcn == 0) { f.size = b.getLong(o + 48); f.valid = b.getLong(o + 56); }
    for (int i = o + (b.getShort(o + 32) & 0xffff); b.get(i) != 0; ) {
      int h = b.get(i++) & 255, ln = h & 15, on = h >> 4;
      long len = 0, d = 0;
      for (int k = 0; k < ln; k++) len |= (long) (b.get(i++) & 255) << (8 * k);
      for (int k = 0; k < on; k++) d |= (long) (b.get(i++) & 255) << (8 * k);
      if (on > 0) lcn += d << (64 - 8 * on) >> (64 - 8 * on);
      f.ext.put(pos, new long[]{on == 0 ? -1 : lcn * csize, len * csize});
      pos += len * csize;
    }
  }

  private boolean add(Vc.Data f, ByteBuffer b, int type, String name) throws Exception {
    List<Integer> l = attrs(b, type, name);
    for (int o : l) load(f, b, o);
    return !l.isEmpty();
  }

  /** Egy attribútum, az attribútumlistában hivatkozott rekordokkal együtt. */
  private Vc.Data data(long rec, int type, String name) throws Exception {
    Vc.Data f = new Vc.Data(v);
    ByteBuffer base = record(rec);
    boolean found = add(f, base, type, name);
    if (rec == 0) mft = f;
    for (int o : attrs(base, 0x20, "")) {
      Vc.Data list = new Vc.Data(v);
      load(list, base, o);
      ByteBuffer e = wrap(list.bytes());
      Set<Long> seen = new HashSet<>();
      seen.add(rec);
      for (int i = 0; i + 24 <= e.capacity(); ) {
        int len = e.getShort(i + 4) & 0xffff;
        if (len == 0) break;
        long other = e.getLong(i + 16) & 0xffffffffffffL;
        if (e.getInt(i) == type && seen.add(other)) found |= add(f, record(other), type, name);
        i += len;
      }
    }
    return found ? f : null;
  }

  Vc.Data open(Vc.Entry e) throws Exception {
    Vc.Data f = data(e.cluster, 0x80, "");
    if (f == null) throw new IOException("A fájlnak nincs adata");
    return f;
  }

  List<Vc.Entry> list(Vc.Entry dir) throws Exception {
    long rec = dir == null ? 5 : dir.cluster;
    ByteBuffer root = wrap(data(rec, 0x90, "$I30").bytes());
    List<Vc.Entry> r = new ArrayList<>();
    walk(root, 16, data(rec, 0xA0, "$I30"), root.getInt(8), r, 0);
    return r;
  }

  private void walk(ByteBuffer b, int node, Vc.Data alloc, int isize, List<Vc.Entry> r, int depth) throws Exception {
    if (depth > 32) throw new IOException("Sérült könyvtár");
    for (int i = node + b.getInt(node); i + 16 <= b.capacity(); ) {
      int len = b.getShort(i + 8) & 0xffff, flags = b.get(i + 12);
      if (len < 16) break;
      if ((flags & 1) != 0) {
        byte[] d = new byte[isize];
        alloc.read(b.getLong(i + len - 8) * (isize >= csize ? csize : 512), d, 0, isize);
        walk(fix(d, 0x58444E49), 24, alloc, isize, r, depth + 1);
      }
      if ((flags & 2) != 0) break;
      long n = b.getLong(i) & 0xffffffffffffL;
      int k = i + 16;
      if (n >= 16 && b.get(k + 65) != 2) {
        Vc.Entry e = new Vc.Entry();
        e.cluster = n;
        e.size = b.getLong(k + 48);
        e.time = b.getLong(k + 16) / 10000 - 11644473600000L;
        e.dir = (b.getInt(k + 56) & 0x10000000) != 0;
        e.name = str(b, k + 66, b.get(k + 64) & 255);
        r.add(e);
      }
      i += len;
    }
  }
}
