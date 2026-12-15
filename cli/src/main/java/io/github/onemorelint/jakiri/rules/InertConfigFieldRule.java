package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Program.DeclEntry;
import io.github.onemorelint.jakiri.core.Program.RefEntry;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reports fields on configuration classes/records ({@code @ConfigurationProperties}, {@code @Value},
 * {@code @ConfigMapping}, etc.) that are populated/bound but never read anywhere in the build.
 */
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

    private InertConfigFieldRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("inert-config-field");
        List<Finding.Item> findings = new ArrayList<>();
        Set<String> referencedPropertyKeys = collectReferencedPropertyKeys(program);

        for (DeclEntry entry : program.declsByKey.values()) {
            if (!program.isProductionDecl(entry)) {
                continue;
            }
            DeclFact d = entry.decl();
            if (d.kind() != DeclKind.FIELD && d.kind() != DeclKind.RECORD_COMPONENT) {
                continue;
            }
            if (d.isStatic()) {
                continue;
            }
            boolean isValueAnnotated = d.annotations().stream().anyMatch(a ->
                    a.fqName().equals("org.springframework.beans.factory.annotation.Value")
                            || a.fqName().equals("io.micronaut.context.annotation.Value")
                            || a.fqName().equals("org.eclipse.microprofile.config.inject.ConfigProperty"));
            boolean inConfigClass = d.ownerFqName() != null
                    && entry.unit().configClassFqNames().contains(d.ownerFqName());

            if (!isValueAnnotated && !inConfigClass) {
                continue;
            }
            if (program.isExternalApi(entry)) {
                continue;
            }

            // Check direct reads of the field, getter/accessor calls (including via super-interfaces),
            // and framework conditional-property annotations (@Requires, @ConditionalOnProperty, etc.).
            if (isFieldOrAccessorRead(program, d) || isReferencedByPropertyAnnotation(program, d, referencedPropertyKeys)) {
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
        for (RefEntry re : program.refsByTarget.getOrDefault(field.key(), List.of())) {
            if (re.ref().kind() == RefKind.READ) {
                // Ignore read inside its own getter if the getter itself is never called
                DeclEntry from = re.ref().fromDeclKey() != null ? program.declsByKey.get(re.ref().fromDeclKey()) : null;
                if (from != null && isGetterFor(from.decl(), field)) {
                    if (!program.refsByTarget.getOrDefault(from.decl().key(), List.of()).isEmpty()) {
                        return true;
                    }
                } else {
                    return true;
                }
            }
        }
        // Check record accessor or Lombok getter (`getX()` / `isX()` / `x()`) on the owner AND any supertype
        if (field.ownerKey() != null) {
            String cap = Character.toUpperCase(field.name().charAt(0)) + field.name().substring(1);
            var ownersToCheck = new TreeSet<String>();
            var queue = new ArrayDeque<String>();
            ownersToCheck.add(field.ownerKey());
            queue.add(field.ownerKey());
            while (!queue.isEmpty()) {
                var cur = queue.poll();
                var curEntry = program.declsByKey.get(cur);
                if (curEntry == null) continue;
                for (var sup : curEntry.decl().supertypes()) {
                    if (ownersToCheck.add(sup)) {
                        queue.add(sup);
                    }
                }
            }
            for (var ownerKey : ownersToCheck) {
                List<String> candidateAccessors = List.of(
                        ownerKey + "#" + field.name() + "()",
                        ownerKey + "#get" + cap + "()",
                        ownerKey + "#is" + cap + "()"
                );
                for (String acc : candidateAccessors) {
                    if (!program.refsByTarget.getOrDefault(acc, List.of()).isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Set<String> collectReferencedPropertyKeys(Program program) {
        var keys = new TreeSet<String>();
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

    private static boolean isReferencedByPropertyAnnotation(Program program, DeclFact field, Set<String> refKeys) {
        if (refKeys.isEmpty() || field.ownerKey() == null) return false;
        var owner = program.declsByKey.get(field.ownerKey());
        if (owner == null) return false;
        var prefixes = new ArrayList<String>();
        for (var a : owner.decl().annotations()) {
            if (a.simpleName().equals("ConfigurationProperties") || a.simpleName().equals("ConfigMapping")) {
                for (var arg : a.stringArgs()) {
                    if (!arg.isEmpty()) prefixes.add(arg.toLowerCase(Locale.ROOT));
                }
            }
        }
        var lowerName = field.name().toLowerCase(Locale.ROOT);
        var kebabName = toKebabCase(field.name());
        for (var prefix : prefixes) {
            var fullCamel = prefix + "." + lowerName;
            var fullKebab = prefix + "." + kebabName;
            for (var rk : refKeys) {
                if (rk.equals(fullCamel) || rk.equals(fullKebab)
                        || rk.contains(fullCamel) || rk.contains(fullKebab)) {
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

    private static boolean isGetterFor(DeclFact method, DeclFact field) {
        if (method.kind() != DeclKind.METHOD || !method.params().isEmpty()) {
            return false;
        }
        String cap = Character.toUpperCase(field.name().charAt(0)) + field.name().substring(1);
        return method.name().equals(field.name())
                || method.name().equals("get" + cap)
                || method.name().equals("is" + cap);
    }
}
