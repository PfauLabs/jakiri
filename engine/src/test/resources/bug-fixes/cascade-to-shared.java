package demo;

import jakarta.persistence.*;
import java.util.*;

public final class Main {
    @Entity
    static class Post {
        @ManyToMany(cascade = CascadeType.ALL, fetch = FetchType.LAZY)
        List<String> tags = new ArrayList<>();

        @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.REMOVE})
        List<String> topics = new ArrayList<>();
    }

    public static void main(String[] args) {
        System.out.println(new Post().tags.size() + new Post().topics.size());
    }
}
// fixed:
package demo;

import jakarta.persistence.*;
import java.util.*;

public final class Main {
    @Entity
    static class Post {
        @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE}, fetch = FetchType.LAZY)
        List<String> tags = new ArrayList<>();

        @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE})
        List<String> topics = new ArrayList<>();
    }

    public static void main(String[] args) {
        System.out.println(new Post().tags.size() + new Post().topics.size());
    }
}
