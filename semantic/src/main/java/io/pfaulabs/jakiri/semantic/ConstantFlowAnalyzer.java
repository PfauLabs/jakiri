package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.EnhancedForLoopTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import io.pfaulabs.jakiri.semantic.Facts.ArgValue;
import io.pfaulabs.jakiri.semantic.Facts.BranchFact;
import io.pfaulabs.jakiri.semantic.Facts.BranchKind;
import java.util.ArrayList;
import java.util.HashSet; // determinism: lookup only
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Follows constants into calls: which constants a call passes, and where a method branches on a parameter it
 * never reassigns.
 */
@RequiredArgsConstructor
final class ConstantFlowAnalyzer {
    private static final Set<String> EMPTINESS_TESTS = Set.of("isEmpty", "isBlank", "isPresent");

    private final Trees trees;
    private final SymbolKeys symbols;

    /** The branches of each parameter of {@code node}, and the parameters it assigns, which are no longer the caller's. */
    record ParamFlow(List<List<BranchFact>> branches, Set<Element> reassigned) {
        static final ParamFlow NONE = new ParamFlow(List.of(), Set.of());

        List<BranchFact> branchesOf(int index) {
            return index < branches.size() ? branches.get(index) : List.of();
        }
    }

    ParamFlow analyzeParameters(MethodTree node, ExecutableElement method, TreePath methodPath, SourceLocator locator) {
        var body = node.getBody();
        if (body == null || method.getParameters().isEmpty()) {
            return ParamFlow.NONE;
        }
        var scanner = new BranchScanner(method.getParameters(), locator);
        AstTrees.scan(scanner, new TreePath(methodPath, body));
        var perParam = new ArrayList<List<BranchFact>>(method.getParameters().size());
        for (var i = 0; i < method.getParameters().size(); i++) {
            var param = method.getParameters().get(i);
            perParam.add(scanner.reassigned.contains(param) ? List.of() : scanner.found.get(i));
        }
        return new ParamFlow(perParam, scanner.reassigned);
    }

    /** One value per argument, or an empty list if the call passes nothing the caller's code settles. */
    List<ArgValue> argValues(
            List<? extends ExpressionTree> args,
            TreePath callPath,
            @Nullable ExecutableElement caller,
            Set<Element> reassigned) {
        List<ArgValue> values = null;
        for (var i = 0; i < args.size(); i++) {
            var value = argValue(new TreePath(callPath, args.get(i)), caller, reassigned);
            if (value.equals(ArgValue.OTHER) && values == null) {
                continue;
            }
            if (values == null) {
                values = new ArrayList<>(args.size());
                for (var before = 0; before < i; before++) {
                    values.add(ArgValue.OTHER);
                }
            }
            values.add(value);
        }
        return values == null ? List.of() : values;
    }

    private ArgValue argValue(TreePath rawPath, @Nullable ExecutableElement caller, Set<Element> reassigned) {
        var path = AstTrees.unwrapParensAndCastsPath(rawPath);
        var expr = (ExpressionTree) path.getLeaf();
        if (expr instanceof LiteralTree literal) {
            return switch (literal.getKind()) {
                case NULL_LITERAL -> ArgValue.constant("null");
                case BOOLEAN_LITERAL -> ArgValue.constant(String.valueOf(literal.getValue()));
                case STRING_LITERAL -> literal.getValue().equals("") ? ArgValue.constant("\"\"") : ArgValue.OTHER;
                default -> ArgValue.OTHER;
            };
        }
        if (AstTrees.isEmptyCollectionOrOptionalFactory(expr)) {
            return ArgValue.constant(expr.toString());
        }
        if (!(expr instanceof IdentifierTree || expr instanceof MemberSelectTree)
                || !(trees.getElement(path) instanceof VariableElement variable)) {
            return ArgValue.OTHER;
        }
        if (variable.getKind() == ElementKind.ENUM_CONSTANT) {
            return ArgValue.constant(symbols.memberKey(variable));
        }
        var index = caller == null || reassigned.contains(variable)
                ? -1
                : caller.getParameters().indexOf(variable);
        return index >= 0 ? ArgValue.forwarded(index) : ArgValue.OTHER;
    }

    /** {@code flag ? 1 : 0} turns the value into another one; no code of its own hangs on it. */
    private static boolean isConversion(ConditionalExpressionTree choice) {
        return AstTrees.unwrapParens(choice.getTrueExpression()) instanceof LiteralTree
                && AstTrees.unwrapParens(choice.getFalseExpression()) instanceof LiteralTree;
    }

    static boolean isEquality(BinaryTree binary) {
        return binary.getKind() == Tree.Kind.EQUAL_TO || binary.getKind() == Tree.Kind.NOT_EQUAL_TO;
    }

