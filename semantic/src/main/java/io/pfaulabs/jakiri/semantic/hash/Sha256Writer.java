package io.pfaulabs.jakiri.semantic.hash;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.jspecify.annotations.Nullable;

/**
 * Allocation-light length-prefixed SHA-256 stream writer shared by unit cache hashing
 * and {@link AbiHasher}.
 */
public final class Sha256Writer {
    private final MessageDigest md;
    private final byte[] tmp = new byte[8];

    public Sha256Writer() {
        this.md = newSha256();
    }

    public static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public void writeByte(byte b) {
        md.update(b);
    }

    public void writeBoolean(boolean v) {
        md.update((byte) (v ? 1 : 0));
    }

    public void writeInt(int v) {
        tmp[0] = (byte) (v >>> 24);
        tmp[1] = (byte) (v >>> 16);
        tmp[2] = (byte) (v >>> 8);
        tmp[3] = (byte) v;
        md.update(tmp, 0, 4);
    }

    public void writeNullableInt(@Nullable Integer v) {
        if (v == null) {
            writeByte((byte) 0);
        } else {
            writeByte((byte) 1);
            writeInt(v);
        }
    }

    public void writeLong(long v) {
        tmp[0] = (byte) (v >>> 56);
        tmp[1] = (byte) (v >>> 48);
        tmp[2] = (byte) (v >>> 40);
        tmp[3] = (byte) (v >>> 32);
        tmp[4] = (byte) (v >>> 24);
        tmp[5] = (byte) (v >>> 16);
        tmp[6] = (byte) (v >>> 8);
        tmp[7] = (byte) v;
        md.update(tmp, 0, 8);
    }

    public void writeString(String s) {
        var bytes = s.getBytes(StandardCharsets.UTF_8);
        writeInt(bytes.length);
        md.update(bytes);
    }

    public void writeNullableString(@Nullable String s) {
        if (s == null) {
            writeInt(-1);
            return;
        }
        writeString(s);
    }

    void writeRaw(byte[] bytes) {
        md.update(bytes);
    }

    void writeRaw(byte[] bytes, int offset, int length) {
        md.update(bytes, offset, length);
    }

    public String hexDigest() {
        return HexFormat.of().formatHex(md.digest());
    }
}
