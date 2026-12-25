package demo;

import org.springframework.context.event.EventListener;
import org.springframework.data.repository.CrudRepository;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@RestController
public final class Main {
    private final Notes notes;
    private final Posts posts;

    Main(Notes notes, Posts posts) {
        this.notes = notes;
        this.posts = posts;
    }

    @GetMapping("/notes/{id}")
    public Note read(@PathVariable Long id) {
        return notes.read(id);
    }

    @GetMapping("/notes/{id}/mine")
    public Note readMine(@PathVariable Long id) {
        return notes.readOwn(id, 1L);
    }

    @DeleteMapping("/notes/{id}")
    public void rename(@PathVariable Long id) {
        notes.rename(id, 1L);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/notes/{id}")
    public Note readAsAdmin(@PathVariable Long id) {
        return notes.readAny(id);
    }

    @GetMapping("/posts/{id}")
    public Post post(@PathVariable Long id) {
        return posts.read(id);
    }

    @PutMapping("/posts/{id}")
    public void change(@PathVariable Long id) {
        posts.change(id, 1L);
        posts.hide(id, 1L);
        posts.pin(id);
    }

    @GetMapping("/admin/notes/{id}/raw")
    public Note readByPath(@PathVariable Long id) {
        return notes.readRaw(id);
    }

    @GetMapping("/notes/{id}/team")
    public Note readForTeam(@PathVariable Long id) {
        return notes.readForTeam(id, 1L);
    }

    @EventListener
    public void on(Closed event) {
        notes.close(event.id());
    }

    record Closed(Long id) {}

    /// The browser gets here through a WebSocket.
    @MessageMapping("/notes/open")
    public Note open(Long id) {
        return notes.open(id);
    }

    public static void main(String[] args) {
        System.out.println(new Main(null, null));
    }
}

class Note {
    private Long userId;
    private String title;
    public Long getUserId() { return userId; }
    public boolean hasUser(Long user) { return user.equals(userId); }
    public void setTitle(String title) { this.title = title; }
    public String getTitle() { return title; }
}

interface NoteRepository extends CrudRepository<Note, Long> {}

@Service
class Notes {
    private final NoteRepository repository;

    Notes(NoteRepository repository) {
        this.repository = repository;
    }

    Note read(Long id) {
        return repository.findById(id).orElseThrow(); // bad
    }

    Note open(Long id) {
        return repository.findById(id).orElseThrow(); // bad
    }

    Note readRaw(Long id) {
        return repository.findById(id).orElseThrow();
    }

    Note readForTeam(Long id, Long user) {
        var note = repository.findById(id).orElseThrow();
        if (!note.hasUser(user)) {
            throw new IllegalStateException();
        }
        return note;
    }

    void close(Long id) {
        var note = repository.findById(id).orElseThrow();
        note.setTitle("closed");
        repository.save(note);
    }

    Note readAny(Long id) {
        return repository.findById(id).orElseThrow();
    }

    Note readOwn(Long id, Long user) {
        var note = repository.findById(id).orElseThrow();
        if (!note.getUserId().equals(user)) {
            throw new IllegalStateException();
        }
        return note;
    }

    void rename(Long id, Long user) {
        var note = repository.findById(id).filter(n -> n.getUserId().equals(user)).orElseThrow();
        note.setTitle("new");
        repository.save(note);
    }
}

class Post {
    private Long authorId;
    private String title;
    public Long getAuthorId() { return authorId; }
    public void setTitle(String title) { this.title = title; }
    public String getTitle() { return title; }
}

interface PostRepository extends CrudRepository<Post, Long> {}

/// Everyone may read posts, but only the author may change them.
@Service
class Posts {
    private final PostRepository repository;

    Posts(PostRepository repository) {
        this.repository = repository;
    }

    Post read(Long id) {
        return repository.findById(id).orElseThrow();
    }

    void change(Long id, Long user) {
        var post = repository.findById(id).orElseThrow();
        if (!post.getAuthorId().equals(user)) {
            throw new IllegalStateException();
        }
        post.setTitle("new");
        repository.save(post);
    }

    void hide(Long id, Long user) {
        var post = repository.findById(id).orElseThrow();
        if (post.getAuthorId().equals(user)) {
            post.setTitle("");
            repository.save(post);
        }
    }

    void pin(Long id) {
        var post = repository.findById(id).orElseThrow(); // bad
        post.setTitle("pinned");
        repository.save(post);
    }
}
