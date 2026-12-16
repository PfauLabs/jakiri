# long-file

**Profile:** architecture · **Severity:** warning · **Category:** Architecture

Production Java file exceeding 800 non-blank, non-comment lines of code.

```text
warning[long-file]: file `src/main/java/com/example/Monolith.java` has 920 lines of code (limit 800)
 --> src/main/java/com/example/Monolith.java:1:1
  |
1 | package com.example;
  | ^^^^^^^^^^^^^^^^^^^^
  = evidence: 920 non-comment, non-blank code lines
  = fix: split cohesive responsibilities into separate top-level classes
  = legit if: this file is a cohesive parser, table, or state machine better kept together — suppress with `// jakiri-ignore-file[long-file]: <reason>`
```

## Fix

Split distinct responsibilities into separate top-level classes.

## When it stays silent

- Test files and generated files.
- Blank lines, comments, and Javadoc do not count toward the 800-line limit.

## Suppression

```java
// jakiri-ignore-file[long-file]: cohesive single-pass parser table
```
