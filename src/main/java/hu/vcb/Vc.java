package hu.vcb;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/** VeraCrypt (AES-XTS) + FAT16/FAT32/exFAT, csak olvasás. */
class Vc {
  interface Src { void read(long pos, byte[] b, int off, int len) throws Exception; }
  static class Entry { String name; boolean dir, contig; long size, valid, cluster, time; }

  private final Src src;
  private Ntfs ntfs;
  private Cipher dec, tw;
  private long dataOff, fatOff, heapOff, rootOff;
  private int csize, type, rootLen;
  private long rootCluster;
  private final Map<Long, byte[]> fatCache = new HashMap<>();

  private Vc(Src s) { src = s; }

  static byte[] keyfile(byte[] pass, List<InputStream> files) throws IOException {
    if (files.isEmpty()) return pass;
    byte[] pool = new byte[pass.length <= 64 ? 64 : 128];
    for (InputStream in : files) try (in) {
      int crc = -1, w = 0;
      for (byte x : in.readNBytes(1 << 20)) {
        crc ^= x & 255;
        for (int k = 0; k < 8; k++) crc = (crc >>> 1) ^ (0xEDB88320 & -(crc & 1));
        for (int s = 24; s >= 0; s -= 8) pool[w++] += (byte) (crc >>> s);
        w %= pool.length;
      }
    }
    for (int i = 0; i < pass.length; i++) pool[i] += pass[i];
    return pool;
  }

  private static byte[] pbkdf2(String alg, byte[] pass, byte[] salt, int it) throws Exception {
    Mac m = Mac.getInstance(alg);
    m.init(new SecretKeySpec(pass, alg));
    byte[] out = new byte[64];
    int n = m.getMacLength();
    for (int i = 1, p = 0; p < 64; i++, p += n) {
      m.update(salt);
      m.update(new byte[]{0, 0, 0, (byte) i});
      byte[] u = m.doFinal(), t = u.clone();
      for (int j = 1; j < it; j++) {
        m.update(u);
        m.doFinal(u, 0);
        for (int k = 0; k < n; k++) t[k] ^= u[k];
      }
      System.arraycopy(t, 0, out, p, n);
    }
    return out;
  }

