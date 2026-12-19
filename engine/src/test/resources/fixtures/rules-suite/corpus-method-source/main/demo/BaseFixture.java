package demo;

import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

public abstract class BaseFixture {
    static Stream<String> sharedCases() {
        return Stream.of("a", "b");
    }

    static Stream<String> trulyUnused() {
        return Stream.of("x");
    }

    @ParameterizedTest
    @MethodSource("sharedCases")
    void runCase(String s) {
        System.out.println(s);
    }
}
