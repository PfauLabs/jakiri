package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.BindingPatternTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ConstantCaseLabelTree;
import com.sun.source.tree.DeconstructionPatternTree;
import com.sun.source.tree.DefaultCaseLabelTree;
import com.sun.source.tree.PatternCaseLabelTree;
import com.sun.source.util.TreePath;
import io.pfaulabs.deslop.jvm.flow.Op;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Label;
import io.pfaulabs.jakiri.semantic.CodeEmitter.Span;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.VariableElement;
import lombok.RequiredArgsConstructor;

/** Rewrites patterns and the labels of a {@code switch} as tests and jumps. */
@RequiredArgsConstructor
final class PatternLowering {
    private static final String MATCH_EXCEPTION = "java.lang.MatchException";

    private final MethodLowering method;
    private final CodeEmitter out;

    /** Goes to {@code yes} with the variables of the pattern set, or to {@code no}. */
    void match(TreePath pattern, int value, Label yes, Label no, Span span) {
        switch (pattern.getLeaf()) {
            case BindingPatternTree binding -> {
                var variable = new TreePath(pattern, binding.getVariable());
                var matches = new Label();
                var type = binding.getVariable().getType();
                var test = type == null
                        ? out.put(Op.UNKNOWN, List.of(), "", "boolean", "", true, span)
                        : method.isInstance(value, new TreePath(variable, type), pattern.getLeaf());
                out.jumpIf(test, matches, false, span);
                out.jump(no);
                out.bind(matches);
                if (method.elementAt(variable) instanceof VariableElement declared) {
                    out.move(method.declare(declared), value, span);
                }
                out.jump(yes);
            }
            case DeconstructionPatternTree record -> {
                var test = method.isInstance(value, new TreePath(pattern, record.getDeconstructor()), record);
                var next = new Label();
                out.jumpIf(test, next, false, span);
                out.jump(no);
                for (var nested : record.getNestedPatterns()) {
                    out.bind(next);
                    next = new Label();
                    var component = out.put(Op.UNKNOWN, List.of(), "", "", "", true, Span.NOWHERE);
                    match(new TreePath(pattern, nested), component, next, no, Span.NOWHERE);
                }
                out.bind(next);
                out.jump(yes);
            }
            default -> out.jump(yes);
        }
    }

    /** Tests the labels of the cases in turn and returns where the body of each case starts. */
    List<Label> dispatch(TreePath path, int value, List<? extends CaseTree> cases, Label end, boolean isExpression) {
        var bodies = new ArrayList<Label>();
        Label otherwise = null;
        for (var each : cases) {
            var casePath = new TreePath(path, each);
            var body = new Label();
            bodies.add(body);
            for (var label : each.getLabels()) {
                var labelPath = new TreePath(casePath, label);
                var next = new Label();
                switch (label) {
                    case DefaultCaseLabelTree ignored -> otherwise = body;
                    case ConstantCaseLabelTree constant -> {
                        var expected = method.value(new TreePath(labelPath, constant.getConstantExpression()));
                        var span = method.span(constant);
                        var test = out.put(Op.BINARY, List.of(value, expected), "==", "boolean", "", true, span);
                        out.jumpIf(test, body, true, span);
                    }
                    case PatternCaseLabelTree pattern -> {
                        var guard = each.getGuard();
                        var matches = guard == null ? body : new Label();
                        match(new TreePath(labelPath, pattern.getPattern()), value, matches, next, Span.NOWHERE);
                        if (guard != null) {
                            out.bind(matches);
                            method.condition(new TreePath(casePath, guard), body, next);
                        }
                    }
                    default -> {
                        // No other labels exist.
                    }
                }
                out.bind(next);
            }
        }
        if (otherwise != null) {
            out.jump(otherwise);
        } else if (isExpression) {
            var error = out.put(Op.UNKNOWN, List.of(), "", MATCH_EXCEPTION, "", true, Span.NOWHERE);
            out.run(Op.THROW, List.of(error), "switch", MATCH_EXCEPTION, Span.NOWHERE);
        } else {
            out.jump(end);
        }
        return bodies;
    }
}
