package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.DeclFact;
import io.pfaulabs.jakiri.semantic.Facts.DeclKind;
import io.pfaulabs.jakiri.semantic.Facts.Visibility;
import java.util.ArrayList;
import java.util.List;
import lombok.experimental.UtilityClass;

/**
 * Reports reachable production methods whose body is a placeholder stub
 * ({@code throw new UnsupportedOperationException("TODO...")}, empty TODO body, or stub return with TODO).
 */
@UtilityClass
public final class FakeImplementationRule {
    private static final String BARE_UOE_REASON = "throws UnsupportedOperationException placeholder";
    private static final String FQ_BARE_UOE_REASON = "throws java.lang.UnsupportedOperationException placeholder";

    public static List<Finding.Item> check(Program program, Rules.Rule rule) {
        var findings = new ArrayList<Finding.Item>();

        for (var entry : program.prodDecls) {
            var d = entry.decl();
            if (d.kind() != DeclKind.METHOD || d.body() == null || !d.body().isFakeImpl()) {
                continue;
            }
            if (!program.isLive(d.key()) || isJdkReservedPackage(d.packageName())) {
                continue;
            }
            var reason = d.body().fakeReason();
            if (reason == null || isOverrideOnlyUnsupportedHelper(program, d, reason)) {
                continue;
            }

            findings.add(Finding.Item.builder()
                    .rule(rule)
                    .key(d.key())
                    .message("reachable production method `" + d.fqName() + "` has a placeholder implementation")
                    .pos(d.pos())
                    .evidence(List.of(reason))
                    .fix("implement `" + d.name() + "` or remove it if the feature is not supported")
                    .legitIf(
                            "intentionally unsupported operation on a read-only/immutable implementation — suppress with `"
                                    + rule.suppression() + "`")
                    .build());
        }

        return findings;
    }

    private static boolean isJdkReservedPackage(String pkg) {
        return pkg.equals("java") || pkg.startsWith("java.") || pkg.equals("jdk") || pkg.startsWith("jdk.");
    }

    private static boolean isOverrideOnlyUnsupportedHelper(Program program, DeclFact d, String reason) {
        if (!reason.equals(BARE_UOE_REASON) && !reason.equals(FQ_BARE_UOE_REASON)) {
            return false;
        }
        if (d.visibility() != Visibility.PRIVATE && d.visibility() != Visibility.PROTECTED) {
            return false;
        }
        var hasLiveCaller = false;
        for (var ref : program.refsByTarget.getOrDefault(d.key(), List.of())) {
            var fromKey = ref.fromDeclKey();
            if (fromKey == null || !program.isLive(fromKey)) {
                continue;
            }
            var caller = program.declsByKey.get(fromKey);
            if (caller == null || !caller.decl().isOverride()) {
                return false;
            }
            hasLiveCaller = true;
        }
        return hasLiveCaller;
    }
}
