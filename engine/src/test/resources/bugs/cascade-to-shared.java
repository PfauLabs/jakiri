package demo;

import jakarta.persistence.*;
import java.util.*;

public final class Main {
    @Entity
    static class Tag {
        String name = "";
    }

    @Entity
    static class Post {
        @ManyToMany(cascade = CascadeType.ALL)
        List<Tag> tags = new ArrayList<>(); // bad

        @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.REMOVE})
        List<Tag> topics = new ArrayList<>(); // bad

        @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE})
        List<Tag> others = new ArrayList<>();

        @OneToMany(cascade = CascadeType.ALL)
        List<Tag> own = new ArrayList<>();
    }

    public static void main(String[] args) {
        var post = new Post();
        System.out.println(post.tags.size() + post.topics.size() + post.others.size() + post.own.size());
    }
}
