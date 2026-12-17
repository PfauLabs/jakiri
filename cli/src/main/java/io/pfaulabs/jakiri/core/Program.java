package io.pfaulabs.jakiri.core;

import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Deterministic, sorted whole-program index built from {@link ProgramFacts}.
 * Order-sensitive collections use sorted {@link LinkedHashMap}/{@link TreeSet} for byte-identical
 * ordering while pure lookup tables use {@link HashMap}/{@link HashSet} for O(1) access.
 */
public final class Program {
    public record DeclEntry(UnitFacts unit, DeclFact decl) {}

    public record FileEntry(UnitFacts unit, FileFact file) {}

    public final ProgramFacts facts;
    public final Map<String, DeclEntry> declsByKey;
    public final Map<String, List<DeclEntry>> declsByOwner;
    public final Map<String, FileEntry> filesByPath;
    public final List<DeclEntry> prodDecls;
    public final Map<String, List<RefFact>> refsByTarget;
    public final Map<String, List<CallFact>> callsByTarget;
    public final Map<String, Set<String>> implementorsBySuperFq;
    public final Map<String, Set<String>> overridesBySuperKey;
    public final Map<String, ClassStructureFact> classStructuresByKey;
    public final Set<String> instantiatedTypeFqNames;
    public final Set<String> mockedTypeFqNames;
    public final Set<String> allProdPackages;
    private final Set<String> liveKeys = new HashSet<>();
    public final Set<String> rootKeys = new LinkedHashSet<>();
    private final Map<String, Boolean> externalApiCache = new HashMap<>();
    private final Map<String, Set<String>> supertypeClosureCache = new HashMap<>();

    private Program(
            ProgramFacts facts,
            Map<String, FileEntry> filesByPath,
            Map<String, DeclEntry> declsByKey,
            List<DeclEntry> prodDecls,
            Map<String, List<DeclEntry>> declsByOwner,
            Map<String, List<RefFact>> refsByTarget,
            Map<String, List<CallFact>> callsByTarget,
            Map<String, Set<String>> implementorsBySuperFq,
            Map<String, Set<String>> overridesBySuperKey,
            Map<String, ClassStructureFact> classStructuresByKey,
            Set<String> instantiatedTypeFqNames,
            Set<String> mockedTypeFqNames,
            Set<String> allProdPackages
    ) {
        this.facts = facts;
        this.filesByPath = filesByPath;
        this.declsByKey = declsByKey;
        this.prodDecls = prodDecls;
        this.declsByOwner = declsByOwner;
        this.refsByTarget = refsByTarget;
        this.callsByTarget = callsByTarget;
        this.implementorsBySuperFq = implementorsBySuperFq;
        this.overridesBySuperKey = overridesBySuperKey;
        this.classStructuresByKey = classStructuresByKey;
        this.instantiatedTypeFqNames = instantiatedTypeFqNames;
        this.mockedTypeFqNames = mockedTypeFqNames;
        this.allProdPackages = allProdPackages;
    }

