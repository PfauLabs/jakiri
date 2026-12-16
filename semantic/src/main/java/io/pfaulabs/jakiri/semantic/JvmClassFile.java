package io.pfaulabs.jakiri.semantic;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UTFDataFormatException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;

/**
 * Streaming, zero-dependency JVM {@code .class} file parser and immutable class metadata model.
 * Reads directly from a buffered stream without loading entire classfiles (including {@code Code}
 * attributes) into heap arrays, and encapsulates the Constant Pool behind typed accessors.
 */
record JvmClassFile(
        String thisInternal,
        String superInternal,
        List<String> interfaces,
        ConstantPool constantPool,
        List<String> fieldDescriptors,
        List<String> methodDescriptors
) {
    private static final int CLASS_MAGIC = 0xCAFEBABE;

    record NameAndType(String name, String descriptor) {}

    record MemberRef(String ownerInternal, String name, String descriptor) {}

    /**
     * Streams and parses {@code classFile}. Returns {@link Optional#empty()} if the file is not a
     * valid/supported JVM classfile (bad magic, truncated stream, or unknown CP tag), while
     * propagating real filesystem {@link IOException}s so read errors are never silently dropped.
     */
    static Optional<JvmClassFile> parse(Path classFile) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(classFile)))) {
            if (in.readInt() != CLASS_MAGIC) {
                return Optional.empty();
            }
            in.readUnsignedShort(); // minor_version
            in.readUnsignedShort(); // major_version

            var cp = ConstantPool.read(in);
            if (cp == null) {
                return Optional.empty();
            }

            in.readUnsignedShort(); // access_flags
            var thisInternal = cp.className(in.readUnsignedShort());
            var superInternal = cp.className(in.readUnsignedShort());
            var interfacesCount = in.readUnsignedShort();
            var ifaces = new ArrayList<String>(interfacesCount);
            for (var i = 0; i < interfacesCount; i++) {
                var iface = cp.className(in.readUnsignedShort());
                if (iface != null) {
                    ifaces.add(iface);
                }
            }
            if (thisInternal == null) {
                return Optional.empty();
            }

            var fieldDescs = readMemberDescriptors(in, cp);
            var methodDescs = readMemberDescriptors(in, cp);

            return Optional.of(new JvmClassFile(
                    thisInternal,
                    superInternal,
                    List.copyOf(ifaces),
                    cp,
                    fieldDescs,
                    methodDescs
            ));
        } catch (EOFException | UTFDataFormatException malformed) { // jakiri-ignore[silent-exception]: truncated or malformed sibling classfile is skipped cleanly
            return Optional.empty();
        }
    }

    private static List<String> readMemberDescriptors(DataInputStream in, ConstantPool cp) throws IOException {
        var count = in.readUnsignedShort();
        var descs = new ArrayList<String>(count);
        for (var i = 0; i < count; i++) {
            in.readUnsignedShort(); // access_flags
            in.readUnsignedShort(); // name_index
            var desc = cp.utf8(in.readUnsignedShort());
            if (desc != null) {
                descs.add(desc);
            }
            skipAttributes(in);
        }
        return List.copyOf(descs);
    }

    private static void skipAttributes(DataInputStream in) throws IOException {
        var attrCount = in.readUnsignedShort();
        for (var a = 0; a < attrCount; a++) {
            in.readUnsignedShort(); // attribute_name_index
            var attrLen = Integer.toUnsignedLong(in.readInt());
            in.skipNBytes(attrLen);
        }
    }

    @AllArgsConstructor(access = AccessLevel.PRIVATE)
    static final class ConstantPool {
        static final int TAG_UTF8 = 1;
        static final int TAG_INTEGER = 3;
        static final int TAG_FLOAT = 4;
        static final int TAG_LONG = 5;
        static final int TAG_DOUBLE = 6;
        static final int TAG_CLASS = 7;
        static final int TAG_STRING = 8;
        static final int TAG_FIELDREF = 9;
        static final int TAG_METHODREF = 10;
        static final int TAG_INTERFACE_METHODREF = 11;
        static final int TAG_NAME_AND_TYPE = 12;
        static final int TAG_METHOD_HANDLE = 15;
        static final int TAG_METHOD_TYPE = 16;
        static final int TAG_DYNAMIC = 17;
        static final int TAG_INVOKE_DYNAMIC = 18;
        static final int TAG_MODULE = 19;
        static final int TAG_PACKAGE = 20;

        private final byte[] tags;
        private final String[] utf8;
        private final char[] idx1;
        private final char[] idx2;

        static ConstantPool read(DataInputStream in) throws IOException {
            var count = in.readUnsignedShort();
            if (count < 1) {
                return null;
            }
            var tags = new byte[count];
            var utf8 = new String[count];
            var idx1 = new char[count];
            var idx2 = new char[count];

            for (var i = 1; i < count; i++) {
                var tag = in.readUnsignedByte();
                tags[i] = (byte) tag;
                switch (tag) {
                    case TAG_UTF8 -> utf8[i] = in.readUTF();
                    case TAG_INTEGER, TAG_FLOAT -> in.readInt();
                    case TAG_LONG, TAG_DOUBLE -> {
                        in.readLong();
                        i++; // 2-slot entry (JVMS §4.4.5)
                    }
                    case TAG_CLASS, TAG_STRING, TAG_METHOD_TYPE, TAG_MODULE, TAG_PACKAGE ->
                            idx1[i] = (char) in.readUnsignedShort();
                    case TAG_FIELDREF, TAG_METHODREF, TAG_INTERFACE_METHODREF,
                            TAG_NAME_AND_TYPE, TAG_DYNAMIC, TAG_INVOKE_DYNAMIC -> {
                        idx1[i] = (char) in.readUnsignedShort();
                        idx2[i] = (char) in.readUnsignedShort();
                    }
                    case TAG_METHOD_HANDLE -> {
                        in.readUnsignedByte(); // reference_kind
                        idx1[i] = (char) in.readUnsignedShort();
                    }
                    default -> {
                        return null;
                    }
                }
            }
            return new ConstantPool(tags, utf8, idx1, idx2);
        }

        int size() {
            return tags.length;
        }

        int tag(int index) {
            return index > 0 && index < tags.length ? tags[index] & 0xFF : 0;
        }

        String utf8(int index) {
            return index > 0 && index < utf8.length ? utf8[index] : null;
        }

        String className(int index) {
            return tag(index) == TAG_CLASS ? JvmDescriptors.unwrapClassInternalName(utf8(idx1[index])) : null;
        }

        NameAndType nameAndType(int index) {
            if (tag(index) != TAG_NAME_AND_TYPE) {
                return null;
            }
            var name = utf8(idx1[index]);
            var desc = utf8(idx2[index]);
            return name != null && desc != null ? new NameAndType(name, desc) : null;
        }

        MemberRef memberRef(int index) {
            var t = tag(index);
            if (t != TAG_FIELDREF && t != TAG_METHODREF && t != TAG_INTERFACE_METHODREF) {
                return null;
            }
            var owner = className(idx1[index]);
            var nat = nameAndType(idx2[index]);
            return owner != null && nat != null ? new MemberRef(owner, nat.name(), nat.descriptor()) : null;
        }

        NameAndType dynamicNameAndType(int index) {
            var t = tag(index);
            if (t != TAG_INVOKE_DYNAMIC && t != TAG_DYNAMIC) {
                return null;
            }
            return nameAndType(idx2[index]);
        }
    }
}
