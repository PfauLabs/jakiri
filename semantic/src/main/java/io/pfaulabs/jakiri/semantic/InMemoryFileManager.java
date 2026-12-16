package io.pfaulabs.jakiri.semantic;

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
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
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
 * downstream units via O(1) package-indexed {@link UnitIndex} tables.
 */
final class InMemoryFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
    private final List<UnitIndex> upstream;
    private final boolean closeDelegate;
    private final Map<String, MemoryClassFile> outputClasses = new TreeMap<>();

    InMemoryFileManager(
            StandardJavaFileManager delegate,
            List<UnitIndex> upstream,
            boolean closeDelegate
    ) {
        super(delegate);
        this.upstream = upstream == null ? List.of() : upstream;
        this.closeDelegate = closeDelegate;
    }

    /**
     * Immutable, thread-safe package-indexed view of a single compiled unit's bytecode.
     * Each {@link ReadOnlyClassFile} is created once and safely shared across downstream units.
     */
    static final class UnitIndex {
        static final UnitIndex EMPTY = new UnitIndex(Map.of());

        private final Map<String, List<JavaFileObject>> byPackage;
        private final TreeMap<String, List<JavaFileObject>> sortedByPackage;
        private final Map<String, byte[]> rawClasses;

        private UnitIndex(Map<String, byte[]> classes) {
            if (classes == null || classes.isEmpty()) {
                this.byPackage = Map.of();
                this.sortedByPackage = new TreeMap<>();
                this.rawClasses = Map.of();
                return;
            }
            var sortedRaw = new TreeMap<String, byte[]>(classes);
            var grouped = new TreeMap<String, List<JavaFileObject>>();
            for (var e : sortedRaw.entrySet()) {
                String binaryName = e.getKey();
                int lastDot = binaryName.lastIndexOf('.');
                String pkg = lastDot >= 0 ? binaryName.substring(0, lastDot) : "";
                grouped.computeIfAbsent(pkg, k -> new ArrayList<>())
                        .add(new ReadOnlyClassFile(binaryName, e.getValue()));
            }
            var sortedImmutable = new TreeMap<String, List<JavaFileObject>>();
            var hashed = new HashMap<String, List<JavaFileObject>>(Math.max(16, grouped.size() * 2));
            for (var e : grouped.entrySet()) {
                List<JavaFileObject> immutableList = List.copyOf(e.getValue());
                sortedImmutable.put(e.getKey(), immutableList);
                hashed.put(e.getKey(), immutableList);
            }
            this.sortedByPackage = sortedImmutable;
            this.byPackage = hashed;
            this.rawClasses = Collections.unmodifiableMap(sortedRaw);
        }

        static UnitIndex of(Map<String, byte[]> classes) {
            return classes == null || classes.isEmpty() ? EMPTY : new UnitIndex(classes);
        }

        boolean isEmpty() {
            return rawClasses.isEmpty();
        }

        Map<String, byte[]> rawClasses() {
            return rawClasses;
        }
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
            return new MemorySourceFile(className);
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
        if (upstream.isEmpty()) {
            return base;
        }
        List<JavaFileObject> combined = null;
        if (!recurse) {
            for (int i = 0, n = upstream.size(); i < n; i++) {
                List<JavaFileObject> found = upstream.get(i).byPackage.get(packageName);
                if (found != null) {
                    if (combined == null) {
                        combined = new ArrayList<>();
                    }
                    combined.addAll(found);
                }
            }
        } else if (packageName.isEmpty()) {
            for (int i = 0, n = upstream.size(); i < n; i++) {
                for (List<JavaFileObject> list : upstream.get(i).sortedByPackage.values()) {
                    if (combined == null) {
                        combined = new ArrayList<>();
                    }
                    combined.addAll(list);
                }
            }
        } else {
            String prefixStart = packageName + ".";
            String prefixEnd = packageName + "/";
            for (int i = 0, n = upstream.size(); i < n; i++) {
                UnitIndex idx = upstream.get(i);
                List<JavaFileObject> exact = idx.byPackage.get(packageName);
                if (exact != null) {
                    if (combined == null) {
                        combined = new ArrayList<>();
                    }
                    combined.addAll(exact);
                }
                for (List<JavaFileObject> sub : idx.sortedByPackage.subMap(prefixStart, true, prefixEnd, false).values()) {
                    if (combined == null) {
                        combined = new ArrayList<>();
                    }
                    combined.addAll(sub);
                }
            }
        }
        if (combined == null) {
            return base;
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

    @Override
    public void close() throws IOException {
        if (closeDelegate) {
            super.close();
        } else {
            flush();
        }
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
        String clean = path.indexOf('\\') >= 0 ? path.replace('\\', '/') : path;
        int start = 0;
        int len = clean.length();
        while (start < len && clean.charAt(start) == '/') {
            start++;
        }
        if (start > 0) {
            clean = clean.substring(start);
        }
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
