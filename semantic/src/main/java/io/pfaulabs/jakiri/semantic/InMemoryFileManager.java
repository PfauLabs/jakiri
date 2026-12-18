package io.pfaulabs.jakiri.semantic;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

/**
 * In-memory {@link javax.tools.JavaFileManager} that keeps compiled {@code .class} outputs and
 * annotation-processor generated {@code .java} files in memory so jakiri never writes into
 * the analyzed project's build directory, while exposing upstream workspace units' bytecode to
 * downstream units via O(1) package-indexed {@link UnitIndex} tables.
 */
final class InMemoryFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
    private static final String GENERATED_URI_PREFIX = "/jakiri-mem/generated/";

    private final List<UnitIndex> upstream;
    private final boolean closeDelegate;
    private final Map<String, MemoryFile> outputClasses = new TreeMap<>();
    private final Map<String, MemoryFile> outputSources = new TreeMap<>();
    private final Map<String, MemoryFile> outputResources = new TreeMap<>();

    InMemoryFileManager(StandardJavaFileManager delegate, List<UnitIndex> upstream, boolean closeDelegate) {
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

        @Getter(AccessLevel.PACKAGE)
        @Accessors(fluent = true)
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
                var binaryName = e.getKey();
                var lastDot = binaryName.lastIndexOf('.');
                var pkg = lastDot >= 0 ? binaryName.substring(0, lastDot) : "";
                grouped.computeIfAbsent(pkg, k -> new ArrayList<>())
                        .add(new ReadOnlyClassFile(binaryName, e.getValue()));
            }
            var sortedImmutable = new TreeMap<String, List<JavaFileObject>>();
            var hashed = HashMap.<String, List<JavaFileObject>>newHashMap(grouped.size());
            for (var e : grouped.entrySet()) {
                var immutableList = List.copyOf(e.getValue());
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

        Set<String> binaryNamesOwnedByTypes(Set<String> topLevelTypeFqs) {
            if (rawClasses.isEmpty() || topLevelTypeFqs.isEmpty()) {
                return Set.of();
            }
            var owned = new TreeSet<String>();
            for (var binaryName : rawClasses.keySet()) {
                var dollar = binaryName.indexOf('$');
                var topLevel = dollar >= 0 ? binaryName.substring(0, dollar) : binaryName;
                if (topLevelTypeFqs.contains(topLevel)) {
                    owned.add(binaryName);
                }
            }
            return Collections.unmodifiableSet(owned);
        }

        UnitIndex excluding(Set<String> excludedBinaryNames) {
            if (rawClasses.isEmpty() || excludedBinaryNames.isEmpty()) {
                return this;
            }
            var kept = new TreeMap<String, byte[]>();
            var removedAny = false;
            for (var e : rawClasses.entrySet()) {
                if (excludedBinaryNames.contains(e.getKey())) {
                    removedAny = true;
                } else {
                    kept.put(e.getKey(), e.getValue());
                }
            }
            return removedAny ? of(kept) : this;
        }

        UnitIndex merge(Set<String> removedBinaryNames, Map<String, byte[]> replacements) {
            if (removedBinaryNames.isEmpty() && replacements.isEmpty()) {
                return this;
            }
            var merged = new TreeMap<String, byte[]>();
            for (var e : rawClasses.entrySet()) {
                if (!removedBinaryNames.contains(e.getKey())) {
                    merged.put(e.getKey(), e.getValue());
                }
            }
            merged.putAll(replacements);
            return of(merged);
        }
    }

    Map<String, byte[]> compiledClasses() {
        var out = new TreeMap<String, byte[]>();
        for (var e : outputClasses.entrySet()) {
            out.put(e.getKey(), e.getValue().bytes());
        }
        return out;
    }

    private boolean isUpstreamClass(String binaryName) {
        for (var idx : upstream) {
            if (idx.rawClasses().containsKey(binaryName)) {
                return true;
            }
        }
        return false;
    }

    @Nullable String resolveExternalClassOrigin(
            String binaryName, String moduleName, boolean hasModuleInfo, @Nullable Path jpmsScratch) {
        if (binaryName == null || binaryName.isEmpty() || isUpstreamClass(binaryName)) {
            return null;
        }
        try {
            JavaFileObject jfo = null;
            if (hasModuleInfo
                    && moduleName != null
                    && !moduleName.isEmpty()
                    && fileManager.hasLocation(StandardLocation.MODULE_PATH)) {
                var modLoc = fileManager.getLocationForModule(StandardLocation.MODULE_PATH, moduleName);
                if (modLoc != null) {
                    jfo = fileManager.getJavaFileForInput(modLoc, binaryName, JavaFileObject.Kind.CLASS);
                }
            }
            if (jfo == null && fileManager.hasLocation(StandardLocation.CLASS_PATH)) {
                jfo = fileManager.getJavaFileForInput(
                        StandardLocation.CLASS_PATH, binaryName, JavaFileObject.Kind.CLASS);
            }
            return jfo == null ? null : extractClassContainerOrigin(jfo.toUri(), binaryName, jpmsScratch);
            // jakiri-ignore[silent-exception]: best-effort classpath origin lookup; fall back to unknown origin
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static @Nullable String extractClassContainerOrigin(
            URI uri, String binaryName, @Nullable Path jpmsScratch) {
        if (uri == null || uri.getScheme() == null) {
            return null;
        }
        return switch (uri.getScheme()) {
            case "jar" -> extractJarOrigin(uri, jpmsScratch);
            case "file" -> extractDirOrigin(uri, binaryName, jpmsScratch);
            default -> null;
        };
    }

    private static @Nullable String extractJarOrigin(URI uri, @Nullable Path jpmsScratch) {
        var ssp = uri.getRawSchemeSpecificPart();
        var bang = ssp != null ? ssp.indexOf("!/") : -1;
        if (bang <= 0) {
            return null;
        }
        var jarUri = URI.create(ssp.substring(0, bang));
        if (!"file".equals(jarUri.getScheme())) {
            return null;
        }
        var jarPath = Path.of(jarUri).toAbsolutePath().normalize();
        if (jpmsScratch != null && jarPath.startsWith(jpmsScratch)) {
            return null;
        }
        return "jar:" + jarPath.toString().replace('\\', '/');
    }

    private static @Nullable String extractDirOrigin(URI uri, String binaryName, @Nullable Path jpmsScratch) {
        var classFile = Path.of(uri).toAbsolutePath().normalize();
        if (jpmsScratch != null && classFile.startsWith(jpmsScratch)) {
            return null;
        }
        var root = classFile.getParent();
        for (var i = 0; i < binaryName.length() && root != null; i++) {
            if (binaryName.charAt(i) == '.') {
                root = root.getParent();
            }
        }
        var container = root != null ? root : classFile.getParent();
        return container == null ? null : "dir:" + container.toString().replace('\\', '/');
    }

    @Override
    public JavaFileObject getJavaFileForOutput(
            Location location, String className, JavaFileObject.Kind kind, FileObject sibling) throws IOException {
        if (location == StandardLocation.CLASS_OUTPUT && kind == JavaFileObject.Kind.CLASS) {
            var file = new MemoryFile(
                    fakeFileUri("classes", className.replace('.', '/') + JavaFileObject.Kind.CLASS.extension),
                    JavaFileObject.Kind.CLASS,
                    className);
            outputClasses.put(className, file);
            return file;
        }
        if (location == StandardLocation.SOURCE_OUTPUT && kind == JavaFileObject.Kind.SOURCE) {
            var file = new MemoryFile(
                    fakeFileUri("generated", className.replace('.', '/') + JavaFileObject.Kind.SOURCE.extension),
                    JavaFileObject.Kind.SOURCE,
                    className);
            outputSources.put(className, file);
            return file;
        }
        return super.getJavaFileForOutput(location, className, kind, sibling);
    }

    @Override
    public JavaFileObject getJavaFileForInput(Location location, String className, JavaFileObject.Kind kind)
            throws IOException {
        if (location == StandardLocation.CLASS_OUTPUT && kind == JavaFileObject.Kind.CLASS) {
            var file = outputClasses.get(className);
            if (file != null) {
                return file;
            }
        }
        if (location == StandardLocation.SOURCE_OUTPUT && kind == JavaFileObject.Kind.SOURCE) {
            var file = outputSources.get(className);
            if (file != null) {
                return file;
            }
        }
        return super.getJavaFileForInput(location, className, kind);
    }

    @Override
    public FileObject getFileForOutput(Location location, String packageName, String relativeName, FileObject sibling) {
        var path = resourcePath(packageName, relativeName);
        var file = new MemoryFile(fakeFileUri("resources", path), JavaFileObject.Kind.OTHER, null);
        outputResources.put(resourceKey(location, packageName, relativeName), file);
        return file;
    }

    @Override
    public FileObject getFileForInput(Location location, String packageName, String relativeName) throws IOException {
        var res = outputResources.get(resourceKey(location, packageName, relativeName));
        if (res != null) {
            return res;
        }
        if (location == StandardLocation.CLASS_OUTPUT && relativeName.endsWith(JavaFileObject.Kind.CLASS.extension)) {
            var cls = outputClasses.get(toClassName(packageName, relativeName, JavaFileObject.Kind.CLASS.extension));
            if (cls != null) {
                return cls;
            }
        }
        if (location == StandardLocation.SOURCE_OUTPUT && relativeName.endsWith(JavaFileObject.Kind.SOURCE.extension)) {
            var src = outputSources.get(toClassName(packageName, relativeName, JavaFileObject.Kind.SOURCE.extension));
            if (src != null) {
                return src;
            }
        }
        return super.getFileForInput(location, packageName, relativeName);
    }

    private static String resourcePath(String packageName, String relativeName) {
        return packageName.isEmpty() ? relativeName : packageName.replace('.', '/') + "/" + relativeName;
    }

    private static String resourceKey(Location location, String packageName, String relativeName) {
        return (location == null ? "" : location.getName()) + ":" + resourcePath(packageName, relativeName);
    }

    private static String toClassName(String packageName, String relativeName, String ext) {
        var stem =
                relativeName.substring(0, relativeName.length() - ext.length()).replace('/', '.');
        return packageName.isEmpty() ? stem : packageName + "." + stem;
    }

    @Override
    public Iterable<JavaFileObject> list(
            Location location, String packageName, Set<JavaFileObject.Kind> kinds, boolean recurse) throws IOException {
        var base = super.list(location, packageName, kinds, recurse);
        if (location != StandardLocation.CLASS_PATH
                || !kinds.contains(JavaFileObject.Kind.CLASS)
                || upstream.isEmpty()) {
            return base;
        }
        var combined = collectUpstream(packageName, recurse);
        if (combined == null) {
            return base;
        }
        for (var f : base) {
            combined.add(f);
        }
        return combined;
    }

    private @Nullable List<JavaFileObject> collectUpstream(String packageName, boolean recurse) {
        List<JavaFileObject> combined = null;
        if (!recurse) {
            for (var idx : upstream) {
                combined = appendIfPresent(combined, idx.byPackage.get(packageName));
            }
            return combined;
        }
        if (packageName.isEmpty()) {
            for (var idx : upstream) {
                for (var list : idx.sortedByPackage.values()) {
                    combined = appendIfPresent(combined, list);
                }
            }
            return combined;
        }
        var prefixStart = packageName + ".";
        // '/' is ASCII '.' + 1, so [pkg + ".", pkg + "/") selects strictly subpackages "pkg.*"
        var prefixEnd = packageName + "/";
        for (var idx : upstream) {
            combined = appendIfPresent(combined, idx.byPackage.get(packageName));
            for (var sub : idx.sortedByPackage
                    .subMap(prefixStart, true, prefixEnd, false)
                    .values()) {
                combined = appendIfPresent(combined, sub);
            }
        }
        return combined;
    }

    private static @Nullable List<JavaFileObject> appendIfPresent(
            @Nullable List<JavaFileObject> acc, @Nullable List<JavaFileObject> items) {
        if (items == null) {
            return acc;
        }
        var out = acc != null ? acc : new ArrayList<JavaFileObject>();
        out.addAll(items);
        return out;
    }

    @Override
    public String inferBinaryName(Location location, JavaFileObject file) {
        return switch (file) {
            case ReadOnlyClassFile r -> r.binaryName;
            case MemoryFile m when m.binaryName != null -> m.binaryName;
            default -> super.inferBinaryName(location, file);
        };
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

    static String generatedRelPath(JavaFileObject jfo) {
        var name = jfo.getName().replace('\\', '/');
        var idx = name.indexOf(GENERATED_URI_PREFIX);
        if (idx >= 0) {
            return "generated/" + name.substring(idx + GENERATED_URI_PREFIX.length());
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name.startsWith("generated/") ? name : "generated/" + name;
    }

    private static URI fakeFileUri(String bucket, String path) {
        var clean = path.indexOf('\\') >= 0 ? path.replace('\\', '/') : path;
        var start = 0;
        var len = clean.length();
        while (start < len && clean.charAt(start) == '/') {
            start++;
        }
        if (start > 0) {
            clean = clean.substring(start);
        }
        try {
            return new URI("file", "", "/jakiri-mem/" + bucket + "/" + clean, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid in-memory file path: " + path, e);
        }
    }

    private static final class MemoryFile extends SimpleJavaFileObject {
        private final @Nullable String binaryName;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        MemoryFile(URI uri, Kind kind, @Nullable String binaryName) {
            super(uri, kind);
            this.binaryName = binaryName;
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
        public Writer openWriter() {
            out.reset();
            return new OutputStreamWriter(out, StandardCharsets.UTF_8);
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

    private static final class ReadOnlyClassFile extends SimpleJavaFileObject {
        private final String binaryName;
        private final byte[] bytes;

        ReadOnlyClassFile(String binaryName, byte[] bytes) {
            super(fakeFileUri("upstream", binaryName.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
            this.binaryName = binaryName;
            this.bytes = bytes;
        }

        @Override
        public InputStream openInputStream() {
            return new ByteArrayInputStream(bytes);
        }
    }

    /**
     * Per-thread pool of {@link StandardJavaFileManager} instances keyed by {@code (release, encoding)}
     * so parallel javac compilations reuse open JDK platform/ZIP caches safely within a batch.
     */
    static final class Pool implements AutoCloseable {
        record Key(@Nullable Integer releaseFlag, String encoding) {}

        private final ConcurrentHashMap<Long, Map<Key, StandardJavaFileManager>> perThread = new ConcurrentHashMap<>();
        private final List<StandardJavaFileManager> allCreated = Collections.synchronizedList(new ArrayList<>());

        StandardJavaFileManager acquire(JavaCompiler compiler, Key key, Charset charset) {
            long tid = Thread.currentThread().threadId();
            var threadMap = perThread.computeIfAbsent(tid, k -> new HashMap<>());
            var fm = threadMap.get(key);
            if (fm == null) {
                fm = compiler.getStandardFileManager(null, Locale.ROOT, charset);
                threadMap.put(key, fm);
                allCreated.add(fm);
            }
            return fm;
        }

        @Override
        public void close() {
            synchronized (allCreated) {
                for (var fm : allCreated) {
                    try {
                        fm.close();
                    } catch (IOException ignored) {
                        // best-effort cleanup
                    }
                }
                allCreated.clear();
            }
            perThread.clear();
        }
    }
}
