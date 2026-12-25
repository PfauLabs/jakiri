package io.pfaulabs.jakiri.semantic;

import io.pfaulabs.deslop.jvm.flow.CodeUnit;
import io.pfaulabs.deslop.jvm.flow.FieldInfo;
import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.LibraryMethod;
import io.pfaulabs.deslop.jvm.flow.Method;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Region;
import io.pfaulabs.deslop.jvm.flow.TypeInfo;
import io.pfaulabs.jakiri.semantic.UnitFactsCodec.BodyReader;
import io.pfaulabs.jakiri.semantic.UnitFactsCodec.BodyWriter;
import java.io.IOException;
import java.util.List;
import lombok.experimental.UtilityClass;

/** The part of {@link UnitFactsCodec} for the code of the methods. */
@UtilityClass
final class FlowCodec {
    static void write(BodyWriter w, CodeUnit unit) throws IOException {
        w.list(unit.methods(), FlowCodec::writeMethod);
        w.list(unit.types(), (out, t) -> {
            out.str(t.name());
            strings(out, t.supertypes());
            out.bool(t.isInterface());
            out.str(t.file());
        });
        w.list(unit.fields(), (out, f) -> {
            out.str(f.key());
            out.str(f.type());
            out.bools(f.isStatic(), f.isFinal(), f.isVolatile(), f.isEnumConstant());
        });
        w.list(unit.libraryMethods(), (out, m) -> {
            out.str(m.key());
            strings(out, m.thrown());
        });
    }

    static CodeUnit read(BodyReader r) throws IOException {
        return new CodeUnit(
                r.list(FlowCodec::readMethod),
                r.list(in -> new TypeInfo(in.reqStr(), strings(in), in.bool(), in.reqStr())),
                r.list(in -> new FieldInfo(in.reqStr(), in.reqStr(), in.bool(), in.bool(), in.bool(), in.bool())),
                r.list(in -> new LibraryMethod(in.reqStr(), strings(in))));
    }

    private static void strings(BodyWriter w, List<String> values) throws IOException {
        w.list(values, BodyWriter::str);
    }

    private static List<String> strings(BodyReader r) throws IOException {
        return r.list(BodyReader::reqStr);
    }

    private static void writeMethod(BodyWriter w, Method m) throws IOException {
        w.str(m.key());
        w.str(m.owner());
        w.str(m.name());
        w.str(m.enclosing());
        w.str(m.file());
        w.bools(m.isStatic(), m.isConstructor(), m.isAbstract(), m.isFunction());
        w.str(m.lock());
        w.str(m.returnType());
        strings(w, m.overrides());
        strings(w, m.thrown());
        w.i32(m.self());
        w.list(m.parameters(), BodyWriter::i32);
        w.list(m.captured(), BodyWriter::i32);
        w.list(m.locals(), (out, l) -> {
            out.i32(l.register());
            out.str(l.name());
            out.str(l.type());
        });
        w.i32(m.registers());
        w.list(m.code(), FlowCodec::writeInstruction);
        w.list(m.regions(), (out, region) -> {
            out.i32s(region.from(), region.to(), region.handler());
            strings(out, region.types());
        });
        w.i32s(m.start(), m.end());
    }

    private static Method readMethod(BodyReader r) throws IOException {
        return new Method(
                r.reqStr(),
                r.reqStr(),
                r.reqStr(),
                r.str(),
                r.reqStr(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.bool(),
                r.reqStr(),
                r.reqStr(),
                strings(r),
                strings(r),
                r.i32(),
                r.list(BodyReader::i32),
                r.list(BodyReader::i32),
                r.list(in -> new Method.Local(in.i32(), in.reqStr(), in.reqStr())),
                r.i32(),
                r.list(FlowCodec::readInstruction),
                r.list(in -> new Region(in.i32(), in.i32(), in.i32(), strings(in))),
                r.i32(),
                r.i32());
    }

    private static void writeInstruction(BodyWriter w, Instruction i) throws IOException {
        w.enm(i.op());
        w.i32(i.to());
        w.list(i.args(), BodyWriter::i32);
        w.str(i.symbol());
        w.str(i.type());
        w.str(i.detail());
        w.i32(i.target());
        w.bool(i.isImplicit());
        w.i32s(i.start(), i.end());
    }

    private static Instruction readInstruction(BodyReader r) throws IOException {
        return new Instruction(
                r.enm(Op.class),
                r.i32(),
                r.list(BodyReader::i32),
                r.reqStr(),
                r.reqStr(),
                r.reqStr(),
                r.i32(),
                r.bool(),
                r.i32(),
                r.i32());
    }
}
