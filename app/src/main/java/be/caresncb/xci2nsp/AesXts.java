package be.caresncb.xci2nsp;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** AES-128-XTS avec le tweak "Nintendo" (numéro de secteur en big-endian). */
final class AesXts {
    private final Cipher enc1, dec1, enc2;

    AesXts(byte[] key32) throws Exception {
        if (key32.length != 32) throw new IllegalArgumentException("header_key doit faire 32 octets");
        byte[] k1 = new byte[16], k2 = new byte[16];
        System.arraycopy(key32, 0, k1, 0, 16);
        System.arraycopy(key32, 16, k2, 0, 16);
        enc1 = Cipher.getInstance("AES/ECB/NoPadding");
        enc1.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k1, "AES"));
        dec1 = Cipher.getInstance("AES/ECB/NoPadding");
        dec1.init(Cipher.DECRYPT_MODE, new SecretKeySpec(k1, "AES"));
        enc2 = Cipher.getInstance("AES/ECB/NoPadding");
        enc2.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k2, "AES"));
    }

    void decrypt(byte[] d, int off, int len, long firstSector, int sectorSize) throws Exception {
        process(d, off, len, firstSector, sectorSize, false);
    }

    void encrypt(byte[] d, int off, int len, long firstSector, int sectorSize) throws Exception {
        process(d, off, len, firstSector, sectorSize, true);
    }

    private void process(byte[] d, int off, int len, long sector, int sectorSize, boolean encrypt) throws Exception {
        if (len % sectorSize != 0) throw new IllegalArgumentException("longueur non alignée");
        byte[] blk = new byte[16];
        for (int s = 0; s < len / sectorSize; s++, sector++) {
            byte[] tw = new byte[16];
            long v = sector;
            for (int i = 15; i >= 8; i--) { tw[i] = (byte) v; v >>>= 8; }
            byte[] t = enc2.doFinal(tw);
            int base = off + s * sectorSize;
            for (int b = 0; b < sectorSize; b += 16) {
                for (int i = 0; i < 16; i++) blk[i] = (byte) (d[base + b + i] ^ t[i]);
                byte[] r = encrypt ? enc1.doFinal(blk) : dec1.doFinal(blk);
                for (int i = 0; i < 16; i++) d[base + b + i] = (byte) (r[i] ^ t[i]);
                // multiplication par alpha dans GF(2^128), little-endian
                int carry = (t[15] >> 7) & 1;
                for (int i = 15; i > 0; i--) t[i] = (byte) ((t[i] << 1) | ((t[i - 1] & 0xff) >>> 7));
                t[0] = (byte) (t[0] << 1);
                if (carry != 0) t[0] ^= (byte) 0x87;
            }
        }
    }
}
