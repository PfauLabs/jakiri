package demo;

public final class RecordOverrides {
    interface Named {
        String name();

        default String unusedDefault() {
            return "unused";
        }
    }

    interface GenericBox<T> {
        T value();
    }

    record User(String name, String value) implements Named, GenericBox<String> {}

    public static void main(String[] args) {
        var user = new User("alice", "payload");
        System.out.println(user);
    }
}
