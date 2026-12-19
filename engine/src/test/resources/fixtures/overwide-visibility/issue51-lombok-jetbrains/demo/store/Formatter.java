package demo.store;

import lombok.NonNull;
import org.jetbrains.annotations.NotNull;

public final class Formatter {
    public String plain(String[] args) {
        return String.join(",", args);
    }

    @NonNull public String lombokNonNull(String[] args) {
        return String.join(";", args);
    }

    @NotNull public String jetbrainsNotNull(String[] args) {
        return String.join(":", args);
    }
}
