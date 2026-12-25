# request-forgery

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

Text from a request that decides which server the program asks. Someone outside can use the program to reach servers inside of your network, such as the metadata service of a cloud. This is known as SSRF.

```text
warning[request-forgery]: `url` decides which server is asked, which may be one inside of your network
 --> src/main/java/com/example/Preview.java:18:16
   = evidence: `url` comes from the request to `Preview.fetch` (src/main/java/com/example/Preview.java:16:5)
   = fix: compare the host with a fixed list before the request
   = legit if: only people who may do this anyway can get here — suppress with `// jakiri-ignore[request-forgery]: <reason>`
```

## Fix

```java
if (!HOSTS.contains(URI.create(url).getHost())) {
    throw new IllegalArgumentException("unknown host");
}
```

## When it stays silent

- The code compares the text with a fixed list, matches it against a pattern, or turns it into a number, an enum or a `UUID`.
- A method of the project does that check and throws.
- The address starts with a fixed server, as in `"https://example.com/" + page`.
- Something checks the host.

## Suppression

```java
// jakiri-ignore[request-forgery]: administrators enter the address of their own server
client.getForObject(settings.url(), String.class);
```

Also supports `// jakiri-ignore-file[request-forgery]: <reason>` and `@SuppressWarnings("jakiri:request-forgery")` with an adjacent `// <reason>` comment.