  private void keys(byte[] k, int off) throws Exception {
    dec = Cipher.getInstance("AES/ECB/NoPadding");
    dec.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k, off, 32, "AES"));
    tw = Cipher.getInstance("AES/ECB/NoPadding");
    tw.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, off + 32, 32, "AES"));
  }

  private byte[] xts(byte[] data, long unit, int unitLen) throws Exception {
    int n = data.length / unitLen;
    ByteBuffer iv = ByteBuffer.allocate(n * 16).order(ByteOrder.LITTLE_ENDIAN);
    for (int s = 0; s < n; s++) iv.putLong(s * 16, unit + s);
    ByteBuffer e = ByteBuffer.wrap(tw.doFinal(iv.array())).order(ByteOrder.LITTLE_ENDIAN);
    ByteBuffer t = ByteBuffer.allocate(data.length).order(ByteOrder.LITTLE_ENDIAN);
    for (int s = 0; s < n; s++) {
      long lo = e.getLong(), hi = e.getLong();
      for (int b = 0; b < unitLen; b += 16) {
        t.putLong(lo).putLong(hi);
        long c = hi >>> 63;
        hi = (hi << 1) | (lo >>> 63);
        lo = (lo << 1) ^ (c * 0x87);
      }
    }
    byte[] m = t.array();
    for (int i = 0; i < m.length; i++) data[i] ^= m[i];
    byte[] out = dec.doFinal(data);
    for (int i = 0; i < m.length; i++) out[i] ^= m[i];
    return out;
  }

  static Vc open(Src s, byte[] pass, int pim) throws Exception {
    int it = pim > 0 ? 15000 + pim * 1000 : 500000;
    for (long at : new long[]{0, 65536}) {
      byte[] h = new byte[512];
      s.read(at, h, 0, 512);
      for (String alg : new String[]{"HmacSHA256", "HmacSHA512"}) {
        Vc v = new Vc(s);
        v.keys(pbkdf2(alg, pass, Arrays.copyOf(h, 64), it), 0);
        byte[] d = v.xts(Arrays.copyOfRange(h, 64, 512), 0, 448);
        ByteBuffer b = ByteBuffer.wrap(d);
        if (b.getInt(0) != 0x56455241 || crc(d, 0, 188) != b.getInt(188) || crc(d, 192, 256) != b.getInt(8)) continue;
        v.dataOff = b.getLong(44);
        v.keys(d, 192);
        v.mount();
        return v;
      }
    }
    throw new IOException("Hibás jelszó/PIM/kulcsfájl, vagy nem támogatott titkosítás");
  }

  private static int crc(byte[] d, int o, int n) {
    CRC32 c = new CRC32();
    c.update(d, o, n);
    return (int) c.getValue();
  }

  synchronized byte[] read(long pos, int len) throws Exception {
    long a = dataOff + pos, start = a & ~511L;
    byte[] c = new byte[(int) (((a + len + 511) & ~511L) - start)];
    src.read(start, c, 0, c.length);
    int skip = (int) (a - start);
    return Arrays.copyOfRange(xts(c, start / 512, 512), skip, skip + len);
  }

  private void mount() throws Exception {
    ByteBuffer b = ByteBuffer.wrap(read(0, 512)).order(ByteOrder.LITTLE_ENDIAN);
    String id = new String(b.array(), 3, 8, StandardCharsets.US_ASCII);
    if (id.startsWith("NTFS")) { ntfs = new Ntfs(this, b); return; }
    if (id.equals("EXFAT   ")) {
      int bps = 1 << b.get(108);
      type = 64;
      csize = bps << b.get(109);
      fatOff = (b.getInt(80) & 0xffffffffL) * bps;
      heapOff = (b.getInt(88) & 0xffffffffL) * bps;
      rootCluster = b.getInt(96);
      return;
    }
    int bps = b.getShort(11) & 0xffff, spc = b.get(13) & 255, rsv = b.getShort(14) & 0xffff;
    int ents = b.getShort(17) & 0xffff, spf = b.getShort(22) & 0xffff;
    if (bps < 512 || spc == 0) throw new IOException("Ismeretlen fájlrendszer");
    if (spf == 0) spf = b.getInt(36);
    long total = b.getShort(19) & 0xffff;
    if (total == 0) total = b.getInt(32) & 0xffffffffL;
    csize = bps * spc;
    fatOff = (long) rsv * bps;
    rootOff = (rsv + (long) b.get(16) * spf) * bps;
    rootLen = ents * 32;
    heapOff = rootOff + (long) (rootLen + bps - 1) / bps * bps;
    type = ents == 0 ? 32 : 16;
    if (type == 32) rootCluster = b.getInt(44);
    else if ((total - heapOff / bps) / spc < 4085) throw new IOException("FAT12 nem támogatott");
  }

  private long next(long c) throws Exception {
    int w = type == 16 ? 2 : 4;
    long at = c * w, page = at / 4096;
    byte[] p = fatCache.get(page);
    if (p == null) fatCache.put(page, p = read(fatOff + page * 4096, 4096));
    ByteBuffer b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
    int i = (int) (at % 4096);
    long v = w == 2 ? b.getShort(i) & 0xffff : b.getInt(i) & (type == 32 ? 0x0fffffffL : 0xffffffffL);
    long end = type == 16 ? 0xfff7 : type == 32 ? 0x0ffffff7L : 0xfffffff7L;
    return v >= end || v < 2 ? 0 : v;
  }

  private long at(long c) { return heapOff + (c - 2) * csize; }

  /** Egy fájl tartalma, tetszőleges pozícióról olvasható. */
  static class Data {
    private final Vc v;
    long size, valid;
    byte[] resident;
    final TreeMap<Long, long[]> ext = new TreeMap<>(); // fájloffset -> {pozíció vagy -1, hossz}

    Data(Vc v) { this.v = v; }

    void add(long disk, long len) {
      Map.Entry<Long, long[]> l = ext.lastEntry();
      if (l != null && l.getValue()[0] + l.getValue()[1] == disk) l.getValue()[1] += len;
      else ext.put(l == null ? 0 : l.getKey() + l.getValue()[1], new long[]{disk, len});
    }

    int read(long pos, byte[] out, int off, int len) throws Exception {
      len = (int) Math.max(0, Math.min(len, size - pos));
      if (resident != null) {
        if (len > 0) System.arraycopy(resident, (int) pos, out, off, len);
        return len;
      }
      for (int done = 0, n; done < len; done += n) {
        long p = pos + done;
        Map.Entry<Long, long[]> x = ext.floorEntry(p);
        long in = x == null ? 0 : p - x.getKey();
        n = len - done;
        if (p < valid) {
          if (x == null || in >= x.getValue()[1]) throw new IOException("Hiányzó fájlrész");
          n = (int) Math.min(n, Math.min(x.getValue()[1] - in, valid - p));
        }
        if (p >= valid || x.getValue()[0] < 0) Arrays.fill(out, off + done, off + done + n, (byte) 0);
        else System.arraycopy(v.read(x.getValue()[0] + in, n), 0, out, off + done, n);
      }
      return len;
    }

    byte[] bytes() throws Exception {
      if (size > 64 << 20) throw new IOException("Túl nagy könyvtáradat");
      byte[] d = new byte[(int) size];
      read(0, d, 0, d.length);
      return d;
    }
  }

  synchronized Data open(Entry e) throws Exception {
    if (ntfs != null) return ntfs.open(e);
    Data f = new Data(this);
    long left = e.size < 0 ? Long.MAX_VALUE : e.size, c = e.cluster, off = 0;
    while (off < left && c >= 2) {
      f.add(at(c), csize);
      off += csize;
      c = e.contig ? c + 1 : next(c);
      if (e.size < 0 && off > 64 << 20) throw new IOException("Sérült könyvtár");
    }
    f.size = e.size < 0 ? off : e.size;
    f.valid = type == 64 && e.size >= 0 ? e.valid : f.size;
    return f;
  }

  void copy(Entry e, OutputStream out) throws Exception {
    Data f = open(e);
    byte[] b = new byte[1 << 18];
    for (long p = 0; p < f.size; ) {
      int n = f.read(p, b, 0, b.length);
      out.write(b, 0, n);
      p += n;
    }
  }

  private static long dos(int v) {
    return new GregorianCalendar(1980 + (v >>> 25), ((v >>> 21) & 15) - 1, (v >>> 16) & 31, (v >>> 11) & 31, (v >>> 5) & 63, (v & 31) * 2).getTimeInMillis();
  }

  private static List<Entry> sorted(List<Entry> r) {
    r.sort((x, y) -> x.dir != y.dir ? (x.dir ? -1 : 1) : x.name.compareToIgnoreCase(y.name));
    return r;
  }

  List<Entry> list(Entry dir) throws Exception {
    if (ntfs != null) return sorted(ntfs.list(dir));
    byte[] d;
    if (dir == null && type == 16) d = read(rootOff, rootLen);
    else {
      Entry e = new Entry();
      e.cluster = dir == null ? rootCluster : dir.cluster;
      e.size = -1;
      if (dir != null && dir.contig) { e.contig = true; e.size = e.valid = dir.size; }
      ByteArrayOutputStream o = new ByteArrayOutputStream();
      copy(e, o);
      d = o.toByteArray();
    }
    ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
    List<Entry> r = new ArrayList<>();
    String lfn = "";
    for (int i = 0; i + 32 <= d.length && d[i] != 0; i += 32) {
      Entry e = new Entry();
      if (type == 64) {
        if ((d[i] & 255) != 0x85 || i + 64 > d.length) continue;
        int count = d[i + 1] & 255, len = d[i + 35] & 255;
        e.dir = (d[i + 4] & 16) != 0;
        e.time = dos(b.getInt(i + 12));
        e.contig = (d[i + 33] & 2) != 0;
        e.valid = b.getLong(i + 40);
        e.cluster = b.getInt(i + 52) & 0xffffffffL;
        e.size = b.getLong(i + 56);
        StringBuilder n = new StringBuilder();
        for (int k = 2; k <= count && i + k * 32 + 32 <= d.length; k++)
          n.append(new String(d, i + k * 32 + 2, 30, StandardCharsets.UTF_16LE));
        e.name = n.substring(0, Math.min(len, n.length()));
        i += count * 32;
      } else {
        if ((d[i] & 255) == 0xE5) { lfn = ""; continue; }
        if (d[i + 11] == 15) {
          StringBuilder p = new StringBuilder();
          for (int k : new int[]{1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30}) {
            char ch = b.getChar(i + k);
            if (ch == 0) break;
            p.append(ch);
          }
          lfn = p + lfn;
          continue;
        }
        String base = new String(d, i, 8, StandardCharsets.ISO_8859_1).trim();
        String ext = new String(d, i + 8, 3, StandardCharsets.ISO_8859_1).trim();
        e.name = !lfn.isEmpty() ? lfn : ext.isEmpty() ? base : base + "." + ext;
        lfn = "";
        if ((d[i + 11] & 8) != 0 || e.name.equals(".") || e.name.equals("..")) continue;
        e.dir = (d[i + 11] & 16) != 0;
        e.cluster = b.getShort(i + 26) & 0xffff;
        if (type == 32) e.cluster |= (long) (b.getShort(i + 20) & 0xffff) << 16;
        e.size = b.getInt(i + 28) & 0xffffffffL;
        e.time = dos(b.getInt(i + 22));
      }
      r.add(e);
    }
    return sorted(r);
  }
}
