# missing-template

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A handler that answers with a page for which there is no file below `templates/`. The visitor gets an error, and nothing says so before. Sometimes only `redirect:` is missing in front of a path.

```text
warning[missing-template]: there is no template `cart`, so this page ends in an error
 --> src/main/java/com/example/CartController.java:41:20
   = evidence: `CartController.pay` answers with it
   = evidence: nothing looks for the file before somebody asks for it
   = fix: go to the page with this path: `redirect:/cart`
   = legit if: the file comes from somewhere else — suppress with `// jakiri-ignore[missing-template]: <reason>`
```

## Fix

```java
return "redirect:/cart";
```

## When it stays silent

- The code uses none of the files in `templates/`, as when there are only mails in it.
- It has a `ViewResolver` of its own, or a setting for another folder.

## Suppression

```java
// jakiri-ignore[missing-template]: the theme has this page
return "cart";
```

Also supports `// jakiri-ignore-file[missing-template]: <reason>` and `@SuppressWarnings("jakiri:missing-template")` with an adjacent `// <reason>` comment.
