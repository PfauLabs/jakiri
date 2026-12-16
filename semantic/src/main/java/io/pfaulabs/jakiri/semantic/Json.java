package io.pfaulabs.jakiri.semantic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal, strict, dependency-free RFC 8259 JSON parser and deterministic serializer.
 */
public final class Json {
    private Json() {}

    public sealed interface Value permits Obj, Arr, Str, Num, Bool, Null {}

    public record Obj(Map<String, Value> fields) implements Value {
        public Obj {
            fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }

        public String string(String key) {
            Value v = fields.get(key);
            if (v instanceof Str s) {
                return s.value();
            }
            return null;
        }

        public String requireString(String key) {
            String s = string(key);
            if (s == null) {
                throw new IllegalArgumentException("Expected string field '" + key + "'");
            }
            return s;
        }

        public Integer intOrNull(String key) {
            Value v = fields.get(key);
            if (v instanceof Num n) {
                return (int) n.asLong();
            }
            return null;
        }

        public int intOr(String key, int fallback) {
            Integer v = intOrNull(key);
            return v != null ? v : fallback;
        }

        public boolean boolOr(String key, boolean fallback) {
            Value v = fields.get(key);
            if (v instanceof Bool b) {
                return b.value();
            }
            return fallback;
        }

        public Arr array(String key) {
            Value v = fields.get(key);
            if (v instanceof Arr a) {
                return a;
            }
            return new Arr(List.of());
        }

        public Obj object(String key) {
            Value v = fields.get(key);
            if (v instanceof Obj o) {
                return o;
            }
            return null;
        }

        public List<String> stringList(String key) {
            Arr arr = array(key);
            List<String> out = new ArrayList<>(arr.items().size());
            for (Value item : arr.items()) {
                if (item instanceof Str s) {
                    out.add(s.value());
                }
            }
            return List.copyOf(out);
        }
    }

    public record Arr(List<Value> items) implements Value {
        public Arr {
            items = List.copyOf(items);
        }
    }

    private record Str(String value) implements Value {}

    private record Num(String raw) implements Value {
        private long asLong() {
            return Long.parseLong(raw);
        }
    }

    private record Bool(boolean value) implements Value {}

    public record Null() implements Value {
        public static final Null INSTANCE = new Null();
    }

    static Value parse(String text) {
        Parser parser = new Parser(text);
        Value value = parser.parseValue();
        parser.skipWs();
        if (!parser.eof()) {
            throw new IllegalArgumentException("Unexpected trailing JSON content at index " + parser.pos);
        }
        return value;
    }

    public static Obj parseObject(String text) {
        Value v = parse(text);
        if (v instanceof Obj o) {
            return o;
        }
        throw new IllegalArgumentException("Expected JSON object");
    }

    public static String stringifyPretty(Value value) {
        StringBuilder sb = new StringBuilder(256);
        write(value, sb, 0);
        sb.append('\n');
        return sb.toString();
    }

    public static ObjBuilder obj() {
        return new ObjBuilder();
    }

    public static ArrBuilder arr() {
        return new ArrBuilder();
    }

    private static Value of(String s) {
        return s == null ? Null.INSTANCE : new Str(s);
    }

    public static final class ObjBuilder {
        private final Map<String, Value> map = new LinkedHashMap<>();

        public ObjBuilder put(String key, Value value) {
            map.put(key, value == null ? Null.INSTANCE : value);
            return this;
        }

        public ObjBuilder put(String key, String value) {
            return put(key, of(value));
        }

        public ObjBuilder put(String key, long value) {
            return put(key, new Num(Long.toString(value)));
        }

        public ObjBuilder put(String key, boolean value) {
            return put(key, new Bool(value));
        }

        public ObjBuilder putStrings(String key, List<String> values) {
            ArrBuilder b = arr();
            for (String s : values) {
                b.add(of(s));
            }
            return put(key, b.build());
        }

        public Obj build() {
            return new Obj(map);
        }
    }

    public static final class ArrBuilder {
        private final List<Value> list = new ArrayList<>();

        public ArrBuilder add(Value value) {
            list.add(value == null ? Null.INSTANCE : value);
            return this;
        }

