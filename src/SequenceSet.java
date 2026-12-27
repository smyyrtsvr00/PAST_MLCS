import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Input sequences plus two lookup tables that make each step O(d):
 *   next(i, pos, c)      : 1-based position of the first c after pos in sequence i (0 = none)
 *   remaining(i, pos, c) : how many times c still occurs after pos in sequence i
 */
public final class SequenceSet {
    public static final String DNA = "ACGT";

    public final String[] seqs;
    public final String alphabet;
    public final int d;       // number of sequences
    public final int sigma;   // alphabet size
    private final int stride; // table cells used by one sequence
    private final short[] next;
    private final short[] remaining;

    public SequenceSet(String[] seqs, String alphabet) {
        if (seqs.length == 0) throw new IllegalArgumentException("No sequences given");
        this.seqs = seqs;
        this.alphabet = alphabet;
        this.d = seqs.length;
        this.sigma = alphabet.length();
        int maxLen = 0;
        for (String s : seqs) maxLen = Math.max(maxLen, s.length());
        if (maxLen > Short.MAX_VALUE) throw new IllegalArgumentException("Sequence too long");
        this.stride = (maxLen + 1) * sigma;
        int cells = Math.multiplyExact(d, stride);
        next = new short[cells];
        remaining = new short[cells];

        for (int i = 0; i < d; i++) {
            String s = seqs[i];
            int base = i * stride;
            // Fill from right to left: row pos is row pos+1 updated with character s[pos].
            for (int pos = s.length() - 1; pos >= 0; pos--) {
                int row = base + pos * sigma;
                System.arraycopy(next, row + sigma, next, row, sigma);
                System.arraycopy(remaining, row + sigma, remaining, row, sigma);
                int c = alphabet.indexOf(s.charAt(pos));
                if (c < 0) throw new IllegalArgumentException(
                        "Character '" + s.charAt(pos) + "' is not in alphabet " + alphabet);
                next[row + c] = (short) (pos + 1);
                remaining[row + c]++;
            }
        }
    }

    /** Writes succ_c(p) into out. Returns false if some sequence has no c after p. */
    public boolean successor(short[] p, int c, short[] out) {
        for (int i = 0, base = c; i < d; i++, base += stride) {
            short q = next[base + p[i] * sigma];
            if (q == 0) return false;
            out[i] = q;
        }
        return true;
    }

    /** Equation (5): U(p, inf) = sum over characters of the minimum remaining count. */
    public int upperBound(short[] p) {
        int[] min = new int[sigma];
        java.util.Arrays.fill(min, Integer.MAX_VALUE);
        for (int i = 0, base = 0; i < d; i++, base += stride) {
            int row = base + p[i] * sigma;
            for (int c = 0; c < sigma; c++) {
                if (remaining[row + c] < min[c]) min[c] = remaining[row + c];
            }
        }
        int total = 0;
        for (int m : min) total += m;
        return total;
    }

    /** Reproducible uniformly random DNA sequences. */
    public static String[] random(int count, int length, long seed) {
        Random rnd = new Random(seed);
        String[] out = new String[count];
        char[] buf = new char[length];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < length; j++) buf[j] = DNA.charAt(rnd.nextInt(DNA.length()));
            out[i] = new String(buf);
        }
        return out;
    }

    /** Copies of one random ancestor in which each character is substituted with probability rate. */
    public static String[] similar(int count, int length, double rate, long seed) {
        String ancestor = random(1, length, seed)[0];
        Random rnd = new Random(seed + 1);
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            char[] c = ancestor.toCharArray();
            for (int j = 0; j < length; j++)
                if (rnd.nextDouble() < rate) c[j] = DNA.charAt(rnd.nextInt(DNA.length()));
            out[i] = new String(c);
        }
        return out;
    }

    /** Reads FASTA (lines starting with '>') or plain text with one sequence per line. */
    public static String[] load(Path file) throws IOException {
        List<String> out = new ArrayList<>();
        List<String> lines = Files.readAllLines(file);
        boolean fasta = lines.stream().anyMatch(l -> l.startsWith(">"));
        StringBuilder cur = new StringBuilder();
        for (String raw : lines) {
            String line = raw.trim();
            if (fasta && !line.startsWith(">")) { cur.append(line.toUpperCase()); continue; }
            if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            if (!fasta && !line.isEmpty()) out.add(line.toUpperCase());
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out.toArray(new String[0]);
    }
}
