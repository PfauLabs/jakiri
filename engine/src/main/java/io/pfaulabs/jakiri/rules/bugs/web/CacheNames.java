package io.pfaulabs.jakiri.rules.bugs.web;

import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.core.CodeFlow;
import io.pfaulabs.jakiri.semantic.Facts.AnnotationFact;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import lombok.experimental.UtilityClass;

/// The names of the caches that the annotations of Spring and the code use.
@UtilityClass
final class CacheNames {
    /// The names in `@Cacheable("users")` and the like.
    static Stream<String> in(AnnotationFact annotation) {
        return Stream.of("value", "cacheNames")
                .flatMap(n -> annotation.attrStrings().getOrDefault(n, List.of()).stream());
    }

    /// The caches that the code asks a `CacheManager` for.
    static Set<String> inCode(CodeFlow flow) {
        var result = new TreeSet<String>();
        for (var method : flow.program().methods()) {
            for (var i : method.code()) {
                if (i.op() == Op.CALL && i.name().equals("getCache") && i.args().size() == 2) {
                    var names = flow.strings(method, i.arg(1));
                    result.addAll(names == null ? List.of() : names);
                }
            }
        }
        return result;
    }
}
