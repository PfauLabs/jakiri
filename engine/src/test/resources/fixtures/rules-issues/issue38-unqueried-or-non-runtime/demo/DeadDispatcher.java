package demo;

class DeadDispatcher {
    void dispatch(Object target) {
        for (var m : target.getClass().getDeclaredMethods()) {
            if (m.isAnnotationPresent(DeadQueriedAction.class)) {
                System.out.println(m.getName());
            }
        }
    }
}
