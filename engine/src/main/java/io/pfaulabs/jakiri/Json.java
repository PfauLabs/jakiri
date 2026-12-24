package io.pfaulabs.jakiri;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * Minimal, strict, dependency-free RFC 8259 JSON parser and deterministic serializer.
 */
@UtilityClass
final class Json {
    private static final int MAX_DEPTH = 256;

    sealed interface Value permits Obj, Arr, Str, Num, Bool, Null {}

    record Obj(Map<String, Value> fields) implements Value {
        Obj {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        @Nullable String string(String key) {
            return fields.get(key) instanceof Str s ? s.value() : null;
        }

        String requireString(String key) {
            var s = string(key);
            if (s == null) {
                throw new IllegalArgumentException("Expected string field '" + key + "'");
            }
            return s;
        }

        @Nullable Integer intOrNull(String key) {
            return fields.get(key) instanceof Num n ? n.asInt() : null;
        }

        int intOr(String key, int fallback) {
            var v = intOrNull(key);
            return v != null ? v : fallback;
        }

        boolean boolOr(String key, boolean fallback) {
            return fields.get(key) instanceof Bool b ? b.value() : fallback;
        }

        Arr array(String key) {
            return fields.get(key) instanceof Arr a ? a : Arr.EMPTY;
        }

        @Nullable Obj object(String key) {
            return fields.get(key) instanceof Obj o ? o : null;
        }

        List<String> stringList(String key) {
            var arr = array(key);
            var out = new ArrayList<String>(arr.items().size());
            for (var item : arr.items()) {
                if (item instanceof Str s) {
                    out.add(s.value());
                }
            }
            return List.copyOf(out);
        }
    }

    record Arr(List<Value> items) implements Value {
        static final Arr EMPTY = new Arr(List.of());

        Arr {
            items = List.copyOf(items);
        }
    }

    private record Str(String value) implements Value {}

    private record Num(String raw) implements Value {
        private int asInt() {
            try {
                if (raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) {
                    return new BigDecimal(raw).intValueExact();
                }
                return Integer.parseInt(raw);
            } catch (ArithmeticException | NumberFormatException e) {
                throw new IllegalArgumentException("Expected 32-bit integer JSON number, got '" + raw + "'", e);
            }
        }
    }

    private record Bool(boolean value) implements Value {}

    record Null() implements Value {
        static final Null INSTANCE = new Null();
    }

    static Value parse(String text) {
        var parser = new Parser(text);
        var value = parser.parseValue();
        parser.skipWs();
        if (!parser.eof()) {
            throw new IllegalArgumentException("Unexpected trailing JSON content at index " + parser.pos);
        }
        return value;
    }

    static Obj parseObject(String text) {
        if (parse(text) instanceof Obj o) {
            return o;
        }
        throw new IllegalArgumentException("Expected JSON object");
    }

    static String stringifyPretty(Value value) {
        var sb = new StringBuilder(256);
        write(value, sb, 0);
        sb.append('\n');
        return sb.toString();
    }

    static ObjBuilder obj() {
        return new ObjBuilder();
    }

    static ArrBuilder arr() {
        return new ArrBuilder();
    }

    private static Value of(@Nullable String s) {
        return s == null ? Null.INSTANCE : new Str(s);
    }

    static final class ObjBuilder {
        private final Map<String, Value> map = new LinkedHashMap<>();

        ObjBuilder put(String key, Value value) {
            map.put(key, value);
            return this;
        }

        ObjBuilder put(String key, @Nullable String value) {
            return put(key, of(value));
        }

        ObjBuilder put(String key, long value) {
            return put(key, new Num(Long.toString(value)));
        }

        ObjBuilder put(String key, boolean value) {
            return put(key, new Bool(value));
        }

        ObjBuilder putStrings(String key, List<String> values) {
            var b = arr();
            for (var s : values) {
                b.add(of(s));
            }
            return put(key, b.build());
        }

        Obj build() {
            return new Obj(map);
        }
    }

    static final class ArrBuilder {
        private final List<Value> list = new ArrayList<>();

        ArrBuilder add(Value value) {
            list.add(value);
            return this;
        }

        Arr build() {
            return new Arr(list);
        }
    }

    private static void write(Value value, StringBuilder sb, int indent) {
        switch (value) {
            case Null ignored -> sb.append("null");
            case Bool b -> sb.append(b.value());
            case Num n -> sb.append(n.raw());
            case Str s -> writeString(s.value(), sb);
            case Arr a -> {
                if (a.items().isEmpty()) {
                    sb.append("[]");
                    return;
                }
                sb.append('[');
                for (var i = 0; i < a.items().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append('\n').repeat(' ', indent + 2);
                    write(a.items().get(i), sb, indent + 2);
                }
                sb.append('\n').repeat(' ', indent).append(']');
            }
            case Obj o -> {
                if (o.fields().isEmpty()) {
                    sb.append("{}");
                    return;
                }
                sb.append('{');
                var i = 0;
                for (var e : o.fields().entrySet()) {
                    if (i++ > 0) {
                        sb.append(',');
                    }
                    sb.append('\n').repeat(' ', indent + 2);
                    writeString(e.getKey(), sb);
                    sb.append(": ");
                    write(e.getValue(), sb, indent + 2);
                }
                sb.append('\n').repeat(' ', indent).append('}');
            }
        }
    }