        public Arr build() {
            return new Arr(list);
        }
    }

    private static final String SPACES = " ".repeat(64);

    private static void appendIndent(StringBuilder sb, int indent) {
        int remaining = indent;
        while (remaining > 0) {
            int chunk = Math.min(remaining, SPACES.length());
            sb.append(SPACES, 0, chunk);
            remaining -= chunk;
        }
    }

    private static void write(Value value, StringBuilder sb, int indent) {
        switch (value) {
            case Null ignored -> sb.append("null");
            case Bool b -> sb.append(b.value() ? "true" : "false");
            case Num n -> sb.append(n.raw());
            case Str s -> writeString(s.value(), sb);
            case Arr a -> {
                if (a.items().isEmpty()) {
                    sb.append("[]");
                    return;
                }
                sb.append('[');
                for (int i = 0; i < a.items().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append('\n');
                    appendIndent(sb, indent + 2);
                    write(a.items().get(i), sb, indent + 2);
                }
                sb.append('\n');
                appendIndent(sb, indent);
                sb.append(']');
            }
            case Obj o -> {
                if (o.fields().isEmpty()) {
                    sb.append("{}");
                    return;
                }
                sb.append('{');
                int i = 0;
                for (Map.Entry<String, Value> e : o.fields().entrySet()) {
                    if (i++ > 0) {
                        sb.append(',');
                    }
                    sb.append('\n');
                    appendIndent(sb, indent + 2);
                    writeString(e.getKey(), sb);
                    sb.append(": ");
                    write(e.getValue(), sb, indent + 2);
                }
                sb.append('\n');
                appendIndent(sb, indent);
                sb.append('}');
            }
        }
    }

    private static void writeString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        boolean eof() {
            return pos >= s.length();
        }

        void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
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
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> new Str(parseString());
                case 't' -> expectLiteral("true", new Bool(true));
                case 'f' -> expectLiteral("false", new Bool(false));
                case 'n' -> expectLiteral("null", Null.INSTANCE);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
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
            pos++; // '{'
            Map<String, Value> map = new LinkedHashMap<>();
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
                String key = parseString();
                skipWs();
                if (eof() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at index " + pos);
                }
                pos++;
                Value val = parseValue();
                map.put(key, val);
                skipWs();
                if (eof()) {
                    throw new IllegalArgumentException("Unterminated JSON object");
                }
                char next = s.charAt(pos);
                if (next == ',') {
                    pos++;
                } else if (next == '}') {
                    pos++;
                    return new Obj(map);
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}' at index " + pos);
                }
            }
        }

        private Arr parseArray() {
            pos++; // '['
            List<Value> items = new ArrayList<>();
            skipWs();
            if (!eof() && s.charAt(pos) == ']') {
                pos++;
                return new Arr(items);
            }
            while (true) {
                items.add(parseValue());
                skipWs();
                if (eof()) {
                    throw new IllegalArgumentException("Unterminated JSON array");
                }
                char next = s.charAt(pos);
                if (next == ',') {
                    pos++;
                } else if (next == ']') {
                    pos++;
                    return new Arr(items);
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']' at index " + pos);
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            int len = s.length();
            int start = pos;
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == '"') {
                    String result = s.substring(start, pos);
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
            StringBuilder sb = new StringBuilder(pos - start + 16);
            sb.append(s, start, pos);
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new IllegalArgumentException("Unterminated escape in JSON string");
                    }
                    char esc = s.charAt(pos++);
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
                            String hex = s.substring(pos, pos + 4);
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON escape '\\" + esc + "'");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control char in JSON string");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Num parseNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (eof() || !Character.isDigit(s.charAt(pos))) {
                throw new IllegalArgumentException("Invalid JSON number at index " + start);
            }
            if (s.charAt(pos) == '0') {
                pos++;
            } else {
                while (!eof() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!eof() && s.charAt(pos) == '.') {
                pos++;
                if (eof() || !Character.isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid JSON fractional number at index " + start);
                }
                while (!eof() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (!eof() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (!eof() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (eof() || !Character.isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid JSON exponent at index " + start);
                }
                while (!eof() && Character.isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            return new Num(s.substring(start, pos));
        }
    }
}
