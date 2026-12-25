package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports copy constructors, {@code copy()} methods and {@code Builder(T from)} constructors that carry over most
 * properties one by one and miss one that production code sets and reads: whoever works on the copy silently gets the
 * default instead.
 */
@UtilityClass
public final class LossyCopyRule {
    private static final int MIN_COPIED = 3;
    private static final double MIN_SHARE = 0.6;
    private static final int MAX_SHOWN = 3;
    private static final List<String> COPY_NAMES = List.of("copy", "clone", "duplicate");

    /** Identity and bookkeeping of the original that a copy is right to start afresh. */
    static final Set<String> FRESH_NAMES = Set.of(
            "created",
            "createdat",
            "hash",
            "hashcode",
            "id",
            "key",
            "lock",
            "logger",
            "parent",
            "uid",
            "uuid",
            "version");

    /** A copying member of {@code target} and the class it copies from, which differs for a builder. */
    private record Copy(DeclFact member, DeclFact target, DeclFact source) {}

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var copy = asCopy(program, entry);
            if (copy == null || !program.isProductionLive(copy.member().key())) {
                continue;
            }
            var touched = touchedKeys(program, copy);
            if (touched == null) {
                continue;
            }
            var copied = 0;
            var missed = new ArrayList<DeclFact>();
            for (var property : properties(program, copy)) {
                if (isTouched(copy, property, touched)) {
                    copied++;
                } else if (!startsAfresh(property)) {
                    missed.add(property);
                }
            }
            if (copied < MIN_COPIED || copied < MIN_SHARE * (copied + missed.size())) {
                continue;
            }
            for (var property : missed) {
                var writes = usesOutside(program, copy, property, true).stream()
                        .filter(w -> isSetFromOutside(program, copy, property, w))
                        .toList();
                var reads = usesOutside(program, copy, property, false);
                if (!writes.isEmpty() && !reads.isEmpty() && !isSetByEveryCaller(program, copy, property)) {
                    findings.add(finding(rule, copy, property, copied, writes, reads));
                }
            }
        }
        findings.addAll(new BuilderCopies(program, rule).find());
        return findings;
    }

    private static @Nullable Copy asCopy(Program program, DeclEntry entry) {
        var d = entry.decl();
        var owner = d.ownerKey() == null ? null : program.declsByKey.get(d.ownerKey());
        if (owner == null || d.isSynthetic() || owner.decl().kind() != DeclKind.CLASS) {
            return null;
        }
        var target = owner.decl();
        if (d.kind() == DeclKind.CONSTRUCTOR && d.params().size() == 1) {
            var source = program.declsByKey.get(d.params().getFirst().type().fqName());
            if (source != null && (source.decl().key().equals(target.key()) || isBuilderOf(target, source.decl()))) {
                return new Copy(d, target, source.decl());
            }
            return null;
        }
        if (d.kind() != DeclKind.METHOD || d.returnType() == null || !hasCopyName(d.name())) {
            return null;
        }
        var takesSource =
                d.params().size() == 1 && d.params().getFirst().type().fqName().equals(target.fqName());
        var returnsTarget = d.returnType().fqName().equals(target.fqName());
        if (delegatesToCopyConstructor(program, d, target)) {
            return null; // the constructor is the copy, and is reported itself
        }
        return returnsTarget && (d.isStatic() ? takesSource : d.params().isEmpty())
                ? new Copy(d, target, target)
                : null;
    }

    private static boolean delegatesToCopyConstructor(Program program, DeclFact method, DeclFact target) {
        var constructor = target.key() + "#<init>(" + target.fqName() + ")";
        return program.refsFrom(method.key()).stream()
                .anyMatch(r -> r.targetKey().equals(constructor));
    }

    private static boolean isBuilderOf(DeclFact target, DeclFact source) {
        return target.name().endsWith("Builder") && source.key().equals(target.ownerKey());
    }

    private static boolean hasCopyName(String name) {
        var lower = name.toLowerCase(Locale.ROOT);
        return COPY_NAMES.stream().anyMatch(lower::startsWith)
                && !lower.contains("without")
                && !lower.contains("except")
                && !lower.contains("shallow")
                && !lower.contains("partial");
    }

    /**
     * Everything the copying member mentions, directly or through methods of the two classes, or nothing if it hands
     * the original as a whole to somebody who may copy the rest ({@code super.clone()}, a mapper).
     */
    private static @Nullable Set<String> touchedKeys(Program program, Copy copy) {
        var touched = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        queue.add(copy.member().key());
        while (!queue.isEmpty()) {
            for (var ref : program.refsFrom(queue.remove())) {
                var isSource = ref.targetKey().equals(copy.source().key());
                if ((ref.kind() == RefKind.WHOLE_VALUE && isSource)
                        || ref.targetKey().endsWith("#clone()")
                        || ref.kind() == RefKind.METHOD_REF) {
                    return null;
                }
                var isOwn = ref.targetOwnerFqName().equals(copy.target().fqName())
                        || ref.targetOwnerFqName().equals(copy.source().fqName());
                if (isOwn && touched.add(ref.targetKey()) && program.declsByKey.containsKey(ref.targetKey())) {
                    queue.add(ref.targetKey());
                }
            }
        }
        return touched;
    }

    /** The fields the copy could carry over: all of the class, or for a builder those the built class has too. */
    private static List<DeclFact> properties(Program program, Copy copy) {
        var sourceNames = new TreeSet<String>();
        for (var member : program.declsByOwner.getOrDefault(copy.source().key(), List.of())) {
            var kind = member.decl().kind();
            if (kind == DeclKind.FIELD || kind == DeclKind.RECORD_COMPONENT) {
                sourceNames.add(member.decl().name());
            }
        }
        var structure = program.classStructuresByKey.get(copy.target().key());
        var properties = new ArrayList<DeclFact>();
        for (var member : program.declsByOwner.getOrDefault(copy.target().key(), List.of())) {
            var d = member.decl();
            if (d.kind() != DeclKind.FIELD || d.isStatic() || !sourceNames.contains(d.name())) {
                continue;
            }
            var isTransient = structure != null
                    && structure.instanceFields().stream().anyMatch(f -> f.key().equals(d.key()) && f.isTransient());
            if (!isTransient) {
                properties.add(d);
            }
        }
        return properties;
    }

    private static boolean isTouched(Copy copy, DeclFact property, Set<String> touched) {
        var name = property.name();
        var capitalized = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (var key : touched) {
            var hash = key.indexOf('#');
            var end = key.indexOf('(');
            var member = key.substring(hash + 1, end < 0 ? key.length() : end);
            if (member.equals(name)
                    || member.equals("get" + capitalized)
                    || member.equals("is" + capitalized)
                    || member.equals("set" + capitalized)
                    || member.equals("with" + capitalized)) {
                return true;
            }
        }
        return copy.member().name().endsWith(capitalized);
    }

    private static boolean startsAfresh(DeclFact property) {
        return property.isFinal()
                || !property.initializerPure()
                || !property.annotations().isEmpty()
                || FRESH_NAMES.contains(property.name().toLowerCase(Locale.ROOT));
    }

    /** Live production writes or reads of the property, or of the one it stands for in the built class. */
    private static List<RefFact> usesOutside(Program program, Copy copy, DeclFact property, boolean writes) {
        var uses = new ArrayList<RefFact>();
        for (var owner :
                new TreeSet<>(List.of(copy.source().key(), copy.target().key()))) {
            for (var ref : program.refsByTarget.getOrDefault(owner + "#" + property.name(), List.of())) {
                var isWrite = ref.kind() == RefKind.WRITE || ref.kind() == RefKind.ALIAS_WRITE;
                if ((writes ? isWrite : ref.kind() == RefKind.READ)
                        && !copy.member().key().equals(ref.fromDeclKey())
                        && program.isLiveProduction(ref)) {
                    uses.add(ref);
                }
            }
        }
        return uses;
    }

    /** A setter or another class writes it; what the class works out for itself, a copy works out again. */
    private static boolean isSetFromOutside(Program program, Copy copy, DeclFact property, RefFact write) {
        var writer = write.fromDeclKey() == null ? null : program.declsByKey.get(write.fromDeclKey());
        if (writer == null) {
            return false;
        }
        if (!program.topLevelOwner(writer.decl().key())
                .equals(program.topLevelOwner(copy.target().key()))) {
            return true;
        }
        var name = writer.decl().name().toLowerCase(Locale.ROOT);
        var bare = property.name().toLowerCase(Locale.ROOT);
        return !writer.decl().params().isEmpty()
                && (name.equals(bare) || name.equals("set" + bare) || name.equals("with" + bare));
    }

    /** Every production caller sets the property itself once it has the copy. */
    private static boolean isSetByEveryCaller(Program program, Copy copy, DeclFact property) {
        var calls = program.refsByTarget.getOrDefault(copy.member().key(), List.of()).stream()
                .filter(program::isLiveProduction)
                .toList();
        return !calls.isEmpty() && calls.stream().allMatch(call -> isSetAfter(program, copy, property, call));
    }

    private static boolean isSetAfter(Program program, Copy copy, DeclFact property, RefFact call) {
        if (call.fromDeclKey() == null) {
            return false;
        }
        var name = property.name();
        var prefix = copy.target().key() + "#";
        var setter = prefix + "set" + Character.toUpperCase(name.charAt(0)) + name.substring(1) + "(";
        for (var ref : program.refsFrom(call.fromDeclKey())) {
            var sets = ref.targetKey().startsWith(setter)
                    || ref.targetKey().startsWith(prefix + name + "(")
                    || (ref.targetKey().equals(property.key()) && ref.kind() != RefKind.READ);
            if (sets && ref.pos().compareTo(call.pos()) > 0) {
                return true;
            }
        }
        return false;
    }

    private static Finding.Item finding(
            Rules.Rule rule, Copy copy, DeclFact property, int copied, List<RefFact> writes, List<RefFact> reads) {
        var member = copy.member();
        var what = member.kind() == DeclKind.CONSTRUCTOR ? "copy constructor `" : "`";
        return Finding.Item.builder()
                .rule(rule)
                .key(member.key() + "#" + property.name())
                .message(what + member.fqName() + "` copies " + copied + " properties of `"
                        + copy.source().name() + "` but not `" + property.name() + "`")
                .pos(member.pos())
                .evidence(List.of(
                        "`" + property.name() + "` is set at " + Locations.of(writes, MAX_SHOWN),
                        "and read at " + Locations.of(reads, MAX_SHOWN) + ", where a copy has the default"))
                .fix("copy `" + property.name() + "` too, or say in a comment why a copy starts without it")
                .legitIf("a copy is meant to start without it — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
