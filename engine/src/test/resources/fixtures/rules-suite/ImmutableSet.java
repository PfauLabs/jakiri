package demo;

public class ImmutableSet {
    void add(String s) {
        throw new UnsupportedOperationException("ImmutableSet doesn't support add");
    }

    public static void main(String[] args) {
        new ImmutableSet().add("x");
        new RegularService().stub();
    }
}

class RegularService {
    void stub() {
        throw new UnsupportedOperationException("TODO implement");
    }
}
