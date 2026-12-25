package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/// Reports queries for one page that load the whole table, since they also fetch a collection.
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class InMemoryPagingRule {
    private static final String PAGEABLE = "org.springframework.data.domain.Pageable";
    /// `from Order o`, `join o.items i`, `left join fetch i.tags`.
    private static final Pattern SOURCE = Pattern.compile(
            "\\b(from|join)\\s+(fetch\\s+)?([\\w.]+)(?:\\s+(?:as\\s+)?(\\w+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD = Pattern.compile("[A-Z]\\w*");

    private final Program program;
    private final Rules.Rule rule;
    private final Map<String, DeclFact> entities = new TreeMap<>();

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var check = new InMemoryPagingRule(program, rule);
        for (var entry : program.prodDecls) {
            if (entry.decl().annotations().stream().anyMatch(a -> a.fqName().endsWith(".persistence.Entity"))) {
                check.entities.put(entry.decl().name(), entry.decl());
            }
        }
        var findings = new ArrayList<Finding.Item>();
        for (var entry : program.prodDecls) {
            var method = entry.decl();
            if (method.kind() == DeclKind.METHOD
                    && method.params().stream().anyMatch(p -> p.type().fqName().equals(PAGEABLE))) {
                var fetched = check.fetchedCollection(method);
                if (fetched != null) {
                    findings.add(check.finding(method, fetched));
                }
            }
        }
        return findings;
    }

    private @Nullable DeclFact fetchedCollection(DeclFact method) {
        for (var annotation : method.annotations()) {
            if (annotation.fqName().equals("org.springframework.data.jpa.repository.Query")
                    && annotation.settings().stream()
                            .noneMatch(s -> s.replace(" ", "").equals("nativeQuery=true"))) {
                for (var query : annotation.attrStrings().getOrDefault("value", List.of())) {
                    var found = fetchedBy(query);
                    if (found != null) {
                        return found;
                    }
                }
            }
            if (annotation.fqName().equals("org.springframework.data.jpa.repository.EntityGraph")) {
                var entity = returned(method);
                for (var path : annotation.attrStrings().getOrDefault("attributePaths", List.of())) {
                    var found = entity == null ? null : collectionAt(entity, path);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    private @Nullable DeclFact returned(DeclFact method) {
        var words = WORD.matcher(
                method.returnType() == null ? "" : method.returnType().rawText());
        while (words.find()) {
            var entity = entities.get(words.group());
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    private @Nullable DeclFact fetchedBy(String query) {
        var byAlias = new TreeMap<String, DeclFact>();
        var sources = SOURCE.matcher(query);
        while (sources.find()) {
            var path = sources.group(3);
            var dot = path.indexOf('.');
            DeclFact type;
            if (dot < 0) {
                type = entities.get(path);
            } else {
                var from = byAlias.get(path.substring(0, dot));
                if (from == null) {
                    continue;
                }
                var collection = collectionAt(from, path.substring(dot + 1));
                if (sources.group(2) != null && collection != null) {
                    return collection;
                }
                type = typeAt(from, path.substring(dot + 1));
            }
            if (type != null && sources.group(4) != null) {
                byAlias.put(sources.group(4), type);
            }
        }
        return null;
    }

    /// The first relation to many on a path such as `customer.orders`, or null.
    private @Nullable DeclFact collectionAt(DeclFact entity, String path) {
        DeclFact type = entity;
        for (var name : path.split("\\.", -1)) {
            var field = type == null ? null : field(type, name);
            if (field == null) {
                return null;
            }
            if (field.annotations().stream().anyMatch(a -> LazyRelations.TO_MANY.contains(a.simpleName()))) {
                return field;
            }
            type = typeOf(field);
        }
        return null;
    }

    private @Nullable DeclFact typeAt(DeclFact entity, String path) {
        DeclFact type = entity;
        for (var name : path.split("\\.", -1)) {
            var field = type == null ? null : field(type, name);
            type = field == null ? null : typeOf(field);
        }
        return type;
    }

    private @Nullable DeclFact typeOf(DeclFact field) {
        var words =
                WORD.matcher(field.fieldType() == null ? "" : field.fieldType().rawText());
        DeclFact found = null;
        while (words.find()) {
            found = entities.getOrDefault(words.group(), found);
        }
        return found;
    }

    private @Nullable DeclFact field(DeclFact type, String name) {
        for (var owner : program.flow().program().supertypes(type.key())) {
            for (var member : program.declsByOwner.getOrDefault(owner, List.of())) {
                if (member.decl().kind() == DeclKind.FIELD
                        && member.decl().name().equals(name)) {
                    return member.decl();
                }
            }
        }
        return null;
    }

    private Finding.Item finding(DeclFact method, DeclFact collection) {
        return Finding.Item.builder()
                .rule(rule)
                .key(method.key())
                .message("`" + method.name() + "` loads all rows into memory and picks the page there")
                .pos(method.pos())
                .evidence(List.of(
                        "the query fetches `" + collection.name() + "`, a relation to many ("
                                + collection.pos().location() + ")",
                        "one entity then takes several rows, so Hibernate cannot limit them in the database"))
                .fix(
                        "load the ids of the page first, then fetch these with `where id in :ids`; or set `@BatchSize` on `"
                                + collection.name() + "` and leave the fetch out")
                .legitIf("the table stays small — suppress with `" + rule.suppression() + "`")
                .build();
    }
}
