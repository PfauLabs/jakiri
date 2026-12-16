package io.github.onemorelint.jakiri.core;

import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic, sorted whole-program index built from {@link ProgramFacts}.
 * Every map and set uses {@link TreeMap}/{@link TreeSet} for byte-identical ordering.
 */
public final class Program {
    public record DeclEntry(UnitFacts unit, DeclFact decl) {}

    public record FileEntry(UnitFacts unit, FileFact file) {}

    public final ProgramFacts facts;
    public final Map<String, DeclEntry> declsByKey = new TreeMap<>();
    public final Map<String, List<DeclEntry>> declsByOwner = new TreeMap<>();
    public final Map<String, FileEntry> filesByPath = new TreeMap<>();
    public final Map<String, List<RefFact>> refsByTarget = new TreeMap<>();
    public final Map<String, List<CallFact>> callsByTarget = new TreeMap<>();
    public final Map<String, Set<String>> implementorsBySuperFq = new TreeMap<>();
    public final Map<String, Set<String>> overridesBySuperKey = new TreeMap<>();
    public final Set<String> mockedTypeFqNames = new TreeSet<>();
    public final Set<String> allProdPackages = new TreeSet<>();
    private final Set<String> liveKeys = new TreeSet<>();
    public final Set<String> rootKeys = new TreeSet<>();

    private Program(ProgramFacts facts) {
        this.facts = facts;
    }

    public static Program build(ProgramFacts facts) {
        Program p = new Program(facts);
        Map<String, List<RefFact>> refsBySourceDecl = new TreeMap<>();

        for (UnitFacts u : facts.units()) {
            for (FileFact f : u.files()) {
                p.filesByPath.put(f.path(), new FileEntry(u, f));
                if (!u.isTest() && !f.isTestFile() && !f.isGenerated() && !f.packageName().isEmpty()) {
                    p.allProdPackages.add(f.packageName());
                }
            }
            for (DeclFact d : u.declarations()) {
                DeclEntry entry = new DeclEntry(u, d);
                p.declsByKey.putIfAbsent(d.key(), entry);
                if (d.ownerKey() != null) {
                    p.declsByOwner.computeIfAbsent(d.ownerKey(), k -> new ArrayList<>()).add(entry);
                }
                if (isTypeDecl(d.kind())) {
                    for (String sup : d.supertypes()) {
                        p.implementorsBySuperFq.computeIfAbsent(sup, k -> new TreeSet<>()).add(d.fqName());
                    }
                }
                for (String ov : d.overriddenKeys()) {
                    p.overridesBySuperKey.computeIfAbsent(ov, k -> new TreeSet<>()).add(d.key());
                }
            }
            for (RefFact r : u.references()) {
                if (r.targetKey() != null) {
                    p.refsByTarget.computeIfAbsent(r.targetKey(), k -> new ArrayList<>()).add(r);
                    if (r.kind() == RefKind.ANONYMOUS_IMPL) {
                        var anonKey = "<anonymous>@" + r.pos().file() + ":" + r.pos().line() + ":" + r.pos().column();
                        p.implementorsBySuperFq.computeIfAbsent(r.targetKey(), k -> new TreeSet<>()).add(anonKey);
                    }
                }
                if (r.fromDeclKey() != null) {
                    refsBySourceDecl.computeIfAbsent(r.fromDeclKey(), k -> new ArrayList<>()).add(r);
                }
            }
            for (CallFact c : u.calls()) {
                if (c.targetKey() != null) {
                    p.callsByTarget.computeIfAbsent(c.targetKey(), k -> new ArrayList<>()).add(c);
                }
                if (c.mockedTypeFqName() != null && !c.mockedTypeFqName().isEmpty()) {
                    p.mockedTypeFqNames.add(c.mockedTypeFqName());
                }
            }
        }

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
                    // If a live type has fields annotated with framework binding annotations (e.g. Picocli @Option,
                    // JPA @Column, Jackson @JsonProperty, Micronaut @Bindable), keep its no-arg constructor alive.
                    boolean hasFrameworkAnnotatedField = false;
                    for (DeclEntry member : declsByOwner.getOrDefault(cur, List.of())) {
                        DeclFact md = member.decl();
                        if (md.kind() == DeclKind.FIELD && !md.annotations().isEmpty()) {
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
                    // If a live type has annotations or reflective serialization, keep its fields/record components/no-arg ctor
                    for (DeclEntry member : declsByOwner.getOrDefault(cur, List.of())) {
                        DeclFact md = member.decl();
                        if (md.isOverride() || md.kind() == DeclKind.RECORD_COMPONENT
                                || md.kind() == DeclKind.ENUM_CONSTANT
                                || (d.kind() == DeclKind.ANNOTATION && md.kind() == DeclKind.METHOD)) {
                            if (liveKeys.add(md.key())) {
                                queue.add(md.key());
                            }
                        }
                        if (isConfigHolder && md.visibility() == Visibility.PUBLIC
                                && ((md.kind() == DeclKind.METHOD && md.name().startsWith("set") && md.params().size() == 1)
                                || (md.kind() == DeclKind.CONSTRUCTOR && md.params().isEmpty()))) {
                            if (liveKeys.add(md.key())) {
                                queue.add(md.key());
                            }
                        }
                        if (hasFrameworkAnnotatedField && md.kind() == DeclKind.CONSTRUCTOR && md.params().isEmpty()) {
                            if (liveKeys.add(md.key())) {
                                queue.add(md.key());
                            }
                        }
                        // Standard Java contract methods (equals, hashCode, toString, compareTo, readResolve, writeReplace)
                        if (isStandardObjectOrSerializationMethod(md)) {
                            if (liveKeys.add(md.key())) {
                                queue.add(md.key());
                            }
                        }
                        if (entry.unit().hasReflectiveSerializer()
                                && (md.kind() == DeclKind.FIELD || md.kind() == DeclKind.CONSTRUCTOR)) {
                            if (liveKeys.add(md.key())) {
                                queue.add(md.key());
                            }
                        }
                        // JNI native methods keep fields of their owner type alive
                        if (md.isNative()) {
                            for (DeclEntry sibling : declsByOwner.getOrDefault(cur, List.of())) {
                                if (sibling.decl().kind() == DeclKind.FIELD && liveKeys.add(sibling.decl().key())) {
                                    queue.add(sibling.decl().key());
                                }
                            }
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
        return UnwiredRoots.isPublishedApi(this, entry);
    }

    public boolean isProductionDecl(DeclEntry entry) {
        if (entry.unit().isTest()) return false;
        FileEntry fe = filesByPath.get(entry.decl().pos().file());
        if (fe != null && (fe.file().isTestFile() || fe.file().isGenerated())) {
            return false;
        }
        return !entry.decl().isGenerated() && !entry.decl().isSynthetic();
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
