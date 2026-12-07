package be.caresncb.xci2nsp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Convertit un dump XCI personnel en NSP : extrait la partition "secure"
 * et la ré-emballe en PFS0. Si header_key est fourni, le type de
 * distribution des NCA est passé de "gamecard" à "download" (comme 4NXCI/SAK).
 * Aucune clé n'est incluse : elles viennent du prod.keys de l'utilisateur.
 */
public final class XciConverter {

    public interface Listener {
        void onProgress(long done, long total);
        void onLog(String msg);
    }

    static final class Entry {
        final String name; final long offset; final long size;
        Entry(String n, long o, long s) { name = n; offset = o; size = s; }
    }

    private static final int BUF = 1 << 20;

    /** Lit "header_key" depuis un prod.keys. Renvoie null si absente. */
    public static byte[] readHeaderKey(Reader r) throws IOException {
        BufferedReader br = new BufferedReader(r);
        String line;
        while ((line = br.readLine()) != null) {
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            if (line.substring(0, eq).trim().equalsIgnoreCase("header_key")) {
                String hex = line.substring(eq + 1).trim();
                if (hex.length() != 64) throw new IOException("header_key invalide dans prod.keys");
                byte[] k = new byte[32];
                for (int i = 0; i < 32; i++) k[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
                return k;
            }
        }
        return null;
    }

    private static void readFully(FileChannel ch, ByteBuffer bb, long pos) throws IOException {
        while (bb.hasRemaining()) {
            int n = ch.read(bb, pos);
            if (n < 0) throw new IOException("Fin de fichier inattendue (XCI tronqué ?)");
            pos += n;
        }
        bb.flip();
    }

    private static void writeFully(FileChannel ch, ByteBuffer bb) throws IOException {
        while (bb.hasRemaining()) ch.write(bb);
    }

    static List<Entry> readHfs0(FileChannel ch, long base) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        readFully(ch, h, base);
        if (h.getInt(0) != 0x30534648) throw new IOException("Partition HFS0 introuvable");
        int n = h.getInt(4), strSize = h.getInt(8);
        if (n < 0 || n > 10000 || strSize < 0 || strSize > (1 << 20)) throw new IOException("En-tête HFS0 incohérent");
        ByteBuffer t = ByteBuffer.allocate(n * 0x40 + strSize).order(ByteOrder.LITTLE_ENDIAN);
        readFully(ch, t, base + 16);
        long dataStart = base + 16 + (long) n * 0x40 + strSize;
        List<Entry> list = new ArrayList<>();
        int strBase = n * 0x40;
        for (int i = 0; i < n; i++) {
            long off = t.getLong(i * 0x40), size = t.getLong(i * 0x40 + 8);
            int nameOff = t.getInt(i * 0x40 + 16);
            int p = strBase + nameOff, e = p;
            while (e < t.limit() && t.get(e) != 0) e++;
            byte[] nb = new byte[e - p];
            for (int j = 0; j < nb.length; j++) nb[j] = t.get(p + j);
            list.add(new Entry(new String(nb, StandardCharsets.UTF_8), dataStart + off, size));
        }
        return list;
    }

    public static void convert(FileChannel in, FileChannel out, byte[] headerKey, Listener l) throws Exception {
        ByteBuffer hdr = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN);
        readFully(in, hdr, 0);
        if (hdr.getInt(0x100) != 0x44414548) throw new IOException("Ce fichier n'est pas un XCI valide (magic HEAD absent)");
        long rootOff = hdr.getLong(0x130);

        Entry secure = null;
        for (Entry e : readHfs0(in, rootOff)) if (e.name.equals("secure")) secure = e;
        if (secure == null) throw new IOException("Partition secure introuvable");

        List<Entry> files = readHfs0(in, secure.offset);
        l.onLog(files.size() + " fichier(s) dans la partition secure");

        // Construction de l'en-tête PFS0
        ByteBuffer names = ByteBuffer.allocate(64 * 1024);
        int[] nameOffs = new int[files.size()];
        for (int i = 0; i < files.size(); i++) {
            nameOffs[i] = names.position();
            names.put(files.get(i).name.getBytes(StandardCharsets.UTF_8)).put((byte) 0);
        }
        int strSize = names.position();
        int headerSize = 16 + files.size() * 0x18 + strSize;
        int padded = (headerSize + 0x1F) & ~0x1F;
        if (padded == headerSize) padded += 0x20;
        strSize += padded - headerSize;

        ByteBuffer ph = ByteBuffer.allocate(padded).order(ByteOrder.LITTLE_ENDIAN);
        ph.putInt(0x30534650).putInt(files.size()).putInt(strSize).putInt(0);
        long off = 0, total = 0;
        for (int i = 0; i < files.size(); i++) {
            Entry e = files.get(i);
            ph.putLong(off).putLong(e.size).putInt(nameOffs[i]).putInt(0);
            off += e.size; total += e.size;
        }
        names.flip();
        ph.put(names);
        ph.position(0);
        out.position(0);
        out.truncate(0);
        writeFully(out, ph);

        AesXts xts = headerKey != null ? new AesXts(headerKey) : null;
        if (xts == null) l.onLog("Pas de header_key : NCA copiées telles quelles");

        long done = 0;
        ByteBuffer buf = ByteBuffer.allocateDirect(BUF);
        for (Entry e : files) {
            l.onLog("→ " + e.name + " (" + (e.size / (1024 * 1024)) + " Mo)");
            long pos = e.offset, left = e.size;

            if (xts != null && e.name.endsWith(".nca") && e.size >= 0x400) {
                byte[] h = new byte[0x400];
                ByteBuffer hb = ByteBuffer.wrap(h);
                readFully(in, hb, pos);
                xts.decrypt(h, 0, 0x400, 0, 0x200);
                String magic = new String(h, 0x200, 4, StandardCharsets.US_ASCII);
                if (magic.equals("NCA3")) {
                    if (h[0x204] == 1) {
                        h[0x204] = 0;
                        l.onLog("   type de distribution : gamecard → download");
                    }
                    xts.encrypt(h, 0, 0x400, 0, 0x200);
                } else {
                    // clé incorrecte ou NCA non-NCA3 : on recopie l'original sans toucher
                    l.onLog("   en-tête non reconnu (" + magic.trim() + "), copie brute — prod.keys correct ?");
                    readFully(in, ByteBuffer.wrap(h), pos);
                }
                writeFully(out, ByteBuffer.wrap(h));
                pos += 0x400; left -= 0x400; done += 0x400;
            }

            while (left > 0) {
                buf.clear();
                if (left < BUF) buf.limit((int) left);
                int n = in.read(buf, pos);
                if (n < 0) throw new IOException("Fin de fichier inattendue");
                buf.flip();
                writeFully(out, buf);
                pos += n; left -= n; done += n;
                l.onProgress(done, total);
            }
        }
        out.force(true);
        l.onLog("Terminé ✔");
    }
}
