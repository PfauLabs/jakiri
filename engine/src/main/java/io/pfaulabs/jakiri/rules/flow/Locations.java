package io.pfaulabs.jakiri.rules.flow;

import io.pfaulabs.jakiri.semantic.Facts.Pos;
import io.pfaulabs.jakiri.semantic.Facts.RefFact;
import java.util.Collection;
import java.util.TreeSet;
import lombok.experimental.UtilityClass;

/** Lists source positions for evidence lines, sorted and cut to a readable number. */
@UtilityClass
final class Locations {
    static String of(Collection<RefFact> refs, int max) {
        return ofPositions(refs.stream().map(RefFact::pos).toList(), max);
    }

    static String ofPositions(Collection<Pos> positions, int max) {
        var sorted = new TreeSet<>(positions);
        var shown =
                String.join(", ", sorted.stream().limit(max).map(Pos::location).toList());
        return sorted.size() > max ? shown + " and " + (sorted.size() - max) + " more" : shown;
    }
}