    public static Program build(ProgramFacts facts) {
        int fileEstimate = 0;
        int declEstimate = 0;
        for (UnitFacts u : facts.units()) {
            fileEstimate += u.files().size();
            declEstimate += u.declarations().size();
        }
        Map<String, FileEntry> tempFiles = HashMap.newHashMap(fileEstimate);
        Map<String, DeclEntry> tempDecls = HashMap.newHashMap(declEstimate);
        Set<String> prodPackages = new TreeSet<>();
        Map<String, List<DeclEntry>> declsByOwner = new HashMap<>();
        Map<String, List<RefFact>> refsByTarget = new HashMap<>();
        Map<String, List<CallFact>> callsByTarget = new HashMap<>();
        Map<String, Set<String>> implementorsBySuperFq = new HashMap<>();
        Map<String, Set<String>> overridesBySuperKey = new HashMap<>();
        Map<String, ClassStructureFact> classStructuresByKey = new HashMap<>();
        Set<String> instantiatedTypeFqNames = new HashSet<>();
        Set<String> mockedTypeFqNames = new HashSet<>();
        Map<String, List<RefFact>> refsBySourceDecl = new HashMap<>();

        for (UnitFacts u : facts.units()) {
            for (FileFact f : u.files()) {
                var fe = new FileEntry(u, f);
                tempFiles.put(f.path(), fe);
                if (isProductionFile(fe) && !f.packageName().isEmpty()) {
                    prodPackages.add(f.packageName());
                }
            }
            for (DeclFact d : u.declarations()) {
                DeclEntry entry = new DeclEntry(u, d);
                tempDecls.putIfAbsent(d.key(), entry);
                if (d.ownerKey() != null) {
                    declsByOwner.computeIfAbsent(d.ownerKey(), k -> new ArrayList<>()).add(entry);
                }
                if (isTypeDecl(d.kind())) {
                    for (String sup : d.supertypes()) {
                        implementorsBySuperFq.computeIfAbsent(sup, k -> new TreeSet<>()).add(d.fqName());
                    }
                }
                for (String ov : d.overriddenKeys()) {
                    overridesBySuperKey.computeIfAbsent(ov, k -> new TreeSet<>()).add(d.key());
                }
            }
            for (RefFact r : u.references()) {
                if (r.targetKey() != null) {
                    refsByTarget.computeIfAbsent(r.targetKey(), k -> new ArrayList<>()).add(r);
                    if (r.kind() == RefKind.ANONYMOUS_IMPL) {
                        var anonKey = "<anonymous>@" + r.pos().file() + ":" + r.pos().line() + ":" + r.pos().column();
                        implementorsBySuperFq.computeIfAbsent(r.targetKey(), k -> new TreeSet<>()).add(anonKey);
                    }
                    if ((r.kind() == RefKind.NEW
                            || (r.kind() == RefKind.METHOD_REF && r.targetKey().contains("#<init>(")))
                            && r.targetOwnerFqName() != null && !r.targetOwnerFqName().isEmpty()) {
                        instantiatedTypeFqNames.add(r.targetOwnerFqName());
                    }
                }
                if (r.fromDeclKey() != null) {
                    refsBySourceDecl.computeIfAbsent(r.fromDeclKey(), k -> new ArrayList<>()).add(r);
                }
            }
            for (CallFact c : u.calls()) {
                if (c.targetKey() != null) {
                    callsByTarget.computeIfAbsent(c.targetKey(), k -> new ArrayList<>()).add(c);
                }
                if (c.mockedTypeFqName() != null && !c.mockedTypeFqName().isEmpty()) {
                    mockedTypeFqNames.add(c.mockedTypeFqName());
                }
            }
            for (ClassStructureFact cs : u.classStructures()) {
                classStructuresByKey.putIfAbsent(cs.classKey(), cs);
            }
        }

        // Merge non-Java bytecode implementors (Kotlin/Groovy/Scala subclasses & SAM lambdas)
        for (var e : facts.externalRefs().bytecodeImplementorsBySuperFq().entrySet()) {
            implementorsBySuperFq.computeIfAbsent(e.getKey(), k -> new TreeSet<>()).addAll(e.getValue());
        }

        List<Map.Entry<String, FileEntry>> sortedFiles = new ArrayList<>(tempFiles.entrySet());
        sortedFiles.sort(Map.Entry.comparingByKey());
        Map<String, FileEntry> filesByPath = LinkedHashMap.newLinkedHashMap(sortedFiles.size());
        for (var e : sortedFiles) {
            filesByPath.put(e.getKey(), e.getValue());
        }

        List<Map.Entry<String, DeclEntry>> sortedDecls = new ArrayList<>(tempDecls.entrySet());
        sortedDecls.sort(Map.Entry.comparingByKey());
        Map<String, DeclEntry> declsByKey = LinkedHashMap.newLinkedHashMap(sortedDecls.size());
        List<DeclEntry> prod = new ArrayList<>(sortedDecls.size());
        for (var e : sortedDecls) {
            DeclEntry entry = e.getValue();
            declsByKey.put(e.getKey(), entry);
            if (!entry.unit().isTest()
                    && !entry.decl().isGenerated()
                    && !entry.decl().isSynthetic()) {
                var fe = filesByPath.get(entry.decl().pos().file());
                if (fe == null || isProductionFile(fe)) {
                    prod.add(entry);
                }
            }
        }

        Program p = new Program(
                facts,
                filesByPath,
                declsByKey,
                Collections.unmodifiableList(prod),
                declsByOwner,
                refsByTarget,
                callsByTarget,
                implementorsBySuperFq,
                overridesBySuperKey,
                classStructuresByKey,
                instantiatedTypeFqNames,
                mockedTypeFqNames,
                prodPackages
        );

        // Compute liveness from closed-world entry roots
        p.rootKeys.addAll(UnwiredRoots.computeRoots(p));
        p.computeLiveness(refsBySourceDecl);
        return p;
    }

