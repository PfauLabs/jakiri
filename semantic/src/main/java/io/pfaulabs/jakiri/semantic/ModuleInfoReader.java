package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.ExportsTree;
import com.sun.source.tree.ModuleTree;
import com.sun.source.tree.OpensTree;
import com.sun.source.tree.ProvidesTree;
import lombok.experimental.UtilityClass;

/** Reads what {@code module-info.java} exports, opens and provides. */
@UtilityClass
final class ModuleInfoReader {
    static void read(ModuleTree module, AstExtractor.Collector out) {
        if (module.getDirectives() == null) return;
        for (var d : module.getDirectives()) {
            switch (d) {
                case ExportsTree e ->
                    out.jpmsExportedPackages.add(e.getPackageName().toString());
                case OpensTree o ->
                    out.jpmsExportedPackages.add(o.getPackageName().toString());
                case ProvidesTree p -> {
                    out.jpmsServiceProviders.add(p.getServiceName().toString());
                    for (var impl : p.getImplementationNames()) {
                        out.jpmsServiceProviders.add(impl.toString());
                    }
                }
                default -> {}
            }
        }
    }
}
