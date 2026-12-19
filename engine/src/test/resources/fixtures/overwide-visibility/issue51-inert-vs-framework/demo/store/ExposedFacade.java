package demo.store;

import org.jetbrains.annotations.NotNull;

public final class ExposedFacade {
    public int compute() {
        return helper().value() + new InternalLombokBean(1).twice();
    }

    @NotNull public NotNullReturnHelper helper() {
        return new NotNullReturnHelper(9);
    }
}
