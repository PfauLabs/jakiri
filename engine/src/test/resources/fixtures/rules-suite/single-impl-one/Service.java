package demo;

interface Service {
    void run();

    int count();
}

class ServiceImpl implements Service {
    public void run() {}

    public int count() {
        return 1;
    }
}

class App {
    public static void main(String[] args) {
        Service s = new ServiceImpl();
        s.run();
        s.count();
    }
}
