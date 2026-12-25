# endless-relation

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Two JPA entities that point at each other, and nothing that breaks the circle when they are written out. A handler that returns one of them makes Jackson go round until the stack overflows. With `@Data` of Lombok on both, `toString()` and `hashCode()` do the same.

```text
warning[endless-relation]: `Post.comments` leads to `Comment.post` and back, which is sent as JSON and never ends
 --> src/main/java/com/example/Post.java:14:27
   = evidence: the way back is here (src/main/java/com/example/Comment.java:11:18)
   = evidence: the handler `posts` returns them (src/main/java/com/example/Posts.java:22:23)
   = fix: return a class of its own for the answer, or put `@JsonIgnore` on one of the two
   = legit if: one of the two is always empty here — suppress with `// jakiri-ignore[endless-relation]: <reason>`
```

## Fix

```java
@ManyToOne
@JsonIgnore
private Post post;
```

## When it stays silent

- One side has `@JsonIgnore`, `@JsonBackReference`, `@JsonIgnoreProperties` or `@JsonIdentityInfo`.
- No handler returns the entities, and at most one of them has `@Data`.
- One side has `@ToString.Exclude` and `@EqualsAndHashCode.Exclude`.

## Suppression

```java
// jakiri-ignore[endless-relation]: the service empties the list first
private List<Comment> comments;
```

Also supports `// jakiri-ignore-file[endless-relation]: <reason>` and `@SuppressWarnings("jakiri:endless-relation")` with an adjacent `// <reason>` comment.
