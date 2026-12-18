package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.ArrayList;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Reports fields on configuration classes/records ({@code @ConfigurationProperties}, {@code @Value},
 * {@code @ConfigMapping}, etc.) that are populated/bound but never read anywhere in the build.
 */
@UtilityClass
public final class InertConfigFieldRule {
    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var candidates = collectCandidateConfigFields(program);
        if (candidates.isEmpty()) {
            return List.of();
        }

        var findings = new ArrayList<Finding.Item>();
        var propertyRefs = new PropertyAnnotationIndex(program);

        for (var entry : candidates) {
            var d = entry.decl();
            if (program.isExternalApi(entry) || isFieldOrAccessorRead(program, d) || propertyRefs.isReferenced(d)) {
                continue;
            }

            var evidenceOrigin = program.configClassFqNames.contains(d.ownerFqName())
                    ? "declared on config type `" + d.ownerFqName() + "`"
                    : "injected config field on `" + d.ownerFqName() + "`";
            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("config field `" + d.fqName() + "` is populated but never read")
                    .pos(d.pos())
                    .evidence(List.of(evidenceOrigin + " with 0 reads (and 0 calls to its getter) across the build"))
                    .fix("wire `" + d.name() + "` into the behavior it configures, or remove the dead setting")
                    .legitIf("bound for external configuration validation or documentation — suppress with `"
                            + rule.suppression() + "`")
                    .build());
        }
        return List.copyOf(findings);
    }

    private static List<DeclEntry> collectCandidateConfigFields(Program program) {
        var candidates = new ArrayList<DeclEntry>();
        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if ((d.kind() != DeclKind.FIELD && d.kind() != DeclKind.RECORD_COMPONENT)
                    || d.isStatic()
                    || d.ownerFqName() == null) {
                continue;
            }
            if (program.configClassFqNames.contains(d.ownerFqName()) || program.hasConfigFieldAnnotation(d)) {
                candidates.add(entry);
            }
        }
        return candidates;
    }

    private static boolean isFieldOrAccessorRead(Program program, DeclFact field) {
        var ext = program.facts.externalRefs();
        if (ext.bytecodeFields().contains(field.key())) {
            return true;
        }
        var cap = Character.toUpperCase(field.name().charAt(0)) + field.name().substring(1);
        for (var r : program.refsByTarget.getOrDefault(field.key(), List.of())) {
            if (r.kind() == RefKind.READ) {
                // Ignore read inside its own getter if the getter itself is never called
                var from = r.fromDeclKey() != null ? program.declsByKey.get(r.fromDeclKey()) : null;
                if (from != null && isGetterFor(from.decl(), field, cap)) {
                    if (!program.refsByTarget
                                    .getOrDefault(from.decl().key(), List.of())
                                    .isEmpty()
                            || ext.bytecodeMethods().contains(from.decl().key())) {
                        return true;
                    }
                } else {
                    return true;
                }
            }
        }
        // Check record accessor or Lombok getter (`getX()` / `isX()` / `x()`) on the owner AND any supertype
        if (field.ownerKey() != null) {
            var directSuffix = "#" + field.name() + "()";
            var getSuffix = "#get" + cap + "()";
            var isSuffix = "#is" + cap + "()";
            var bytecodeMethods = ext.bytecodeMethods();
            for (var ownerKey : program.supertypeClosure(field.ownerKey())) {
                var directKey = ownerKey + directSuffix;
                var getKey = ownerKey + getSuffix;
                var isKey = ownerKey + isSuffix;
                if (!program.refsByTarget.getOrDefault(directKey, List.of()).isEmpty()
                        || !program.refsByTarget.getOrDefault(getKey, List.of()).isEmpty()
                        || !program.refsByTarget.getOrDefault(isKey, List.of()).isEmpty()
                        || bytecodeMethods.contains(directKey)
                        || bytecodeMethods.contains(getKey)
                        || bytecodeMethods.contains(isKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isGetterFor(DeclFact method, DeclFact field, String cap) {
        if (method.kind() != DeclKind.METHOD || !method.params().isEmpty()) {
            return false;
        }
        return method.name().equals(field.name())
                || method.name().equals("get" + cap)
                || method.name().equals("is" + cap);
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class PropertyAnnotationIndex {
        private final Program program;
        private @Nullable Set<String> referencedPropertyKeys;
        private final Map<String, List<String>> ownerPrefixesCache = new HashMap<>();

        boolean isReferenced(DeclFact field) {
            if (field.ownerKey() == null) {
                return false;
            }
            var refKeys = referencedKeys();
            if (refKeys.isEmpty()) {
                return false;
            }
            var prefixes = ownerPrefixes(field.ownerKey());
            if (prefixes.isEmpty()) {
                return false;
            }
            var normField = normalizeKey(field.name());
            if (normField.isEmpty()) {
                return false;
            }
            for (var prefix : prefixes) {
                if (refKeys.contains(prefix + "." + normField)) {
                    return true;
                }
            }
            return false;
        }

        private Set<String> referencedKeys() {
            if (referencedPropertyKeys != null) {
                return referencedPropertyKeys;
            }
            var propRefAnnos = program.models.config().propertyRefAnnotations();
            if (propRefAnnos.isEmpty()) {
                referencedPropertyKeys = Set.of();
                return referencedPropertyKeys;
            }
            var keys = new HashSet<String>();
            for (var entry : program.declsByKey.values()) {
                for (var a : entry.decl().annotations()) {
                    if (program.annotationMatchesAny(a, propRefAnnos)) {
                        collectAnnotationPropertyKeys(a, keys);
                    }
                }
            }
            referencedPropertyKeys = keys;
            return keys;
        }

        private List<String> ownerPrefixes(String ownerKey) {
            return ownerPrefixesCache.computeIfAbsent(ownerKey, key -> {
                var owner = program.declsByKey.get(key);
                var cfgAnnos = program.models.config().annotations();
                if (owner == null || !program.hasMatchingAnnotation(owner.decl(), cfgAnnos)) {
                    return List.of();
                }
                var list = new ArrayList<String>();
                for (var a : owner.decl().annotations()) {
                    if (program.annotationMatchesAny(a, cfgAnnos)) {
                        for (var arg : a.stringArgs()) {
                            var norm = normalizeKey(arg);
                            if (!norm.isEmpty()) {
                                list.add(norm);
                            }
                        }
                    }
                }
                return list.isEmpty() ? List.of() : list;
            });
        }

        private static void collectAnnotationPropertyKeys(AnnotationFact a, Set<String> out) {
            for (var arg : a.stringArgs()) {
                addNormalizedKey(arg, out);
                extractPlaceholders(arg, out);
            }
            // Handle Spring @ConditionalOnProperty(prefix = "a.b", name = "enabled") cleanly via named attributes
            var attrs = a.attrStrings();
            var prefixes = attrs.getOrDefault("prefix", List.of());
            if (!prefixes.isEmpty()) {
                var names = attrs.getOrDefault("name", List.of());
                var values = attrs.getOrDefault("value", List.of());
                for (var pref : prefixes) {
                    var normPref = normalizeKey(pref);
                    if (normPref.isEmpty()) continue;
                    addPrefixed(normPref, names, out);
                    addPrefixed(normPref, values, out);
                }
            }
        }

        private static void addPrefixed(String normPref, List<String> suffixes, Set<String> out) {
            for (var suffix : suffixes) {
                var normSuffix = normalizeKey(suffix);
                if (!normSuffix.isEmpty()) {
                    out.add(normPref + "." + normSuffix);
                }
            }
        }

        private static void extractPlaceholders(String raw, Set<String> out) {
            var idx = 0;
            while ((idx = raw.indexOf("${", idx)) >= 0) {
                var end = raw.indexOf('}', idx + 2);
                if (end < 0) break;
                var expr = raw.substring(idx + 2, end);
                var colon = expr.indexOf(':');
                addNormalizedKey(colon >= 0 ? expr.substring(0, colon) : expr, out);
                idx = end + 1;
            }
        }

        private static void addNormalizedKey(String raw, Set<String> out) {
            var norm = normalizeKey(raw);
            if (!norm.isEmpty()) {
                out.add(norm);
            }
        }

        private static String normalizeKey(String raw) {
            if (raw == null || raw.isEmpty()) {
                return "";
            }
            var sb = new StringBuilder(raw.length());
            var lastDot = true;
            for (var i = 0; i < raw.length(); i++) {
                var c = raw.charAt(i);
                if (c == '.') {
                    if (!lastDot) {
                        sb.append('.');
                        lastDot = true;
                    }
                } else if (c != '-' && c != '_' && !Character.isWhitespace(c)) {
                    sb.append(Character.toLowerCase(c));
                    lastDot = false;
                }
            }
            if (lastDot && !sb.isEmpty()) {
                sb.setLength(sb.length() - 1);
            }
            return sb.toString();
        }
    }
}