    // jakiri-ignore[repeated-logic]: MavenModelJsonWriter runs in Maven without the engine, and this is no public API
    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Parser {
        private final String s;
        private int pos;
        private int depth;

        boolean eof() {
            return pos >= s.length();
        }

        void skipWs() {
            while (pos < s.length()) {
                var c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Value parseValue() {
            skipWs();
            if (eof()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            var c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> new Str(parseString());
                case 't' -> expectLiteral("true", new Bool(true));
                case 'f' -> expectLiteral("false", new Bool(false));
                case 'n' -> expectLiteral("null", Null.INSTANCE);
                default -> {
                    if (c == '-' || isAsciiDigit(c)) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char '" + c + "' at index " + pos);
                }
            };
        }

        private Value expectLiteral(String lit, Value result) {
            if (s.startsWith(lit, pos)) {
                pos += lit.length();
                return result;
            }
            throw new IllegalArgumentException("Expected '" + lit + "' at index " + pos);
        }

        private Obj parseObject() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            try {
                pos++; // '{'
                var map = new LinkedHashMap<String, Value>();
                skipWs();
                if (!eof() && s.charAt(pos) == '}') {
                    pos++;
                    return new Obj(map);
                }
                while (true) {
                    skipWs();
                    if (eof() || s.charAt(pos) != '"') {
                        throw new IllegalArgumentException("Expected object key string at index " + pos);
                    }
                    var key = parseString();
                    skipWs();
                    if (eof() || s.charAt(pos) != ':') {
                        throw new IllegalArgumentException("Expected ':' at index " + pos);
                    }
                    pos++;
                    map.put(key, parseValue());
                    skipWs();
                    if (eof()) {
                        throw new IllegalArgumentException("Unterminated JSON object");
                    }
                    var next = s.charAt(pos);
                    if (next == ',') {
                        pos++;
                    } else if (next == '}') {
                        pos++;
                        return new Obj(map);
                    } else {
                        throw new IllegalArgumentException("Expected ',' or '}' at index " + pos);
                    }
                }
            } finally {
                depth--;
            }
        }

        private Arr parseArray() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            try {
                pos++; // '['
                var items = new ArrayList<Value>();
                skipWs();
                if (!eof() && s.charAt(pos) == ']') {
                    pos++;
                    return Arr.EMPTY;
                }
                while (true) {
                    items.add(parseValue());
                    skipWs();
                    if (eof()) {
                        throw new IllegalArgumentException("Unterminated JSON array");
                    }
                    var next = s.charAt(pos);
                    if (next == ',') {
                        pos++;
                    } else if (next == ']') {
                        pos++;
                        return new Arr(items);
                    } else {
                        throw new IllegalArgumentException("Expected ',' or ']' at index " + pos);
                    }
                }
            } finally {
                depth--;
            }
        }

        private String parseString() {
            pos++; // '"'
            var len = s.length();
            var start = pos;
            while (pos < len) {
                var c = s.charAt(pos);
                if (c == '"') {
                    var result = s.substring(start, pos);
                    pos++;
                    return result;
                }
                if (c == '\\') {
                    break;
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char in JSON string");
                }
                pos++;
            }
            if (pos >= len) {
                throw new IllegalArgumentException("Unterminated JSON string");
            }
            var sb = new StringBuilder(pos - start + 16);
            sb.append(s, start, pos);
            while (pos < len) {
                var c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    appendEscape(sb, len);
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char in JSON string");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private void appendEscape(StringBuilder sb, int len) {
            if (pos >= len) {
                throw new IllegalArgumentException("Unterminated escape in JSON string");
            }
            var esc = s.charAt(pos++);
            switch (esc) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case '/' -> sb.append('/');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    if (pos + 4 > len) {
                        throw new IllegalArgumentException("Incomplete unicode escape");
                    }
                    try {
                        sb.append((char) HexFormat.fromHexDigits(s, pos, pos + 4));
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("Invalid unicode escape at index " + pos, e);
                    }
                    pos += 4;
                }
                default -> throw new IllegalArgumentException("Invalid JSON escape '\\" + esc + "'");
            }
        }

        private Num parseNumber() {
            var start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (eof() || !isAsciiDigit(s.charAt(pos))) {
                throw new IllegalArgumentException("Invalid JSON number at index " + start);
            }
            if (s.charAt(pos) == '0') {
                pos++;
            } else {
                while (!eof() && isAsciiDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!eof() && s.charAt(pos) == '.') {
                pos++;
                if (eof() || !isAsciiDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid JSON fractional number at index " + start);
                }
                while (!eof() && isAsciiDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!eof() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (!eof() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (eof() || !isAsciiDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid JSON exponent at index " + start);
                }
                while (!eof() && isAsciiDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            return new Num(s.substring(start, pos));
        }
    }
}
