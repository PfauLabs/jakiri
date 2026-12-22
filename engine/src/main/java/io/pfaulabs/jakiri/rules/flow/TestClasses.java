package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.RefKind;
import java.util.List;
import java.util.Set;
import lombok.experimental.UtilityClass;

/** What the rules about tests share: which classes and methods are meant to run at all. */
@UtilityClass
final class TestClasses {
    private static final Set<String> SWITCHES = Set.of("Disabled", "Ignore");

    /** Neither the test nor its class is switched off, and the class can be instantiated. */
    static boolean isRun(Program program, DeclFact test) {
        for (var cur = test; ; ) {
            if (cur.annotations().stream()
                            .anyMatch(a -> SWITCHES.contains(a.simpleName())
                                    || a.simpleName().startsWith("DisabledIf"))
                    || (cur.kind() != DeclKind.METHOD && cur.isAbstract())) {
                return false;
            }
            var owner = cur.ownerKey() == null ? null : program.declsByKey.get(cur.ownerKey());
            if (owner == null) {
                return true;
            }
            cur = owner.decl();
        }
    }

    /** A test class that other test code names is input for a runner under test, not a test of its own. */
    static boolean isInputOfAnotherTest(Program program, String classKey) {
        for (var ref : program.refsByTarget.getOrDefault(classKey, List.of())) {
            var from = ref.fromDeclKey();
            if (from != null
                    && !from.equals(classKey)
                    && !from.startsWith(classKey + "#")
                    && !from.startsWith(classKey + ".")
                    && (ref.kind() == RefKind.CLASS_LITERAL || ref.kind() == RefKind.NEW)) {
                return true;
            }
        }
        return false;
    }
}
