package io.pfaulabs.jakiri;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

final class JsonTest {
    @Nested
    class ParsingAndSerialization {
        @Test
        void roundTripsNestedStructuresAndEscapes() {
            var original = Json.obj()
                    .put("name", "jakiri \"邪切り\"\nline2\t\\slash")
                    .put("version", 1)
                    .put("enabled", true)
                    .put("missing", (String) null)
                    .putStrings("rules", List.of("unwired-code", "pass-through"))
                    .put("nested", Json.obj().put("count", -42).build())
                    .build();

            var rendered = Json.stringifyPretty(original);
            var parsed = Json.parseObject(rendered);

            assertThat(rendered).endsWith("\n");
            assertThat(parsed.requireString("name")).isEqualTo("jakiri \"邪切り\"\nline2\t\\slash");
            assertThat(parsed.intOr("version", -1)).isEqualTo(1);
            assertThat(parsed.boolOr("enabled", false)).isTrue();
            assertThat(parsed.string("missing")).isNull();
            assertThat(parsed.stringList("rules")).containsExactly("unwired-code", "pass-through");
            var nested = parsed.object("nested");
            assertThat(nested).isNotNull();
            assertThat(nested.intOr("count", 0)).isEqualTo(-42);
        }

        @Test
        void decodesUnicodeEscapesAndExponents() {
            var obj = Json.parseObject("{\"sym\":\"\\u90aa\\u5207\",\"num\":1e2,\"neg\":-3.5}");

            assertThat(obj.requireString("sym")).isEqualTo("邪切");
            assertThat(obj.intOrNull("num")).isEqualTo(100);
            assertThat(obj.fields()).containsKeys("sym", "num", "neg");
        }
    }

    @Nested
    class StrictValidation {
        @ParameterizedTest
        @ValueSource(
                strings = {
                    "",
                    "{",
                    "{\"a\": }",
                    "{\"a\": 1} trailing",
                    "{\"a\": 'single'}",
                    "{\"a\": 01}",
                    "[1, 2,]",
                    "\"unterminated",
                    "\"\\u+001\"",
                    "{\"a\": \u0661}"
                })
        void rejectsMalformedJson(String invalid) {
            assertThatThrownBy(() -> Json.parse(invalid)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void rejectsNonObjectInParseObject() {
            assertThatThrownBy(() -> Json.parseObject("[1, 2]"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Expected JSON object");
        }

        @Test
        void rejectsExcessiveNestingDepth() {
            var deep = "[".repeat(300) + "]".repeat(300);
            assertThatThrownBy(() -> Json.parse(deep))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("nesting depth");
        }
    }
}
