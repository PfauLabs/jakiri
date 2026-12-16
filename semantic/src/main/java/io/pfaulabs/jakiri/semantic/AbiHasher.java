package io.pfaulabs.jakiri.semantic;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Zero-dependency JVM {@code .class} compile-ABI hasher.
 *
 * <p>Canonicalizes classfiles by resolving constant-pool indices and stripping implementation-only
 * attributes ({@code Code}, debug tables, {@code BootstrapMethods}, {@code SourceFile},
 * {@code SourceDebugExtension}) as well as {@code private synthetic} implementation members so
 * method-body edits keep an identical ABI hash while any compile-visible surface change
 * (signatures, annotations, {@code ConstantValue}, modifiers, generics, records, sealed types,
 * JPMS descriptors, etc.) produces a different SHA-256 digest.
 *
 * <p>If any classfile uses an unknown future format or fails parsing, safely falls back to hashing
 * its raw bytes so analysis never fails.
 */
final class AbiHasher {
    private static final int CLASSFILE_MAGIC = 0xCAFEBABE;
    private static final int ACC_PRIVATE = 0x0002;
    private static final int ACC_SYNTHETIC = 0x1000;

    private static final Set<String> STRIPPED_ATTRIBUTES = Set.of(
            "Code",
            "LineNumberTable",
            "LocalVariableTable",
            "LocalVariableTypeTable",
            "StackMapTable",
            "SourceDebugExtension",
            "SourceFile",
            "BootstrapMethods"
    );

    private AbiHasher() {}