    private final class BranchScanner extends TreePathScanner<Void, Void> {
        private final List<? extends VariableElement> params;
        private final SourceLocator locator;
        final List<List<BranchFact>> found = new ArrayList<>();
        final Set<Element> reassigned = new HashSet<>();

        BranchScanner(List<? extends VariableElement> params, SourceLocator locator) {
            this.params = params;
            this.locator = locator;
            for (var ignored : params) {
                found.add(new ArrayList<>());
            }
        }

        @Override
        public Void visitIdentifier(IdentifierTree node, Void p) {
            var index = trees.getElement(getCurrentPath()) instanceof VariableElement ve ? params.indexOf(ve) : -1;
            if (index >= 0) {
                recordUse(index, params.get(index), node);
            }
            return super.visitIdentifier(node, p);
        }

        private void recordUse(int index, VariableElement param, IdentifierTree node) {
            var path = getCurrentPath();
            var parent = path.getParentPath();
            Tree use = node;
            while (parent.getLeaf() instanceof ParenthesizedTree) {
                use = parent.getLeaf();
                parent = parent.getParentPath();
            }
            var leaf = parent.getLeaf();
            if ((leaf instanceof AssignmentTree assignment && assignment.getVariable() == use)
                    || (leaf instanceof CompoundAssignmentTree compound && compound.getVariable() == use)
                    || (leaf instanceof UnaryTree unary && AstTrees.isStep(unary))) {
                reassigned.add(param);
                return;
            }
            var kind = branchKind(parent, use);
            if (kind != null && found.get(index).stream().noneMatch(b -> b.kind() == kind)) {
                found.get(index).add(new BranchFact(kind, locator.treePos(node)));
            }
        }

        private @Nullable BranchKind branchKind(TreePath parent, Tree use) {
            return switch (parent.getLeaf()) {
                case BinaryTree binary
                when isEquality(binary) -> {
                    var other = AstTrees.unwrapParens(
                            binary.getLeftOperand() == use ? binary.getRightOperand() : binary.getLeftOperand());
                    if (!decidesBranch(parent)) {
                        yield null;
                    }
                    if (other.getKind() == Tree.Kind.NULL_LITERAL) {
                        yield BranchKind.NULL;
                    }
                    var otherPath = new TreePath(parent, other);
                    yield trees.getElement(otherPath) instanceof VariableElement ve
                                    && ve.getKind() == ElementKind.ENUM_CONSTANT
                            ? BranchKind.ENUM
                            : null;
                }
                case SwitchTree ignored -> BranchKind.ENUM;
                case SwitchExpressionTree ignored -> BranchKind.ENUM;
                case EnhancedForLoopTree loop when loop.getExpression() == use -> BranchKind.EMPTY;
                case MemberSelectTree select
                when EMPTINESS_TESTS.contains(select.getIdentifier().toString()) ->
                    parent.getParentPath().getLeaf() instanceof MethodInvocationTree
                                    && decidesBranch(parent.getParentPath())
                            ? BranchKind.EMPTY
                            : null;
                default -> isCondition(parent, use) ? BranchKind.BOOLEAN : null;
            };
        }

        private static boolean decidesBranch(TreePath conditionPath) {
            return isCondition(conditionPath.getParentPath(), conditionPath.getLeaf());
        }

        /** {@code use} decides, alone or as an operand of {@code !}, {@code &&} and {@code ||}, what runs next. */
        private static boolean isCondition(TreePath parentPath, Tree use) {
            var child = use;
            for (var cur = parentPath; cur != null; cur = cur.getParentPath()) {
                var leaf = cur.getLeaf();
                switch (leaf) {
                    case ParenthesizedTree ignored -> {}
                    case UnaryTree unary when unary.getKind() == Tree.Kind.LOGICAL_COMPLEMENT -> {}
                    case BinaryTree binary
                    when binary.getKind() == Tree.Kind.CONDITIONAL_AND
                            || binary.getKind() == Tree.Kind.CONDITIONAL_OR -> {
                        if (binary.getLeftOperand() == child) {
                            return true;
                        }
                    }
                    case IfTree branch -> {
                        return branch.getCondition() == child;
                    }
                    case ConditionalExpressionTree choice -> {
                        return choice.getCondition() == child && !isConversion(choice);
                    }
                    case WhileLoopTree loop -> {
                        return loop.getCondition() == child;
                    }
                    case DoWhileLoopTree loop -> {
                        return loop.getCondition() == child;
                    }
                    case ForLoopTree loop -> {
                        return loop.getCondition() == child;
                    }
                    case CaseTree labeled -> {
                        return labeled.getGuard() == child;
                    }
                    default -> {
                        return false;
                    }
                }
                child = leaf;
            }
            return false;
        }
    }
}
