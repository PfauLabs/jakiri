package io.pfaulabs.deslop.jvm.flow;

/** A field of the program or of a library, by the key that instructions name it by. */
public record FieldInfo(
        String key, String type, boolean isStatic, boolean isFinal, boolean isVolatile, boolean isEnumConstant) {}
