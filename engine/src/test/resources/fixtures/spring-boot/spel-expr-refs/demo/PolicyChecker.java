package demo;

public class PolicyChecker {
    public boolean allow(String user) {
        return user != null;
    }

    public boolean deadPolicy() {
        return false;
    }
}
