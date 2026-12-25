package io.pfaulabs.jakiri.semantic;

import static org.assertj.core.api.Assertions.assertThat;

import io.pfaulabs.jakiri.semantic.Facts.UniqueKey;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class SchemaReaderTest {
    private static SchemaReader read(String sql) {
        var reader = new SchemaReader();
        reader.read(sql);
        return reader;
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '#',
            value = {
                "create table t (a int unique, b int)                                      | t(a)",
                "create table t (a int primary key, b int)                                 | t(a)",
                "CREATE TABLE IF NOT EXISTS `t` (`a` int, UNIQUE KEY `one` (`b`, `a`))     | t(a,b)",
                "create table \"s\".\"T\" (\"A\" int, constraint \"one\" unique (\"A\"))   | t(a)",
                "create table t (a int unique references users (id))                       | t(a)",
                "create table t (a decimal(10, 2) not null, unique (a, b))                 | t(a,b)",
                "create unique index on t (a)                                              | t(a)",
                "create unique index if not exists one on s.t using btree (lower(a), b)    | t(a,b)",
                "alter table t add constraint one unique (a)                               | t(a)",
                "alter table only t add column a int unique                                | t(a)",
                "alter table t add b int, add unique (a)                                   | t(a)",
                "create unique nonclustered index one on t (a)                             | t(a)",
                "create table t (a text unique comment 'Mail (login)', b int)            | t(a)",
                "create table t (a int comment '1) new 2) old', unique key one (a))      | t(a)",
                "insert into p values ('/a/*'); alter table t add unique (a); --*/        | t(a)",
                "create table t (a int unique); alter table t rename column a to b         | t(b)",
                "create table t (b int, UNIQUE KEY `uk-a` USING BTREE (`a`))               | t(a)",
                "alter table t add unique index uk using btree (a)                         | t(a)",
                "insert into p values ('C:\\data\\'); alter table t add unique (a); -- '  | t(a)",
                "select 1 like 'x' escape '\\' ; alter table t add unique (a); -- '       | t(a)",
                "insert into p values ('it\\'s (a'); alter table t add unique (a)         | t(a)",
                "insert into p values (\"don't\"); alter table t add unique (a); -- '     | t(a)",
                "alter table t change a b int; create table t (a int unique)               | t(b)",
                "create table t (a int unique); alter table t rename to u                  | u(a)",
            })
    void findsTheKey(String sql, String key) {
        assertThat(read(sql).uniqueKeys().stream().map(k -> k.table() + "(" + String.join(",", k.columns()) + ")"))
                .contains(key);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '#',
            value = {
                "create table t (a int) -- unique (a)",
                "create table t (a int /* unique */)",
                "create index one on t (a)",
                "create table t (is_unique int)",
                "insert into t values ('create table t (a int unique)')",
            })
    void findsNoKey(String sql) {
        assertThat(read(sql).uniqueKeys()).isEmpty();
    }

    @Test
    void endsAStatementAtGo() {
        assertThat(read("alter table t add a int\nGO\nalter table u add unique (b)\nGO\n")
                        .uniqueKeys())
                .containsExactly(new UniqueKey("u", Set.of("b")));
    }

    @Test
    void leavesOutCommentsOfMySql() {
        assertThat(read("create table t (\n# the user's name\na int, # it's odd\nunique (a));")
                        .uniqueKeys())
                .containsExactly(new UniqueKey("t", Set.of("a")));
    }

    @Test
    void knowsNoTableThatOnlyGetsANewName() {
        assertThat(read("alter table a rename to b; create table c (x int); alter table c rename to d")
                        .tables())
                .containsExactly("c", "d");
    }

    /// Lines without anything are what is left of comments.
    @Test
    @Timeout(10)
    void readsLongComments() {
        assertThat(read("-- insert into p values (1);\n".repeat(100_000) + "create table t (a int);")
                        .tables())
                .containsExactly("t");
    }

    /// Paths in texts look like the start of a comment. The file has 2 MB.
    @Test
    @Timeout(10)
    void readsBigScripts() {
        assertThat(read("insert into p values (1, '/api/v1/things/*');\n".repeat(50_000) + "create table t (a int);")
                        .tables())
                .containsExactly("t");
    }

    @Test
    void knowsTheTables() {
        assertThat(read("create table public.a (x int); CREATE TABLE \"b\" (x int); alter table c add x int")
                        .tables())
                .containsExactly("a", "b");
    }
}
