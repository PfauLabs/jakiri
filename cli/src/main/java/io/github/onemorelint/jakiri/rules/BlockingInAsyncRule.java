package io.github.onemorelint.jakiri.rules;

import io.github.onemorelint.jakiri.core.Finding;
import io.github.onemorelint.jakiri.core.Program;
import io.github.onemorelint.jakiri.core.Rules;
import io.github.onemorelint.jakiri.semantic.Facts.BlockingCallFact;
import io.github.onemorelint.jakiri.semantic.Facts.UnitFacts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reports synchronous blocking I/O or sleep calls inside non-blocking async pipelines
 * (Reactor, RxJava, Mutiny, Netty, Vert.x, default-pool CompletableFuture), staying silent
 * on blocking schedulers ({@code Schedulers.boundedElastic}/{@code io}) and Java 21+ Virtual Threads.
 */
public final class BlockingInAsyncRule {
    private BlockingInAsyncRule() {}

    public static List<Finding.Item> check(Program program) {
        Rules.Rule rule = Rules.require("blocking-in-async");
        List<Finding.Item> findings = new ArrayList<>();

        for (UnitFacts u : program.facts.units()) {
            if (u.isTest()) {
                continue;
            }
            for (BlockingCallFact bc : u.blockingCalls()) {
                if (bc.onBlockingScheduler() || bc.onVirtualThread()) {
                    continue;
                }
                Program.FileEntry fe = program.filesByPath.get(bc.pos().file());
                if (fe != null && (fe.file().isGenerated() || fe.file().isTestFile())) {
                    continue;
                }
                String owner = bc.fromDeclKey() != null ? bc.fromDeclKey() : bc.pos().file();
                String ctx = bc.asyncContext().name().toLowerCase(Locale.ROOT).replace('_', ' ');

                findings.add(new Finding.Item(
                        rule,
                        owner + "#" + bc.calleeFqName() + ":" + bc.pos().line(),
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
        }

        return findings;
    }
}
