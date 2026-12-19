package demo;

interface Service {
    void run();

    int count();
}

class ImplA implements Service {
    public void run() {}

    public int count() {
        return 1;
    }
}

class ImplB implements Service {
    public void run() {}

    public int count() {
        return 2;
    }
}

class App {
    public static void main(String[] args) {
        Service s = args.length > 0 ? new ImplA() : new ImplB();
        s.run();
    }
}