    private void computeLiveness(Map<String, List<RefFact>> refsBySourceDecl) {
        Deque<String> queue = new ArrayDeque<>(rootKeys);
        liveKeys.addAll(rootKeys);

        while (!queue.isEmpty()) {
            String cur = queue.poll();
            DeclEntry entry = declsByKey.get(cur);
            if (entry != null) {
                DeclFact d = entry.decl();

                // If a member is live, its enclosing owner type is live
                if (d.ownerKey() != null && liveKeys.add(d.ownerKey())) {
                    queue.add(d.ownerKey());
                }

                // If a type is live, keep its constructors used by reflective frameworks or record components,
                // plus any override implementations of its methods and its supertypes.
                if (isTypeDecl(d.kind())) {
                    for (String sup : d.supertypes()) {
                        if (declsByKey.containsKey(sup) && liveKeys.add(sup)) {
                            queue.add(sup);
                        }
                    }
                    var members = declsByOwner.getOrDefault(cur, List.of());
                    // If a live type has fields annotated with framework binding annotations (e.g. Picocli @Option,
                    // JPA @Column, Jackson @JsonProperty, Micronaut @Bindable), keep its no-arg constructor alive.
                    boolean hasFrameworkAnnotatedField = false;
                    boolean hasNativeMethod = false;
                    for (DeclEntry member : members) {
                        DeclFact md = member.decl();
                        if (md.isNative()) {
                            hasNativeMethod = true;
                        }
                        if (!hasFrameworkAnnotatedField && md.kind() == DeclKind.FIELD && !md.annotations().isEmpty()) {
                            for (AnnotationFact a : md.annotations()) {
                                if (!a.fqName().startsWith("java.lang.")
                                        && !a.fqName().startsWith("org.jspecify.")
                                        && !a.fqName().startsWith("org.jetbrains.")
                                        && !a.fqName().startsWith("javax.annotation.")
                                        && !a.fqName().startsWith("jakarta.annotation.")
                                        && !a.fqName().startsWith("lombok.")) {
                                    hasFrameworkAnnotatedField = true;
                                    break;
                                }
                            }
                        }
                    }
                    boolean isConfigHolder = d.isConfigClass() || isNestedInConfigClass(d);
                    boolean hasReflectiveSerializer = entry.unit().hasReflectiveSerializer();
                    // If a live type has annotations, reflective serialization, or JNI native methods, keep its relevant members alive
                    for (DeclEntry member : members) {
                        DeclFact md = member.decl();
                        boolean keepMember = md.isOverride()
                                || md.kind() == DeclKind.RECORD_COMPONENT
                                || md.kind() == DeclKind.ENUM_CONSTANT
                                || (d.kind() == DeclKind.ANNOTATION && md.kind() == DeclKind.METHOD)
                                || (isConfigHolder && md.visibility() == Visibility.PUBLIC
                                        && ((md.kind() == DeclKind.METHOD && md.name().startsWith("set") && md.params().size() == 1)
                                        || (md.kind() == DeclKind.CONSTRUCTOR && md.params().isEmpty())))
                                || (hasFrameworkAnnotatedField && md.kind() == DeclKind.CONSTRUCTOR && md.params().isEmpty())
                                || isStandardObjectOrSerializationMethod(md)
                                || (hasReflectiveSerializer && (md.kind() == DeclKind.FIELD || md.kind() == DeclKind.CONSTRUCTOR))
                                || (hasNativeMethod && md.kind() == DeclKind.FIELD);
                        if (keepMember && liveKeys.add(md.key())) {
                            queue.add(md.key());
                        }
                    }
                }

                // If an interface/superclass method is live, all overrides on live or subclass types are live
                for (String ovKey : overridesBySuperKey.getOrDefault(cur, Set.of())) {
                    if (liveKeys.add(ovKey)) {
                        queue.add(ovKey);
                    }
                }

                // If an override method is live, its super method is live
                for (String supKey : d.overriddenKeys()) {
                    if (declsByKey.containsKey(supKey) && liveKeys.add(supKey)) {
                        queue.add(supKey);
                    }
                }

                // If a supertype is live and has subtypes that are framework/root-created, keep those links;
                // also follow all outgoing references from this declaration
                for (RefFact r : refsBySourceDecl.getOrDefault(cur, List.of())) {
                    String tk = r.targetKey();
                    if (tk != null && declsByKey.containsKey(tk) && liveKeys.add(tk)) {
                        queue.add(tk);
                    }
                    String ownerFq = r.targetOwnerFqName();
                    if (ownerFq != null && declsByKey.containsKey(ownerFq) && liveKeys.add(ownerFq)) {
                        queue.add(ownerFq);
                    }
                }
            }
        }
    }

