package io.github.onemorelint.jakiri;

import io.github.onemorelint.jakiri.api.Engine;
import io.github.onemorelint.jakiri.api.Outcome;
import io.github.onemorelint.jakiri.api.Request;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link Engine} implementation loaded inside an isolated classloader by the Gradle plugin worker.
 */
public final class GradleEngine implements Engine {
    public GradleEngine() {}

    @Override
    public Outcome run(Request request) {
        List<String> args = new ArrayList<>();
        if (request.fixing() != null && request.fixing().enabled()) {
            args.add("fix");
            if (request.fixing().dryRun()) args.add("--dry-run");
            if (request.fixing().allowDirty()) args.add("--allow-dirty");
        } else {
            args.add("check");
            if (request.format() != null && !request.format().isBlank()) {
                args.add("--format");
                args.add(request.format());
            }
            if (request.color() != null && !request.color().isBlank()) {
                args.add("--color");
                args.add(request.color());
            }
            if (request.writeBaseline() != null && !request.writeBaseline().isBlank()) {
                args.add("--write-baseline");
                args.add(request.writeBaseline());
            }
        }
        if (request.profile() != null && !request.profile().isBlank()) {
            args.add("--profile");
            args.add(request.profile());
        }
        if (request.only() != null && !request.only().isEmpty()) {
            args.add("--only");
            args.add(String.join(",", request.only()));
        }
        if (request.ignore() != null && !request.ignore().isEmpty()) {
            args.add("--ignore");
            args.add(String.join(",", request.ignore()));
        }
        if (request.exclude() != null && !request.exclude().isEmpty()) {
            args.add("--exclude");
            args.add(String.join(",", request.exclude()));
        }
        if (request.baseline() != null && !request.baseline().isBlank()) {
            args.add("--baseline");
            args.add(request.baseline());
        }
        args.add(request.projectRoot());
        return Main.execute(args.toArray(String[]::new), request.modelDir(), request.dslConfig(), request.fromPlugin());
    }
}
