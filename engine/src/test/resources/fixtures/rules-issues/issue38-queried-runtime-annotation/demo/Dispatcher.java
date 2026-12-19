package demo;

class Dispatcher {
    String dispatch(Object target, String cmd, String arg) throws Exception {
        for (var m : target.getClass().getDeclaredMethods()) {
            if (m.isAnnotationPresent(Action.class)) {
                var ann = m.getAnnotation(Action.class);
                if (ann != null && ann.value().equals(cmd)) {
                    return (String) m.invoke(target, arg);
                }
            }
        }
        return null;
    }
}
