package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Program.DeclEntry;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/**
 * Reports fields on configuration classes/records ({@code @ConfigurationProperties}, {@code @Value},
 * {@code @ConfigMapping}, etc.) that are populated/bound but never read anywhere in the build.
 */
@UtilityClass
public final class InertConfigFieldRule {
    private static final Set<String> PROPERTY_REF_ANNOTATIONS = Set.of(
            "io.micronaut.context.annotation.Requires",
            "org.springframework.boot.autoconfigure.condition.ConditionalOnProperty",
            "org.springframework.beans.factory.annotation.Value",
            "io.micronaut.context.annotation.Value",
            "io.micronaut.context.annotation.Property",
            "org.eclipse.microprofile.config.inject.ConfigProperty",
            "io.micronaut.scheduling.annotation.Scheduled",
            "org.springframework.scheduling.annotation.Scheduled"
    );


    public static List<Finding.Item> check(Program program) {
        Set<String> configClasses = new TreeSet<>();
        for (UnitFacts u : program.facts.units()) {
            if (!u.isTest() && !u.configClassFqNames().isEmpty()) {
                configClasses.addAll(u.configClassFqNames());
            }
        }
        if (configClasses.isEmpty()) {
            return List.of();
        }

        List<DeclEntry> candidates = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        for (String cfgFq : configClasses) {
            List<DeclEntry> members = program.declsByOwner.get(cfgFq);
            if (members == null) continue;
            for (DeclEntry entry : members) {
                if (!program.isProductionDecl(entry)) continue;
                DeclFact d = entry.decl();
                if (d.kind() != DeclKind.FIELD && d.kind() != DeclKind.RECORD_COMPONENT) continue;
                if (d.isStatic()) continue;
                if (d.ownerFqName() == null || !entry.unit().configClassFqNames().contains(d.ownerFqName())) continue;
                if (!entry.equals(program.declsByKey.get(d.key())) || !seenKeys.add(d.key())) continue;
                candidates.add(entry);
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        candidates.sort(Comparator.comparing(e -> e.decl().key()));

        Rules.Rule rule = Rules.require("inert-config-field");
        List<Finding.Item> findings = new ArrayList<>();
        Set<String> referencedPropertyKeys = null;
        Map<String, List<String>> ownerPrefixesCache = new HashMap<>();

        for (DeclEntry entry : candidates) {
            DeclFact d = entry.decl();
            if (program.isExternalApi(entry)) {
                continue;
            }

            // Check direct reads of the field, getter/accessor calls (including via super-interfaces),
            // and framework conditional-property annotations (@Requires, @ConditionalOnProperty, etc.).
            if (isFieldOrAccessorRead(program, d)) {
                continue;
            }
            if (referencedPropertyKeys == null) {
                referencedPropertyKeys = collectReferencedPropertyKeys(program);
            }
            if (isReferencedByPropertyAnnotation(program, d, referencedPropertyKeys, ownerPrefixesCache)) {
                continue;
            }

            findings.add(new Finding.Item(
                    rule,
                    d.key(),
                    "config field `" + d.fqName() + "` is populated but never read",
                    d.pos(),
                    List.of(
                            "declared on config type `" + d.ownerFqName() + "` with 0 reads (and 0 calls to its getter) across the build"
                    ),
                    "wire `" + d.name() + "` into the behavior it configures, or remove the dead setting",
                    "bound for external configuration validation or documentation — suppress with `" + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }

    private static boolean isFieldOrAccessorRead(Program program, DeclFact field) {
        var ext = program.facts.externalRefs();
        if (ext.bytecodeFields().contains(field.key())) {
            return true;
        }
        String cap = Character.toUpperCase(field.name().charAt(0)) + field.name().substring(1);
        for (RefFact r : program.refsByTarget.getOrDefault(field.key(), List.of())) {
            if (r.kind() == RefKind.READ) {
                // Ignore read inside its own getter if the getter itself is never called
                DeclEntry from = r.fromDeclKey() != null ? program.declsByKey.get(r.fromDeclKey()) : null;
                if (from != null && isGetterFor(from.decl(), field, cap)) {
                    if (!program.refsByTarget.getOrDefault(from.decl().key(), List.of()).isEmpty()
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
            String directSuffix = "#" + field.name() + "()";
            String getSuffix = "#get" + cap + "()";
            String isSuffix = "#is" + cap + "()";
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

    private static Set<String> collectReferencedPropertyKeys(Program program) {
        var keys = new HashSet<String>();
        for (var entry : program.declsByKey.values()) {
            for (var a : entry.decl().annotations()) {
                if (PROPERTY_REF_ANNOTATIONS.contains(a.fqName())) {
                    var args = a.stringArgs();
                    for (var arg : args) {
                        keys.add(arg.toLowerCase(Locale.ROOT));
                    }
                    // Handle Spring @ConditionalOnProperty(prefix = "a.b", name = "enabled")
                    if (args.size() >= 2) {
                        for (var i = 0; i < args.size(); i++) {
                            var pref = args.get(i).toLowerCase(Locale.ROOT);
                            if (!pref.contains(".")) continue;
                            for (var j = 0; j < args.size(); j++) {
                                if (i == j) continue;
                                var name = args.get(j).toLowerCase(Locale.ROOT);
                                if (!name.isEmpty()) {
                                    keys.add(pref + "." + name);
                                }
                            }
                        }
                    }
                }
            }
        }
        return keys;
    }

    private static boolean isReferencedByPropertyAnnotation(
            Program program,
            DeclFact field,
            Set<String> refKeys,
            Map<String, List<String>> ownerPrefixesCache
    ) {
        if (refKeys.isEmpty() || field.ownerKey() == null) return false;
        var prefixes = ownerPrefixesCache.computeIfAbsent(field.ownerKey(), ownerKey -> {
            var owner = program.declsByKey.get(ownerKey);
            if (owner == null) return List.of();
            var list = new ArrayList<String>();
            for (var a : owner.decl().annotations()) {
                if (a.simpleName().equals("ConfigurationProperties") || a.simpleName().equals("ConfigMapping")) {
                    for (var arg : a.stringArgs()) {
                        if (!arg.isEmpty()) list.add(arg.toLowerCase(Locale.ROOT));
                    }
                }
            }
            return list.isEmpty() ? List.of() : list;
        });
        if (prefixes.isEmpty()) return false;
        var lowerName = field.name().toLowerCase(Locale.ROOT);
        var kebabName = toKebabCase(field.name());
        for (var prefix : prefixes) {
            var fullCamel = prefix + "." + lowerName;
            var fullKebab = prefix + "." + kebabName;
            for (var rk : refKeys) {
                if (rk.contains(fullCamel) || rk.contains(fullKebab)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String toKebabCase(String s) {
        var sb = new StringBuilder(s.length() + 4);
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (Character.isUpperCase(c) && i > 0) {
                sb.append('-').append(Character.toLowerCase(c));
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static boolean isGetterFor(DeclFact method, DeclFact field, String cap) {
        if (method.kind() != DeclKind.METHOD || !method.params().isEmpty()) {
            return false;
        }
        return method.name().equals(field.name())
                || method.name().equals("get" + cap)
                || method.name().equals("is" + cap);
    }
}
