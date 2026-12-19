package demo;

public class Main {
    public static void main(String[] args) throws Exception {
        inspect(Object.class);
    }

    static void inspect(Class<?> cls) throws Exception {
        if (cls.isAnnotationPresent(Plugin.class)) {
            var inst = cls.getDeclaredConstructor().newInstance();
            for (var m : cls.getDeclaredMethods()) {
                if (m.getDeclaredAnnotation(Action.class) != null) {
                    m.invoke(inst);
                }
            }
        }
    }
}
