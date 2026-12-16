# wide-directory

**Profile:** architecture · **Severity:** warning · **Category:** Architecture

Package directory containing more than 30 production `.java` files directly inside it.

```text
warning[wide-directory]: directory `src/main/java/com/example/service` has 34 production Java files (limit 30)
 --> src/main/java/com/example/service/AccountService.java:1:1
  |
1 | package com.example.service;
  | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
  = evidence: 34 `.java` files directly inside `src/main/java/com/example/service`
  = fix: group related classes into subpackages by feature or layer
  = legit if: flat package layout is intentional (e.g. package-private visibility across types) — suppress with `// jakiri-ignore-file[wide-directory]: <reason>`
```

## Fix

Group related classes into subpackages by feature or layer.

## When it stays silent

- Test files and generated files are excluded from the count.
- `// jakiri-ignore-file[wide-directory]: <reason>` in any file inside the directory suppresses the directory finding.

## Suppression

```java
// jakiri-ignore-file[wide-directory]: types share package-private invariants
```
