package demo;

class Repo {
    String find(int id) {
        return "x" + id;
    }
}

public class App {
    private final Repo repo = new Repo();

    String find(int id) {
        return repo.find(id);
    }

    synchronized String findSync(int id) {
        return repo.find(id);
    }

    public static void main(String[] args) {
        var a = new App();
        a.find(1);
        a.findSync(2);
    }
}
