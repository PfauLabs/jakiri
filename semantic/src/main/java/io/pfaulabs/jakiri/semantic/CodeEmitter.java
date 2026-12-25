package io.pfaulabs.jakiri.semantic;

import static io.pfaulabs.deslop.jvm.flow.Instruction.NONE;

import io.pfaulabs.deslop.jvm.flow.Instruction;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.deslop.jvm.flow.Region;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Collects the instructions of one method: registers, jump labels and the regions that handlers cover. */
final class CodeEmitter {
    /** A place in the code that jumps can go to before it is known. */
    static final class Label {
        private int at = NONE;
    }

    /** The part of the source that instructions stand for. */
    record Span(int start, int end) {
        static final Span NOWHERE = new Span(NONE, NONE);
    }

    private record Draft(Instruction instruction, @Nullable Label target) {}

    private record Handler(Label label, List<String> types) {}

    private record Interval(int from, int to) {}

    /** The code that some handlers cover. It has gaps where a jump out of it runs the {@code finally} of a try. */
    final class Coverage {
        private final List<Interval> intervals = new ArrayList<>();
        private final List<Handler> handlers = new ArrayList<>();
        private int openedAt = code.size();

        void suspend() {
            if (code.size() > openedAt) {
                intervals.add(new Interval(openedAt, code.size()));
            }
        }

        void resume() {
            openedAt = code.size();
        }

        void handler(Label label, List<String> types) {
            handlers.add(new Handler(label, types));
        }

        /** Ends the coverage. Inner ones have to be closed before those around them. */
        void close() {
            suspend();
            covered.add(this);
        }
    }

    private final List<Draft> code = new ArrayList<>();
    private final List<Coverage> covered = new ArrayList<>();
    private int registers;
    /** Whether a label points to the instruction that comes next. */
    private boolean endIsBound;

    int newRegister() {
        return registers++;
    }

    int registerCount() {
        return registers;
    }

    void bind(Label label) {
        label.at = code.size();
        endIsBound = true;
    }

    /** Starts a piece of code and returns the register it writes. */
    int put(Op op, List<Integer> args, String symbol, String type, String detail, boolean isImplicit, Span span) {
        var to = newRegister();
        add(op, to, args, symbol, type, detail, isImplicit, span, null);
        return to;
    }

    /** A value that nothing is known about but its type. */
    int unknown(String type, boolean isImplicit, Span span) {
        return put(Op.UNKNOWN, List.of(), "", type, "", isImplicit, span);
    }

    void run(Op op, List<Integer> args, String symbol, String type, Span span) {
        add(op, NONE, args, symbol, type, "", false, span, null);
    }

    void move(int to, int from, Span span) {
        add(Op.MOVE, to, List.of(from), "", "", "", false, span, null);
    }

    void constantTo(int to, String symbol, String type, Span span) {
        add(Op.CONSTANT, to, List.of(), symbol, type, "", true, span, null);
    }

    void jump(Label target) {
        add(Op.JUMP, NONE, List.of(), "", "", "", true, Span.NOWHERE, target);
    }

    void jumpIf(int condition, Label target, boolean isImplicit, Span span) {
        add(Op.JUMP_IF, NONE, List.of(condition), "", "", "", isImplicit, span, target);
    }

    private void add(
            Op op,
            int to,
            List<Integer> args,
            String symbol,
            String type,
            String detail,
            boolean isImplicit,
            Span span,
            @Nullable Label target) {
        endIsBound = false;
        code.add(new Draft(
                new Instruction(op, to, args, symbol, type, detail, NONE, isImplicit, span.start(), span.end()),
                target));
    }

    List<Instruction> code() {
        // The end of the method returns, unless nothing gets there.
        if (code.isEmpty() || endIsBound || code.getLast().instruction().op() != Op.RETURN) {
            run(Op.RETURN, List.of(), "", "", Span.NOWHERE);
        }
        return code.stream().map(CodeEmitter::resolve).toList();
    }

    private static Instruction resolve(Draft draft) {
        var label = draft.target();
        var i = draft.instruction();
        return label == null
                ? i
                : new Instruction(
                        i.op(),
                        i.to(),
                        i.args(),
                        i.symbol(),
                        i.type(),
                        i.detail(),
                        label.at,
                        i.isImplicit(),
                        i.start(),
                        i.end());
    }

    List<Region> regions() {
        var regions = new ArrayList<Region>();
        for (var coverage : covered) {
            for (var handler : coverage.handlers) {
                for (var interval : coverage.intervals) {
                    regions.add(new Region(interval.from(), interval.to(), handler.label().at, handler.types()));
                }
            }
        }
        return regions;
    }
}
