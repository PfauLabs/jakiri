# long-file

**Profile:** architecture · **Severity:** warning · **Category:** Architecture

Production source file exceeding 800 lines of code.

Counts non-blank, non-comment code lines in production `.java` files and flags files above 800 lines.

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

## When it stays silent

- Test files and generated files.
- Comments, Javadoc, and blank lines do not count toward the 800-line limit.

## When the finding is wrong

```java
// jakiri-ignore-file[long-file]: cohesive single-pass parser table
```
