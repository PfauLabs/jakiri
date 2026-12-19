package demo;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

interface Port {
    String a();

    String b();

    String c();
}

class Repo {
    String a() {
        return "a";
    }

    String b() {
        return "b";
    }

    String c() {
        return "c";
    }
}

class GenericRepo<T> {
    T get(int i) {
        return null;
    }

    void add(T x) {}

    int size() {
        return 0;
    }
}

// 1. Interface adapter -> silent
class Adapter implements Port {
    private final Repo repo = new Repo();

    @Override
    public String a() {
        return repo.a();
    }

    @Override
    public String b() {
        return repo.b();
    }

    @Override
    public String c() {
        return repo.c();
    }
}

// 2. External JDK wrapper -> silent
class ExternalBag {
    private final List<String> list = new ArrayList<>();

    boolean add(String x) {
        return list.add(x);
    }

    boolean remove(Object x) {
        return list.remove(x);
    }

    int size() {
        return list.size();
    }
}

// 3. Framework-decorated class -> silent
@Service
class SpringBean {
    private final Repo repo = new Repo();

    String a() {
        return repo.a();
    }

    String b() {
        return repo.b();
    }

    String c() {
        return repo.c();
    }
}

// 4. Generic specialization -> silent
class StringRepo {
    private final GenericRepo<String> repo = new GenericRepo<>();

    String get(int i) {
        return repo.get(i);
    }

    void add(String x) {
        repo.add(x);
    }

    int size() {
        return repo.size();
    }
}

// 5. Below 70% threshold (2 of 4 forward) -> silent
class MixedService {
    private final Repo repo = new Repo();

    String a() {
        return repo.a();
    }

    String b() {
        return repo.b();
    }

    String c() {
        return repo.c().toUpperCase();
    }

    String d() {
        return "real";
    }
}

public class Cases {
    public static void main(String[] args) {
        Port p = new Adapter();
        p.a();
        p.b();
        p.c();
        var bag = new ExternalBag();
        bag.add("x");
        bag.remove("x");
        bag.size();
        var sb = new SpringBean();
        sb.a();
        sb.b();
        sb.c();
        var sr = new StringRepo();
        sr.add("x");
        sr.get(0);
        sr.size();
        var ms = new MixedService();
        ms.a();
        ms.b();
        ms.c();
        ms.d();
    }
}
