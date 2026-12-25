# wrong-date-pattern

**Profile:** experimental · **Severity:** warning · **Category:** Bugs

A pattern for dates with a letter that means something else than it seems to:

- `hh` without `a` only goes to 12, so 15:30 becomes 03:30
- `mm` for the month writes the minutes, and `MM` for the minutes writes the month
- `SS` for the seconds writes fractions of a second
- `YYYY` is the year that the week belongs to, which is another one around New Year
- `DD` is the day of the year

jakiri finds the pattern where it is written, be it in a constant, in `@JsonFormat`, or as an argument of a helper of your own.

```text
warning[wrong-date-pattern]: `dd/MM/yyyy hh:mm` writes the wrong date or time
 --> src/main/java/com/example/Tickets.java:41:66
   = evidence: `hh` only goes to 12, and without `a` nobody can tell 3 in the afternoon from 3 at night
   = evidence: `DateTimeFormatter.ofPattern` gets it
   = fix: write `dd/MM/yyyy HH:mm`
   = legit if: another program expects exactly this — suppress with `// jakiri-ignore[wrong-date-pattern]: <reason>`
```

## Fix

```java
DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
```

**Autofix:** `jakiri fix` corrects the letters.

## When it stays silent

- The pattern has an `a` for the half of the day.
- `YYYY` stands next to the number of the week (`ww`).
- `YYYY` or `DD` stand right in a call of `SimpleDateFormat` or `DateTimeFormatter`, where Error Prone reports them.

## Suppression

```java
// jakiri-ignore[wrong-date-pattern]: the old printer wants it this way
format(time, "hh:mm");
```

Also supports `// jakiri-ignore-file[wrong-date-pattern]: <reason>` and `@SuppressWarnings("jakiri:wrong-date-pattern")` with an adjacent `// <reason>` comment.
