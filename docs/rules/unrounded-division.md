# unrounded-division

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

`BigDecimal.divide` without a scale or a rounding mode. It throws `ArithmeticException: Non-terminating decimal expansion` as soon as the result has no end, as 1 / 3 does. Tests with round numbers do not notice.

```text
warning[unrounded-division]: this division throws `ArithmeticException` when the result has no end, as with 1 / 3
 --> src/main/java/com/example/Bill.java:10:16
   = evidence: `divide` without a scale or a `RoundingMode` only takes results that can be written out
   = evidence: the divisor can be any number
   = fix: say how to round: `divide(divisor, 2, RoundingMode.HALF_UP)`, or `MathContext.DECIMAL128` to keep 34 digits
   = legit if: the result always has an end — suppress with `// jakiri-ignore[unrounded-division]: <reason>`
```

## Fix

```java
total.divide(BigDecimal.valueOf(people), 2, RoundingMode.HALF_UP);
```

**Autofix:** `jakiri fix` adds `MathContext.DECIMAL128`. Results that worked before stay the same, and the others get 34 digits.

## When it stays silent

- The divisor is a constant such as 10 or 100, which every number can be divided by.

## Suppression

```java
// jakiri-ignore[unrounded-division]: the divisor is always a power of two
return value.divide(size);
```

Also supports `// jakiri-ignore-file[unrounded-division]: <reason>` and `@SuppressWarnings("jakiri:unrounded-division")` with an adjacent `// <reason>` comment.
