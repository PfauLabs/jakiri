# cascade-to-shared

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A `@ManyToMany` relation with `CascadeType.ALL` or `REMOVE`. Deleting a post then deletes its tags as well, and with them the tags of all other posts.

```text
warning[cascade-to-shared]: deleting one `Post` also deletes everything in `tags`, which others may still use
 --> src/main/java/com/example/Post.java:18:15
   = evidence: in a many-to-many relation, other `Post` objects can have the same elements
   = evidence: `cascade` goes on to them when the `Post` is deleted
   = fix: cascade only what you need: `cascade = {CascadeType.PERSIST, CascadeType.MERGE}`
   = legit if: no two objects ever share an element — suppress with `// jakiri-ignore[cascade-to-shared]: <reason>`
```

## Fix

```java
@ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE})
private Set<Tag> tags;
```

**Autofix:** `jakiri fix` replaces the cascade with `PERSIST` and `MERGE`.

## When it stays silent

- The relation is `@OneToMany`, whose elements belong to one object.
- The cascade does not include `REMOVE`.

## Suppression

```java
// jakiri-ignore[cascade-to-shared]: each address belongs to one person here
@ManyToMany(cascade = CascadeType.ALL)
```

Also supports `// jakiri-ignore-file[cascade-to-shared]: <reason>` and `@SuppressWarnings("jakiri:cascade-to-shared")` with an adjacent `// <reason>` comment.