    static String hash(Map<String, byte[]> bytecode) {
        MessageDigest md = sha256();
        if (bytecode != null && !bytecode.isEmpty()) {
            Map<String, byte[]> sorted = bytecode instanceof TreeMap<String, byte[]> tm
                    ? tm
                    : new TreeMap<>(bytecode);
            var out = new DigestSink(md);
            for (var entry : sorted.entrySet()) {
                out.writeString(entry.getKey());
                byte[] classBytes = entry.getValue();
                try {
                    hashCanonicalClass(classBytes, out);
                } catch (AbiParseException ex) {
                    out.writeByte((byte) 'R');
                    out.writeInt(classBytes.length);
                    out.writeRaw(classBytes);
                }
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void hashCanonicalClass(byte[] bytes, DigestSink out) throws AbiParseException {
        var r = new ByteReader(bytes);
        if (r.s4() != CLASSFILE_MAGIC) {
            throw new AbiParseException("Invalid classfile magic");
        }
        int minor = r.u2();
        int major = r.u2();
        ConstantPool cp = ConstantPool.parse(r);

        int accessFlags = r.u2();
        int thisClass = r.u2();
        int superClass = r.u2();

        int ifaceCount = r.u2();
        int[] interfaces = new int[ifaceCount];
        for (int i = 0; i < ifaceCount; i++) {
            interfaces[i] = r.u2();
        }

        // Write header into an isolated canonical stream only after validating up to interfaces,
        // or write directly into a per-class buffer so a partial parse failure never pollutes `out`.
        var classBuf = new ByteSink();
        classBuf.writeByte((byte) 'A');
        classBuf.writeShort(minor);
        classBuf.writeShort(major);
        classBuf.writeShort(accessFlags);
        classBuf.writeBytes(cp.className(thisClass));
        classBuf.writeBytes(superClass == 0 ? null : cp.className(superClass));
        classBuf.writeInt(ifaceCount);
        for (int iface : interfaces) {
            classBuf.writeBytes(cp.className(iface));
        }

        // Fields
        int fieldsCount = r.u2();
        classBuf.writeByte((byte) 'F');
        for (int i = 0; i < fieldsCount; i++) {
            int fFlags = r.u2();
            int fName = r.u2();
            int fDesc = r.u2();
            int fAttrCount = r.u2();
            boolean skip = (fFlags & (ACC_PRIVATE | ACC_SYNTHETIC)) == (ACC_PRIVATE | ACC_SYNTHETIC);
            if (skip) {
                skipAttributes(r, fAttrCount);
            } else {
                classBuf.writeByte((byte) 1);
                classBuf.writeShort(fFlags);
                classBuf.writeBytes(cp.utf8(fName));
                classBuf.writeBytes(cp.utf8(fDesc));
                hashAttributes(r, fAttrCount, cp, classBuf);
            }
        }
        classBuf.writeByte((byte) 0);

        // Methods
        int methodsCount = r.u2();
        classBuf.writeByte((byte) 'M');
        for (int i = 0; i < methodsCount; i++) {
            int mFlags = r.u2();
            int mName = r.u2();
            int mDesc = r.u2();
            int mAttrCount = r.u2();
            boolean skip = (mFlags & (ACC_PRIVATE | ACC_SYNTHETIC)) == (ACC_PRIVATE | ACC_SYNTHETIC);
            if (skip) {
                skipAttributes(r, mAttrCount);
            } else {
                classBuf.writeByte((byte) 1);
                classBuf.writeShort(mFlags);
                classBuf.writeBytes(cp.utf8(mName));
                classBuf.writeBytes(cp.utf8(mDesc));
                hashAttributes(r, mAttrCount, cp, classBuf);
            }
        }
        classBuf.writeByte((byte) 0);

        // Class attributes
        int classAttrCount = r.u2();
        classBuf.writeByte((byte) 'C');
        hashAttributes(r, classAttrCount, cp, classBuf);

        out.writeRaw(classBuf.buf.toByteArray());
    }

    private static void skipAttributes(ByteReader r, int count) throws AbiParseException {
        for (int i = 0; i < count; i++) {
            r.u2(); // name index
            int len = r.s4();
            if (len < 0) {
                throw new AbiParseException("Negative attribute length");
            }
            r.skip(len);
        }
    }

    private static void hashAttributes(
            ByteReader r,
            int count,
            ConstantPool cp,
            ByteSink out
    ) throws AbiParseException {
        for (int i = 0; i < count; i++) {
            int nameIdx = r.u2();
            int len = r.s4();
            if (len < 0) {
                throw new AbiParseException("Negative attribute length");
            }
            String attrName = cp.utf8String(nameIdx);
            if (STRIPPED_ATTRIBUTES.contains(attrName)) {
                r.skip(len);
                continue;
            }
            int endPos = r.pos + len;
            if (endPos < r.pos || endPos > r.data.length) {
                throw new AbiParseException("Truncated attribute: " + attrName);
            }
            out.writeByte((byte) 1);
            out.writeBytes(cp.utf8(nameIdx));
            hashAttributeBody(attrName, r, len, cp, out);
            if (r.pos != endPos) {
                throw new AbiParseException("Attribute length mismatch for " + attrName);
            }
        }
        out.writeByte((byte) 0);
    }

    private static void hashAttributeBody(
            String attrName,
            ByteReader r,
            int len,
            ConstantPool cp,
            ByteSink out
    ) throws AbiParseException {
        switch (attrName) {
            case "ConstantValue" -> cp.writeConstantValue(r.u2(), out);
            case "Signature" -> out.writeBytes(cp.utf8(r.u2()));
            case "Deprecated", "Synthetic" -> {
                if (len != 0) {
                    throw new AbiParseException("Non-empty marker attribute: " + attrName);
                }
            }
            case "Exceptions" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    out.writeBytes(cp.className(r.u2()));
                }
            }
            case "EnclosingMethod" -> {
                out.writeBytes(cp.className(r.u2()));
                int methodIdx = r.u2();
                if (methodIdx == 0) {
                    out.writeByte((byte) 0);
                } else {
                    out.writeByte((byte) 1);
                    cp.writeNameAndType(methodIdx, out);
                }
            }
            case "InnerClasses" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    int inner = r.u2();
                    int outer = r.u2();
                    int innerName = r.u2();
                    int innerFlags = r.u2();
                    out.writeBytes(cp.className(inner));
                    out.writeBytes(outer == 0 ? null : cp.className(outer));
                    out.writeBytes(innerName == 0 ? null : cp.utf8(innerName));
                    out.writeShort(innerFlags);
                }
            }
            case "NestHost" -> out.writeBytes(cp.className(r.u2()));
            case "NestMembers", "PermittedSubclasses" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    out.writeBytes(cp.className(r.u2()));
                }
            }
            case "MethodParameters" -> {
                int n = r.u1();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    int paramName = r.u2();
                    int paramFlags = r.u2();
                    out.writeBytes(paramName == 0 ? null : cp.utf8(paramName));
                    out.writeShort(paramFlags);
                }
            }
            case "Record" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    out.writeBytes(cp.utf8(r.u2()));
                    out.writeBytes(cp.utf8(r.u2()));
                    int compAttrs = r.u2();
                    hashAttributes(r, compAttrs, cp, out);
                }
            }
            case "RuntimeVisibleAnnotations", "RuntimeInvisibleAnnotations" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    hashAnnotation(r, cp, out);
                }
            }
            case "RuntimeVisibleParameterAnnotations", "RuntimeInvisibleParameterAnnotations" -> {
                int params = r.u1();
                out.writeInt(params);
                for (int i = 0; i < params; i++) {
                    int n = r.u2();
                    out.writeInt(n);
                    for (int j = 0; j < n; j++) {
                        hashAnnotation(r, cp, out);
                    }
                }
            }
            case "RuntimeVisibleTypeAnnotations", "RuntimeInvisibleTypeAnnotations" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    hashTypeAnnotation(r, cp, out);
                }
            }
            case "AnnotationDefault" -> hashElementValue(r, cp, out);
            case "Module" -> hashModuleAttribute(r, cp, out);
            case "ModulePackages" -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    out.writeBytes(cp.packageName(r.u2()));
                }
            }
            case "ModuleMainClass" -> out.writeBytes(cp.className(r.u2()));
            default -> {
                // Unknown/custom attribute: hash raw bytes so we never miss an unknown ABI attribute.
                out.writeInt(len);
                out.writeRaw(r.slice(len));
            }
        }
    }

    private static void hashAnnotation(ByteReader r, ConstantPool cp, ByteSink out) throws AbiParseException {
        out.writeBytes(cp.utf8(r.u2()));
        int pairs = r.u2();
        out.writeInt(pairs);
        for (int i = 0; i < pairs; i++) {
            out.writeBytes(cp.utf8(r.u2()));
            hashElementValue(r, cp, out);
        }
    }

    private static void hashElementValue(ByteReader r, ConstantPool cp, ByteSink out) throws AbiParseException {
        int tag = r.u1();
        out.writeByte((byte) tag);
        switch (tag) {
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's' -> cp.writeConstantValue(r.u2(), out);
            case 'e' -> {
                out.writeBytes(cp.utf8(r.u2()));
                out.writeBytes(cp.utf8(r.u2()));
            }
            case 'c' -> out.writeBytes(cp.utf8(r.u2()));
            case '@' -> hashAnnotation(r, cp, out);
            case '[' -> {
                int n = r.u2();
                out.writeInt(n);
                for (int i = 0; i < n; i++) {
                    hashElementValue(r, cp, out);
                }
            }
            default -> throw new AbiParseException("Unknown element_value tag: " + tag);
        }
    }

    private static void hashTypeAnnotation(ByteReader r, ConstantPool cp, ByteSink out) throws AbiParseException {
        int targetType = r.u1();
        out.writeByte((byte) targetType);
        switch (targetType) {
            case 0x00, 0x01, 0x16 -> out.writeByte((byte) r.u1());
            case 0x10, 0x11, 0x12, 0x17, 0x42, 0x43, 0x44, 0x45, 0x46 -> out.writeShort(r.u2());
            case 0x13, 0x14, 0x15 -> {
                // empty_target
            }
            case 0x40, 0x41 -> {
                int tableLen = r.u2();
                out.writeShort(tableLen);
                out.writeRaw(r.slice(tableLen * 6));
            }
            case 0x47, 0x48, 0x49, 0x4A, 0x4B -> out.writeRaw(r.slice(3));
            default -> throw new AbiParseException("Unknown type_annotation target_type: " + targetType);
        }
        int pathLen = r.u1();
        out.writeByte((byte) pathLen);
        out.writeRaw(r.slice(pathLen * 2));
        hashAnnotation(r, cp, out);
    }

    private static void hashModuleAttribute(ByteReader r, ConstantPool cp, ByteSink out) throws AbiParseException {
        out.writeBytes(cp.moduleName(r.u2()));
        out.writeShort(r.u2());
        int versionIdx = r.u2();
        out.writeBytes(versionIdx == 0 ? null : cp.utf8(versionIdx));

        int requiresCount = r.u2();
        out.writeInt(requiresCount);
        for (int i = 0; i < requiresCount; i++) {
            out.writeBytes(cp.moduleName(r.u2()));
            out.writeShort(r.u2());
            int reqVer = r.u2();
            out.writeBytes(reqVer == 0 ? null : cp.utf8(reqVer));
        }

        int exportsCount = r.u2();
        out.writeInt(exportsCount);
        for (int i = 0; i < exportsCount; i++) {
            out.writeBytes(cp.packageName(r.u2()));
            out.writeShort(r.u2());
            int toCount = r.u2();
            out.writeInt(toCount);
            for (int j = 0; j < toCount; j++) {
                out.writeBytes(cp.moduleName(r.u2()));
            }
        }

        int opensCount = r.u2();
        out.writeInt(opensCount);
        for (int i = 0; i < opensCount; i++) {
            out.writeBytes(cp.packageName(r.u2()));
            out.writeShort(r.u2());
            int toCount = r.u2();
            out.writeInt(toCount);
            for (int j = 0; j < toCount; j++) {
                out.writeBytes(cp.moduleName(r.u2()));
            }
        }

        int usesCount = r.u2();
        out.writeInt(usesCount);
        for (int i = 0; i < usesCount; i++) {
            out.writeBytes(cp.className(r.u2()));
        }

        int providesCount = r.u2();
        out.writeInt(providesCount);
        for (int i = 0; i < providesCount; i++) {
            out.writeBytes(cp.className(r.u2()));
            int withCount = r.u2();
            out.writeInt(withCount);
            for (int j = 0; j < withCount; j++) {
                out.writeBytes(cp.className(r.u2()));
            }
        }
    }

    private static final class ConstantPool {
        private static final int TAG_UTF8 = 1;
        private static final int TAG_INTEGER = 3;
        private static final int TAG_FLOAT = 4;
        private static final int TAG_LONG = 5;
        private static final int TAG_DOUBLE = 6;
        private static final int TAG_CLASS = 7;
        private static final int TAG_STRING = 8;
        private static final int TAG_FIELDREF = 9;
        private static final int TAG_METHODREF = 10;
        private static final int TAG_INTERFACE_METHODREF = 11;
        private static final int TAG_NAME_AND_TYPE = 12;
        private static final int TAG_METHOD_HANDLE = 15;
        private static final int TAG_METHOD_TYPE = 16;
        private static final int TAG_DYNAMIC = 17;
        private static final int TAG_INVOKE_DYNAMIC = 18;
        private static final int TAG_MODULE = 19;
        private static final int TAG_PACKAGE = 20;

        private final byte[] tags;
        private final byte[][] utf8Bytes;
        private final int[] val1;
        private final int[] val2;

        private ConstantPool(byte[] tags, byte[][] utf8Bytes, int[] val1, int[] val2) {
            this.tags = tags;
            this.utf8Bytes = utf8Bytes;
            this.val1 = val1;
            this.val2 = val2;
        }

        static ConstantPool parse(ByteReader r) throws AbiParseException {
            int count = r.u2();
            if (count < 1) {
                throw new AbiParseException("Invalid constant pool count: " + count);
            }
            var tags = new byte[count];
            var utf8Bytes = new byte[count][];
            var val1 = new int[count];
            var val2 = new int[count];

            for (int i = 1; i < count; i++) {
                int tag = r.u1();
                tags[i] = (byte) tag;
                switch (tag) {
                    case TAG_UTF8 -> {
                        int len = r.u2();
                        utf8Bytes[i] = r.slice(len);
                    }
                    case TAG_INTEGER, TAG_FLOAT -> val1[i] = r.s4();
                    case TAG_LONG, TAG_DOUBLE -> {
                        val1[i] = r.s4();
                        val2[i] = r.s4();
                        i++;
                        if (i >= count) {
                            throw new AbiParseException("Wide CP entry overflows constant pool");
                        }
                    }
                    case TAG_CLASS, TAG_STRING, TAG_METHOD_TYPE, TAG_MODULE, TAG_PACKAGE -> val1[i] = r.u2();
                    case TAG_FIELDREF, TAG_METHODREF, TAG_INTERFACE_METHODREF,
                            TAG_NAME_AND_TYPE, TAG_DYNAMIC, TAG_INVOKE_DYNAMIC -> {
                        val1[i] = r.u2();
                        val2[i] = r.u2();
                    }
                    case TAG_METHOD_HANDLE -> {
                        val1[i] = r.u1();
                        val2[i] = r.u2();
                    }
                    default -> throw new AbiParseException("Unknown constant pool tag: " + tag);
                }
            }
            return new ConstantPool(tags, utf8Bytes, val1, val2);
        }

        private void checkIndex(int idx, int expectedTag) throws AbiParseException {
            if (idx <= 0 || idx >= tags.length || (tags[idx] & 0xFF) != expectedTag) {
                throw new AbiParseException("Invalid CP index " + idx + " for tag " + expectedTag);
            }
        }

        byte[] utf8(int idx) throws AbiParseException {
            checkIndex(idx, TAG_UTF8);
            return utf8Bytes[idx];
        }

        String utf8String(int idx) throws AbiParseException {
            return new String(utf8(idx), StandardCharsets.UTF_8);
        }

        byte[] className(int idx) throws AbiParseException {
            checkIndex(idx, TAG_CLASS);
            return utf8(val1[idx]);
        }

        byte[] moduleName(int idx) throws AbiParseException {
            checkIndex(idx, TAG_MODULE);
            return utf8(val1[idx]);
        }

        byte[] packageName(int idx) throws AbiParseException {
            checkIndex(idx, TAG_PACKAGE);
            return utf8(val1[idx]);
        }

        void writeNameAndType(int idx, ByteSink out) throws AbiParseException {
            checkIndex(idx, TAG_NAME_AND_TYPE);
            out.writeBytes(utf8(val1[idx]));
            out.writeBytes(utf8(val2[idx]));
        }

        void writeConstantValue(int idx, ByteSink out) throws AbiParseException {
            if (idx <= 0 || idx >= tags.length) {
                throw new AbiParseException("Out-of-bounds CP index: " + idx);
            }
            int tag = tags[idx] & 0xFF;
            out.writeByte((byte) tag);
            switch (tag) {
                case TAG_UTF8 -> out.writeBytes(utf8Bytes[idx]);
                case TAG_INTEGER, TAG_FLOAT -> out.writeInt(val1[idx]);
                case TAG_LONG, TAG_DOUBLE -> {
                    out.writeInt(val1[idx]);
                    out.writeInt(val2[idx]);
                }
                case TAG_STRING -> out.writeBytes(utf8(val1[idx]));
                default -> throw new AbiParseException("Unexpected ConstantValue CP tag: " + tag);
            }
        }
    }

    private static final class ByteReader {
        final byte[] data;
        int pos;

        ByteReader(byte[] data) {
            this.data = data;
        }

        int u1() throws AbiParseException {
            if (pos + 1 > data.length) {
                throw new AbiParseException("Unexpected EOF");
            }
            return data[pos++] & 0xFF;
        }

        int u2() throws AbiParseException {
            if (pos + 2 > data.length) {
                throw new AbiParseException("Unexpected EOF");
            }
            int v = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        int s4() throws AbiParseException {
            if (pos + 4 > data.length) {
                throw new AbiParseException("Unexpected EOF");
            }
            int v = ((data[pos] & 0xFF) << 24)
                    | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8)
                    | (data[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        void skip(int n) throws AbiParseException {
            if (n < 0 || pos + n > data.length) {
                throw new AbiParseException("Unexpected EOF");
            }
            pos += n;
        }

        byte[] slice(int n) throws AbiParseException {
            if (n < 0 || pos + n > data.length) {
                throw new AbiParseException("Unexpected EOF");
            }
            var out = new byte[n];
            System.arraycopy(data, pos, out, 0, n);
            pos += n;
            return out;
        }
    }

    private static final class ByteSink {
        final ByteArrayOutputStream buf = new ByteArrayOutputStream(256);

        void writeByte(byte b) {
            buf.write(b & 0xFF);
        }

        void writeShort(int v) {
            buf.write((v >>> 8) & 0xFF);
            buf.write(v & 0xFF);
        }

        void writeInt(int v) {
            buf.write((v >>> 24) & 0xFF);
            buf.write((v >>> 16) & 0xFF);
            buf.write((v >>> 8) & 0xFF);
            buf.write(v & 0xFF);
        }

        void writeBytes(byte[] bytes) {
            if (bytes == null) {
                writeInt(-1);
                return;
            }
            writeInt(bytes.length);
            buf.write(bytes, 0, bytes.length);
        }

        void writeRaw(byte[] bytes) {
            buf.write(bytes, 0, bytes.length);
        }
    }

    private static final class DigestSink {
        private final MessageDigest md;
        private final byte[] tmp4 = new byte[4];

        DigestSink(MessageDigest md) {
            this.md = md;
        }

        void writeByte(byte b) {
            md.update(b);
        }

        void writeInt(int v) {
            tmp4[0] = (byte) (v >>> 24);
            tmp4[1] = (byte) (v >>> 16);
            tmp4[2] = (byte) (v >>> 8);
            tmp4[3] = (byte) v;
            md.update(tmp4, 0, 4);
        }

        void writeString(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            writeInt(bytes.length);
            md.update(bytes);
        }

        void writeRaw(byte[] bytes) {
            md.update(bytes);
        }
    }

    private static final class AbiParseException extends Exception {
        private static final long serialVersionUID = 1L;

        AbiParseException(String message) {
            super(message);
        }
    }
}
