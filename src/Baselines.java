import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Simpler exact algorithms, used to check PAST_MLCS and to compare running times. */
public final class Baselines {
    private Baselines() { }

    /** Equation (1): d-dimensional dynamic programming, O(n^d) memory. Returns the MLCS length. */
    public static int dynamicProgramming(String[] s) {
        int d = s.length;
        int[] stride = new int[d];
        int cells = 1;
        for (int i = d - 1; i >= 0; i--) {
            stride[i] = cells;
            cells = Math.multiplyExact(cells, s[i].length() + 1);
        }
        short[] table = new short[cells];
        int diagonal = Arrays.stream(stride).sum();
        int[] idx = new int[d];
        for (int cell = 0; cell < cells; cell++) {
            boolean border = false;
            for (int i = 0, rest = cell; i < d; i++) {
                idx[i] = rest / stride[i];
                rest %= stride[i];
                border |= idx[i] == 0;
            }
            if (border) continue;       // L = 0 when any prefix is empty
            char c = s[0].charAt(idx[0] - 1);
            boolean match = true;
            for (int i = 1; i < d && match; i++) match = s[i].charAt(idx[i] - 1) == c;
            if (match) {
                table[cell] = (short) (table[cell - diagonal] + 1);
            } else {
                short best = 0;
                for (int i = 0; i < d; i++) best = (short) Math.max(best, table[cell - stride[i]]);
                table[cell] = best;
            }
        }
        return table[cells - 1];
    }

    /**
     * Classic dominant-point method: expand a level, then remove dominated points by
     * pairwise comparison (the Minimal() step). Single-threaded. Returns the MLCS length.
     */
    public static int dominantPoints(String[] s, String alphabet) {
        SequenceSet set = new SequenceSet(s, alphabet);
        List<short[]> level = new ArrayList<>();
        level.add(new short[set.d]);
        int length = 0;
        while (true) {
            Map<java.nio.ShortBuffer, short[]> next = new LinkedHashMap<>();
            for (short[] p : level) {
                for (int c = 0; c < set.sigma; c++) {
                    short[] q = new short[set.d];
                    if (set.successor(p, c, q)) next.putIfAbsent(java.nio.ShortBuffer.wrap(q), q);
                }
            }
            if (next.isEmpty()) return length;
            level = minimal(new ArrayList<>(next.values()));
            length++;
        }
    }

    private static List<short[]> minimal(List<short[]> points) {
        List<short[]> kept = new ArrayList<>();
        for (short[] q : points) {
            boolean dominated = false;
            for (short[] p : points) {
                if (p != q && dominates(p, q)) { dominated = true; break; }
            }
            if (!dominated) kept.add(q);
        }
        return kept;
    }

    /** Points are distinct, so p <= q in every coordinate means p dominates q. */
    private static boolean dominates(short[] p, short[] q) {
        for (int i = 0; i < p.length; i++) if (p[i] > q[i]) return false;
        return true;
    }
}
