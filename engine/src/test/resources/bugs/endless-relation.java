package demo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    @Entity
    static class Post {
        @OneToMany(mappedBy = "post")
        private List<Comment> comments = new ArrayList<>(); // bad

        @OneToMany(mappedBy = "post")
        private List<Like> likes = new ArrayList<>();

        public List<Comment> getComments() { return comments; }

        public List<Like> getLikes() { return likes; }
    }

    @Entity
    static class Comment {
        @ManyToOne
        private Post post;

        public Post getPost() { return post; }
    }

    @Entity
    static class Like {
        @ManyToOne
        @JsonIgnore
        private Post post;

        public Post getPost() { return post; }
    }

    /** No handler returns these. */
    @Entity
    static class Order {
        @OneToMany(mappedBy = "order")
        private List<Item> items = new ArrayList<>();

        public List<Item> getItems() { return items; }
    }

    @Entity
    static class Item {
        @ManyToOne
        private Order order;

        public Order getOrder() { return order; }
    }

    @Entity
    @lombok.Data
    static class Team {
        @OneToMany(mappedBy = "team")
        private List<Player> players = new ArrayList<>(); // bad

        @OneToMany(mappedBy = "team")
        private List<Coach> coaches = new ArrayList<>();

        @OneToMany(mappedBy = "team")
        private List<Fan> fans = new ArrayList<>();
    }

    @Entity
    @lombok.Data
    static class Player {
        @ManyToOne
        private Team team;
    }

    @Entity
    @lombok.Data
    static class Coach {
        @ManyToOne
        @lombok.ToString.Exclude
        private Team team;
    }

    @Entity
    @lombok.Data
    static class Fan {
        @ManyToOne
        private Team team;

        @Override
        public String toString() { return "Fan"; }
    }

    record PostList(List<Post> posts) {}

    @GetMapping("/posts")
    public PostList posts() {
        return new PostList(List.of(new Post()));
    }

    @GetMapping("/count")
    public int count() {
        return new Order().getItems().size() + (new Item().getOrder() == null ? 0 : 1);
    }

    public static void main(String[] args) {
        System.out.println(new Main().posts().posts().get(0).getComments().get(0).getPost().getLikes().get(0).getPost());
    }
}
