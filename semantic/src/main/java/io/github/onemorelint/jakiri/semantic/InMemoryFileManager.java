package io.github.onemorelint.jakiri.semantic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;

/**
 * In-memory {@link javax.tools.JavaFileManager} that keeps compiled {@code .class} outputs and
 * annotation-processor generated {@code .java} files in memory so jakiri never writes into
 * the analyzed project's build directory, while exposing upstream workspace units' bytecode to
 * downstream units.
 */
final class InMemoryFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
    private final Map<String, byte[]> upstreamClasses;
    private final Map<String, MemoryClassFile> outputClasses = new TreeMap<>();

    InMemoryFileManager(StandardJavaFileManager delegate, Map<String, byte[]> upstreamClasses) {
        super(delegate);
        this.upstreamClasses = upstreamClasses;
    }

    Map<String, byte[]> compiledClasses() {
        Map<String, byte[]> out = new TreeMap<>();
        for (Map.Entry<String, MemoryClassFile> e : outputClasses.entrySet()) {
            out.put(e.getKey(), e.getValue().bytes());
        }
        return out;
    }

    @Override
    public JavaFileObject getJavaFileForOutput(
            Location location,
            String className,
            JavaFileObject.Kind kind,
            FileObject sibling
    ) throws IOException {
        if (location == StandardLocation.CLASS_OUTPUT && kind == JavaFileObject.Kind.CLASS) {
            MemoryClassFile file = new MemoryClassFile(className);
            outputClasses.put(className, file);
            return file;
        }
        if (location == StandardLocation.SOURCE_OUTPUT && kind == JavaFileObject.Kind.SOURCE) {
            MemorySourceFile file = new MemorySourceFile(className);
            return file;
        }
        return super.getJavaFileForOutput(location, className, kind, sibling);
    }

    @Override
    public FileObject getFileForOutput(
            Location location,
            String packageName,
            String relativeName,
            FileObject sibling
    ) {
        String path = packageName.isEmpty() ? relativeName : packageName.replace('.', '/') + "/" + relativeName;
        return new MemoryResourceFile(path);
    }

    @Override
    public Iterable<JavaFileObject> list(
            Location location,
            String packageName,
            Set<JavaFileObject.Kind> kinds,
            boolean recurse
    ) throws IOException {
        Iterable<JavaFileObject> base = super.list(location, packageName, kinds, recurse);
        if (location != StandardLocation.CLASS_PATH || !kinds.contains(JavaFileObject.Kind.CLASS)) {
            return base;
        }
        if (upstreamClasses.isEmpty()) {
            return base;
        }
        List<JavaFileObject> combined = new ArrayList<>();
        for (Map.Entry<String, byte[]> e : upstreamClasses.entrySet()) {
            String binaryName = e.getKey();
            int lastDot = binaryName.lastIndexOf('.');
            String pkg = lastDot >= 0 ? binaryName.substring(0, lastDot) : "";
            boolean matches = recurse
                    ? (packageName.isEmpty() || pkg.equals(packageName) || pkg.startsWith(packageName + "."))
                    : pkg.equals(packageName);
            if (matches) {
                combined.add(new ReadOnlyClassFile(binaryName, e.getValue()));
            }
        }
        for (JavaFileObject f : base) {
            combined.add(f);
        }
        return combined;
    }

    @Override
    public String inferBinaryName(Location location, JavaFileObject file) {
        if (file instanceof ReadOnlyClassFile r) {
            return r.binaryName();
        }
        if (file instanceof MemoryClassFile m) {
            return m.binaryName();
        }
        return super.inferBinaryName(location, file);
    }

    @Override
    public boolean hasLocation(Location location) {
        if (location == StandardLocation.CLASS_OUTPUT || location == StandardLocation.SOURCE_OUTPUT) {
            return true;
        }
        return super.hasLocation(location);
    }

    static JavaFileObject inMemorySource(URI uri, String content) {
        return new SimpleJavaFileObject(uri, JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return content;
            }
        };
    }

    private static URI fakeFileUri(String bucket, String path) {
        var clean = path.replace('\\', '/').replaceAll("^/+", "");
        return URI.create("file:///jakiri-mem/" + bucket + "/" + clean);
    }

    private static final class MemoryClassFile extends SimpleJavaFileObject {
        private final String binaryName;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        MemoryClassFile(String binaryName) {
            super(fakeFileUri("classes", binaryName.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
            this.binaryName = binaryName;
        }

        String binaryName() {
            return binaryName;
        }

        byte[] bytes() {
            return out.toByteArray();
        }

        @Override
        public OutputStream openOutputStream() {
            out.reset();
            return out;
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(out.toByteArray());
        }
    }

    private static final class ReadOnlyClassFile extends SimpleJavaFileObject {
        private final String binaryName;
        private final byte[] bytes;

        ReadOnlyClassFile(String binaryName, byte[] bytes) {
            super(fakeFileUri("upstream", binaryName.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
            this.binaryName = binaryName;
            this.bytes = bytes;
        }

        String binaryName() {
            return binaryName;
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(bytes);
        }
    }

    private static final class MemorySourceFile extends SimpleJavaFileObject {
        private final StringWriter writer = new StringWriter();

        MemorySourceFile(String className) {
            super(fakeFileUri("generated", className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
        }

        @Override
        public Writer openWriter() {
            return writer;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return writer.toString();
        }
    }

    private static final class MemoryResourceFile extends SimpleJavaFileObject {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        MemoryResourceFile(String path) {
            super(fakeFileUri("resources", path), Kind.OTHER);
        }

        @Override
        public OutputStream openOutputStream() {
            out.reset();
            return out;
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(out.toByteArray());
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return out.toString(StandardCharsets.UTF_8);
        }
    }
}
