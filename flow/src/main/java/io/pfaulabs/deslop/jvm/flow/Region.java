package io.pfaulabs.deslop.jvm.flow;

import java.util.List;

/**
 * Exceptions of the {@code types} that the instructions {@code from <= i < to} throw go to {@code handler}. No types mean
 * any exception, as in a {@code finally}. Of the regions around an instruction the first in the list wins.
 */
public record Region(int from, int to, int handler, List<String> types) {
    public Region {
        types = List.copyOf(types);
    }

    /** Whether no exception gets past this region. */
    boolean catchesAll() {
        return types.isEmpty() || types.contains("java.lang.Throwable");
    }

    boolean covers(int index) {
        return from <= index && index < to;
    }
}
