package demo;

import org.springframework.cache.annotation.*;

public class Main {
    record Key(long id) {}

    @Cacheable(value = "pictures", key = "{#user, #width}")
    public byte[] picture(Long user, int width) {
        return new byte[width];
    }

    @CacheEvict(value = "pictures", key = "{#user}")
    public void change(Long user) {} // bad

    @CacheEvict("pictures")
    public void changeByDefault(Long user) {} // bad

    @CacheEvict(value = "pictures", key = "{#id, #size}")
    public void changeOne(long id, int size) {}

    @CacheEvict(value = "pictures", allEntries = true)
    public void changeAll() {}

    @Cacheable("names")
    public String name(Long user) {
        return "name " + user;
    }

    @CacheEvict("names")
    public void rename(Key user) {} // bad

    @CacheEvict(value = "names", key = "#key.id")
    public void renameByKey(Key key) {}

    @Cacheable(value = "texts", key = "'text:' + #id")
    public String text(long id) {
        return "text " + id;
    }

    @CacheEvict(value = "texts", key = "#key")
    public void changeText(String key) {}

    @Cacheable(value = "users", key = "'user:' + #id")
    public String user(long id) {
        return "user " + id;
    }

    @CacheEvict(value = "users", key = "#id")
    public void changeUser(long id) {} // bad

    @CacheEvict(value = "users", key = "'users:' + #id")
    public void changeUserByText(long id) {} // bad

    @Cacheable(value = "pairs", key = "#a + ',' + #b")
    public String pair(long a, long b) {
        return a + "," + b;
    }

    @CacheEvict(value = "pairs", key = "#key")
    public void changePair(String key) {}

    static final String ALL = "'all'";

    static String keyOf(Object id) {
        return "" + id;
    }

    @Cacheable(value = "odd", key = "#id")
    public String odd(long id) {
        return "odd " + id;
    }

    @CacheEvict(value = "odd", key = ALL)
    public void changeByConstant() {}

    @CacheEvict(value = "odd", key = "#root.args[0]")
    public void changeByRoot(long id) {}

    @CacheEvict(value = "odd", key = "T(demo.Main).keyOf(#key)")
    public void changeByCall(Key key) {}

    /// Redis turns both keys into the same text.
    @CacheEvict(value = "odd", key = "{#id}")
    public void changeByText(String id) {}

    public static void main(String[] args) {
        var main = new Main();
        System.out.println(main.picture(1L, 2).length + main.name(1L) + main.text(1));
        main.change(1L);
        main.changeByDefault(1L);
        main.changeOne(1, 2);
        main.changeAll();
        main.rename(new Key(1));
        main.renameByKey(new Key(1));
        main.changeText("text:1");
        main.changeByConstant();
        System.out.println(main.user(1) + main.pair(1, 2));
        main.changeUser(1);
        main.changeUserByText(1);
        main.changePair("1,2");
        main.changeByRoot(1);
        main.changeByCall(new Key(1));
        main.changeByText("1");
        System.out.println(main.odd(1) + keyOf(1));
    }
}
