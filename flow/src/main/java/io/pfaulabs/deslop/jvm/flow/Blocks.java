package io.pfaulabs.deslop.jvm.flow;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** The instructions of a method cut into blocks that run from the first instruction to the last. */
final class Blocks {
    /**
     * Instructions that always run one after the other.
     *
     * @param handlers the blocks that an exception inside of this one may go to
     */
    record Block(int from, int to, List<Integer> next, List<Integer> handlers) {}

    private final List<Block> all = new ArrayList<>();
    private final int[] blockAt;

    Blocks(Method method) {
        var code = method.code();
        var bounds = bounds(method);
        blockAt = new int[code.size() + 1];
        for (var i = 0; i + 1 < bounds.size() && bounds.get(i) < code.size(); i++) {
            blockAt[bounds.get(i)] = i;
        }
        for (var i = 0; i + 1 < bounds.size() && bounds.get(i) < code.size(); i++) {
            int from = bounds.get(i);
            int to = bounds.get(i + 1);
            var last = code.get(to - 1);
            var next = new ArrayList<Integer>();
            if (last.fallsThrough() && to < code.size()) {
                next.add(blockAt[to]);
            }
            if (last.target() != Instruction.NONE) {
                next.add(blockAt[last.target()]);
            }
            var handlers = method.handlersAt(from).stream()
                    .map(r -> blockAt[r.handler()])
                    .distinct()
                    .toList();
            all.add(new Block(from, to, next, handlers));
        }
    }

    /** Where the blocks start, and the end of the code. */
    private static List<Integer> bounds(Method method) {
        var code = method.code();
        var starts = new TreeSet<Integer>();
        starts.add(0);
        for (var i = 0; i < code.size(); i++) {
            var instruction = code.get(i);
            if (instruction.target() != Instruction.NONE) {
                starts.add(instruction.target());
            }
            if (instruction.op() == Op.JUMP_IF || !instruction.fallsThrough()) {
                starts.add(i + 1);
            }
        }
        for (var region : method.regions()) {
            starts.add(region.from());
            starts.add(region.to());
            starts.add(region.handler());
        }
        starts.add(code.size());
        return List.copyOf(starts);
    }

    int size() {
        return all.size();
    }

    Block get(int index) {
        return all.get(index);
    }

    /** The block that starts at an instruction. */
    int startingAt(int instruction) {
        return blockAt[instruction];
    }
}
