package io.pfaulabs.jakiri.rules;

import io.pfaulabs.jakiri.core.Finding;
import io.pfaulabs.jakiri.core.Program;
import io.pfaulabs.jakiri.core.Rules;
import io.pfaulabs.jakiri.semantic.Facts.BlockingCallFact;
import io.pfaulabs.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap; // determinism: lookup only
import java.util.List;
import java.util.Locale;
import lombok.experimental.UtilityClass;

/**
 * Reports synchronous blocking I/O or sleep calls inside non-blocking async pipelines
 * (Reactor, RxJava, Mutiny, Netty, Vert.x, default-pool CompletableFuture), staying silent
 * on blocking schedulers ({@code Schedulers.boundedElastic}/{@code io}) and Java 21+ Virtual Threads.
 */
@UtilityClass
public final class BlockingInAsyncRule {

    public static List<Finding.Item> check(Program program) {
        var rule = Rules.require("blocking-in-async");
        var eligible = new ArrayList<BlockingCallFact>();

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (var bc : u.blockingCalls()) {
                if (bc.onBlockingScheduler() || bc.onVirtualThread()) {
                    continue;
                }
                if (!program.isProductionFile(bc.pos().file())) {
                    continue;
                }
                eligible.add(bc);
            }
        }
        eligible.sort(Comparator.comparing(BlockingCallFact::pos).thenComparing(BlockingCallFact::calleeFqName));

        var findings = new ArrayList<Finding.Item>(eligible.size());
        var occurrences = new HashMap<String, Integer>();
        for (var bc : eligible) {
            var owner = bc.fromDeclKey() != null ? bc.fromDeclKey() : bc.pos().file();
            var baseKey = owner + "#" + bc.calleeFqName();
            var occ = occurrences.merge(baseKey, 1, Integer::sum);
            var ctx = bc.asyncContext().name().toLowerCase(Locale.ROOT).replace('_', ' ');

            findings.add(new Finding.Item(
                    rule,
                    baseKey + "#" + occ,
                    "blocking call `" + bc.calleeFqName() + "` inside " + ctx + " context",
                    bc.pos(),
                    List.of(
                            "`" + bc.calleeFqName() + "` blocks the calling thread inside a non-blocking " + ctx + " stage",
                            "not offloaded to a blocking scheduler (`Schedulers.boundedElastic()` / `Schedulers.io()`) or virtual thread"
                    ),
                    "replace with a non-blocking API or offload onto a blocking scheduler / virtual-thread executor",
                    "the enclosing pipeline is guaranteed to run on a dedicated blocking pool — suppress with `" + rule.suppression() + "`",
                    null
            ));
        }

        return findings;
    }
}
