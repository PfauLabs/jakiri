package demo.store;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

@NullMarked
@Schema
public final class InertHolder {
    @org.jetbrains.annotations.NotNull
    public final String tag;

    @SuppressWarnings("unchecked")
    public InertHolder(String tag) {
        this.tag = tag;
    }

    @org.jspecify.annotations.Nullable
    public String jspecify() {
        return tag;
    }

    @javax.annotation.Nonnull
    public String jsr305() {
        return tag;
    }

    @jakarta.annotation.Nullable
    public String jakartaNullable() {
        return tag;
    }

    @org.checkerframework.checker.nullness.qual.NonNull
    public String checker() {
        return tag;
    }

    @edu.umd.cs.findbugs.annotations.CheckForNull
    public String spotbugs() {
        return tag;
    }

    @androidx.annotation.NonNull
    public String androidX() {
        return tag;
    }

    @org.springframework.lang.Nullable
    public String springLang() {
        return tag;
    }

    @org.eclipse.jdt.annotation.NonNull
    public String eclipse() {
        return tag;
    }

    @Deprecated
    @com.google.errorprone.annotations.CanIgnoreReturnValue
    @com.google.common.annotations.VisibleForTesting
    public String staticAnalysis() {
        return tag;
    }
}
