package demo;

@FunctionalInterface
interface Func {
    int apply(int x);
}

class FuncImpl implements Func {
    public int apply(int x) {
        return x + 1;
    }
}

class App {
    public static void main(String[] args) {
        Func f = new FuncImpl();
        f.apply(1);
    }
}
