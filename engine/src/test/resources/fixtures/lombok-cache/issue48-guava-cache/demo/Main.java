package demo;

import java.util.List;

public final class Main {
    public static void main(String[] args) {
        Registry.record("alice", List.of("staff"));
        System.out.println(Registry.lookup("alice"));
    }
}
