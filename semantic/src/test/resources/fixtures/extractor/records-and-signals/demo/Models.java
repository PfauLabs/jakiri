package demo;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public record Models(String id) {
    static Optional<String> alwaysOf(String s) {
        return Optional.of(s);
    }

    static Optional<String> maybeEmpty(String s) {
        return s.isEmpty() ? Optional.empty() : Optional.of(s);
    }

    static String stub() {
        // TODO implement
        return "";
    }

    static class Holder {
        private final List<String> own = new ArrayList<>();
        private final List<String> aliased;

        Holder(List<String> aliased) {
            this.aliased = aliased;
        }

        void mutate() {
            own.add("a");
            aliased.add("b");
        }
    }
}