    public boolean isLive(String declKey) {
        return liveKeys.contains(declKey);
    }

    public boolean isExternalApi(DeclEntry entry) {
        String key = entry.decl().key();
        Boolean cached = externalApiCache.get(key);
        if (cached != null) {
            return cached;
        }
        boolean result = UnwiredRoots.isPublishedApi(this, entry);
        externalApiCache.put(key, result);
        return result;
    }

    public static boolean isProductionFile(FileEntry fe) {
        return !fe.unit().isTest() && !fe.file().isTestFile() && !fe.file().isGenerated();
    }

    public boolean isProductionFile(String path) {
        var fe = filesByPath.get(path);
        return fe == null || isProductionFile(fe);
    }

    public boolean isProductionDecl(DeclEntry entry) {
        if (entry.unit().isTest() || !isProductionFile(entry.decl().pos().file())) {
            return false;
        }
        return !entry.decl().isGenerated() && !entry.decl().isSynthetic();
    }

    public Set<String> supertypeClosure(String startKey) {
        Set<String> cached = supertypeClosureCache.get(startKey);
        if (cached != null) {
            return cached;
        }
        var visited = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        visited.add(startKey);
        queue.add(startKey);
        while (!queue.isEmpty()) {
            var cur = queue.poll();
            var typeEntry = declsByKey.get(cur);
            if (typeEntry == null) continue;
            for (var sup : typeEntry.decl().supertypes()) {
                if (visited.add(sup)) {
                    queue.add(sup);
                }
            }
        }
        Set<String> result = Collections.unmodifiableSet(visited);
        supertypeClosureCache.put(startKey, result);
        return result;
    }

    public static boolean isTypeDecl(DeclKind kind) {
        return switch (kind) {
            case CLASS, INTERFACE, ENUM, RECORD, ANNOTATION -> true;
            default -> false;
        };
    }

    private boolean isNestedInConfigClass(DeclFact d) {
        String ownerKey = d.ownerKey();
        while (ownerKey != null) {
            DeclEntry owner = declsByKey.get(ownerKey);
            if (owner == null) return false;
            if (owner.decl().isConfigClass()) return true;
            ownerKey = owner.decl().ownerKey();
        }
        return false;
    }

    public static boolean isStandardObjectOrSerializationMethod(DeclFact d) {
        if (d.kind() != DeclKind.METHOD) return false;
        return switch (d.name()) {
            case "equals", "hashCode", "toString", "compareTo", "clone",
                    "readResolve", "writeReplace", "readObject", "writeObject", "close" -> true;
            default -> false;
        };
    }

    public static int visibilityRank(Visibility v) {
        return switch (v) {
            case PRIVATE -> 0;
            case PACKAGE -> 1;
            case PROTECTED -> 2;
            case PUBLIC -> 3;
        };
    }

    public static String simpleName(String fq) {
        var dot = fq.lastIndexOf('.');
        return dot >= 0 ? fq.substring(dot + 1) : fq;
    }
}
