package io.pfaulabs.jakiri.semantic;

import com.sun.source.tree.Tree;
import com.sun.source.util.TreeScanner;

/**
 * Short-circuiting AST scanner that stops traversing as soon as a subclass calls
 * {@link #markFound()}.
 */
abstract class TreePredicateScanner extends TreeScanner<Void, Void> {
    private boolean found;

    protected final Void markFound() {
        found = true;
        return null;
    }

    @Override
    public final Void scan(Tree tree, Void p) {
        return found ? null : super.scan(tree, p);
    }

    final boolean matches(Tree root) {
        scan(root, null);
        return found;
    }

    final boolean matchesAny(Iterable<? extends Tree> roots) {
        for (var root : roots) {
            scan(root, null);
            if (found) {
                return true;
            }
        }
        return false;
    }
}
