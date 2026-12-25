package io.pfaulabs.jakiri.rules.bugs;

import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.core.Components;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.TypeFact;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// What the handlers of requests return, and which fields of it end up in the JSON.
public final class JsonTypes {
    private static final Pattern WORD = Pattern.compile("[A-Z]\\w*");
    private static final Set<String> HIDES =
            Set.of("JsonIgnore", "JsonbTransient", "XmlTransient", "JsonBackReference", "Transient");

    private final Program program;
    /// The classes of the program by their simple names.
    private final Map<String, List<DeclFact>> bySimpleName = new TreeMap<>();

    /// A handler, and a class of the program in what it returns.
    public record Response(DeclFact handler, DeclFact type) {}

    public JsonTypes(Program program) {
        this.program = program;
        for (var entry : program.prodDecls) {
            if (entry.decl().kind() == DeclKind.CLASS || entry.decl().kind() == DeclKind.RECORD) {
                bySimpleName
                        .computeIfAbsent(entry.decl().name(), k -> new ArrayList<>())
                        .add(entry.decl());
            }
        }
    }

    public List<Response> responses() {
        var result = new ArrayList<Response>();
        for (var entry : program.prodDecls) {
            var handler = entry.decl();
            if (handler.kind() == DeclKind.METHOD && Components.isHandler(handler) && isData(handler)) {
                typesIn(handler.returnType()).forEach(t -> result.add(new Response(handler, t)));
            }
        }
        return result;
    }

    /// The classes of the program that a type names, itself or as an argument: `Post` in `List<Post>`.
    public List<DeclFact> typesIn(@Nullable TypeFact type) {
        var result = new ArrayList<DeclFact>();
        var words = WORD.matcher(type == null ? "" : type.rawText());
        while (words.find()) {
            var types = bySimpleName.getOrDefault(words.group(), List.of());
            if (types.size() == 1) {
                result.add(types.get(0));
            }
        }
        return result;
    }

    /// Whether the returned object becomes JSON, rather than the name of a page.
    private boolean isData(DeclFact handler) {
        var entry = handler.ownerKey() == null ? null : program.declsByKey.get(handler.ownerKey());
        return entry != null
                && (has(handler, "ResponseBody")
                        || entry.decl().annotations().stream()
                                .anyMatch(a -> Set.of("RestController", "ResponseBody", "Path")
                                                .contains(a.simpleName())
                                        || a.metaAnnotationFqNames().stream()
                                                .anyMatch(m -> m.endsWith(".ResponseBody"))));
    }

    private static boolean has(DeclFact declaration, String annotation) {
        return declaration.annotations().stream().anyMatch(a -> a.simpleName().equals(annotation));
    }

    /// Whether the field has a getter, and neither of them says that it stays out.
    public boolean isWritten(DeclFact type, DeclFact field) {
        if (field.annotations().stream().anyMatch(JsonTypes::hides)) {
            return false;
        }
        if (type.kind() == DeclKind.RECORD) {
            return true;
        }
        for (var member : program.declsByOwner.getOrDefault(type.key(), List.of())) {
            var getter = member.decl();
            if (getter.kind() == DeclKind.METHOD
                    && getter.params().isEmpty()
                    && getter.name().startsWith("get")
                    && CodeFlow.propertyOf(getter.name()).equals(CodeFlow.propertyOf(field.name()))) {
                return getter.annotations().stream().noneMatch(JsonTypes::hides);
            }
        }
        return type.annotations().stream()
                .anyMatch(a -> Set.of("Data", "Getter", "Value").contains(a.simpleName()));
    }

    private static boolean hides(AnnotationFact annotation) {
        return HIDES.contains(annotation.simpleName())
                || annotation.settings().stream()
                        .anyMatch(s ->
                                s.contains("WRITE_ONLY") || s.replace(" ", "").equals("serialize=false"));
    }
}
