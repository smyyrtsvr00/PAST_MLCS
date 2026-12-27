import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/** Command line entry point: demo | verify | solve | bench. */
public final class Main {
    private static final long SEED = 303;
    private static final int RUNS = 5;
    private static final double SIMILAR_RATE = 0.02;

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);     // decimal points in CSV files, not commas
        String cmd = args.length == 0 ? "help" : args[0];
        if (cmd.equals("demo")) demo();
        else if (cmd.equals("verify")) verify();
        else if (cmd.equals("solve") && args.length == 2) {
            print(new PastMlcs(SequenceSet.load(Paths.get(args[1])), SequenceSet.DNA,
                    new PastMlcs.Config()).solve());
        } else if (cmd.equals("solve") && args.length == 3) {
            print(new PastMlcs(SequenceSet.random(Integer.parseInt(args[1]), Integer.parseInt(args[2]), SEED),
                    SequenceSet.DNA, new PastMlcs.Config()).solve());
        } else if (cmd.equals("bench")) bench(args.length > 1 ? args[1] : "all");
        else System.out.println("Usage:\n  java -cp out Main demo\n  java -cp out Main verify\n"
                + "  java -cp out Main solve <count> <length>\n  java -cp out Main solve <file>\n"
                + "  java -Xmx4g -cp out Main bench [length|count|threads|cache|beam|baseline|all]");
    }

    /** The two-sequence example used throughout the paper. */
    private static void demo() {
        String[] s = {"GAAGCGTA", "AGTCTGAC"};
        System.out.println("S1 = " + s[0] + "\nS2 = " + s[1] + "\n\nStep 1: beam search (beam width 2)");
        PastMlcs.Config c = new PastMlcs.Config();
        c.beamWidth = 2;
        c.trace = true;
        PastMlcs.Result r = new PastMlcs(s, SequenceSet.DNA, c).solve();
        System.out.println("\nCache entries are (level, point, upper bound).\n");
        print(r);
        System.out.println("DP check       : " + Baselines.dynamicProgramming(s));
    }

    private static void print(PastMlcs.Result r) {
        System.out.println("MLCS length    : " + r.length + "  (lower bound was " + r.lowerBound + ")");
        System.out.println("Distinct MLCSs : " + r.solutionCount);
        System.out.println("Listed         : " + r.solutions);
        System.out.printf("Points         : %d generated, %d pruned, %d DAG nodes%n", r.generated, r.pruned, r.dagNodes);
        System.out.printf("Upper bounds   : %d computed, %d from cache%n", r.boundComputations, r.cacheHits);
        System.out.printf("Time (ms)      : %.1f total = %.1f tables + %.1f lower bound + %.1f DAG%n",
                r.totalMs, r.prepareMs, r.lowerBoundMs, r.dagMs);
    }

    /** Random small instances: every variant must agree with dynamic programming. */
    private static void verify() {
        Random rnd = new Random(SEED);
        int tests = 500;
        for (int t = 0; t < tests; t++) {
            int d = 2 + rnd.nextInt(3), n = 4 + rnd.nextInt(d == 4 ? 12 : 20);
            String[] s = SequenceSet.random(d, n, rnd.nextLong());
            int expected = Baselines.dynamicProgramming(s);
            check(expected, Baselines.dominantPoints(s, SequenceSet.DNA), "dominant points", s);
            PastMlcs.Result reference = null;
            for (int variant = 0; variant < 4; variant++) {
                PastMlcs.Config c = new PastMlcs.Config();
                c.threads = variant == 0 ? 1 : 4;
                c.useCache = variant != 2;
                c.usePruning = variant != 3;
                c.beamWidth = 1 + rnd.nextInt(8);
                c.maxSolutions = Integer.MAX_VALUE;
                PastMlcs.Result r = new PastMlcs(s, SequenceSet.DNA, c).solve();
                check(expected, r.length, "PAST variant " + variant, s);
                if (r.lowerBound > expected) throw new AssertionError("Lower bound too high");
                if (reference == null) reference = r;
                if (!r.solutions.equals(reference.solutions)
                        || !r.solutionCount.toString().equals("" + r.solutions.size())
                        || r.solutions.stream().distinct().count() != r.solutions.size())
                    throw new AssertionError("Solution sets differ for " + Arrays.toString(s));
                for (String m : r.solutions) for (String x : s)
                    if (m.length() != expected || !isSubsequence(m, x))
                        throw new AssertionError(m + " is not a valid MLCS of " + Arrays.toString(s));
            }
        }
        System.out.println("OK: " + tests + " random instances, all variants match dynamic programming.");
    }

    private static void check(int expected, int actual, String who, String[] s) {
        if (expected != actual) throw new AssertionError(
                who + " returned " + actual + ", expected " + expected + " for " + Arrays.toString(s));
    }

    private static boolean isSubsequence(String small, String big) {
        int i = 0;
        for (int j = 0; j < big.length() && i < small.length(); j++)
            if (small.charAt(i) == big.charAt(j)) i++;
        return i == small.length();
    }

    // ---------------------------------------------------------------- experiments

    private static void bench(String which) throws IOException {
        Files.createDirectories(Paths.get("results"));
        boolean all = which.equals("all");
        int cores = Runtime.getRuntime().availableProcessors();
        System.out.println("CPU threads: " + cores + ", max heap: "
                + Runtime.getRuntime().maxMemory() / (1 << 20) + " MB, median of " + RUNS + " runs");
        new PastMlcs(SequenceSet.random(1000, 70, 1), SequenceSet.DNA, new PastMlcs.Config()).solve(); // JIT warm-up

        if (all || which.equals("length")) try (Csv csv = new Csv("length")) {
            for (int n = 50; n <= 80; n += 5) csv.row("PAST_MLCS", 1000, n, new PastMlcs.Config());
        }
        if (all || which.equals("count")) try (Csv csv = new Csv("count")) {
            for (int d : new int[]{5000, 10000, 20000, 30000, 40000, 50000})
                csv.row("PAST_MLCS", d, 70, new PastMlcs.Config());
        }
        if (all || which.equals("threads")) try (Csv csv = new Csv("threads")) {
            for (int t = 1; t <= cores; t *= 2) {
                PastMlcs.Config c = new PastMlcs.Config();
                c.threads = t;
                csv.row("PAST_MLCS", 10000, 80, c);
            }
        }
        if (all || which.equals("cache")) try (Csv csv = new Csv("cache")) {
            for (int d : new int[]{3, 5, 10, 20, 50, 100}) for (boolean on : new boolean[]{true, false}) {
                PastMlcs.Config c = new PastMlcs.Config();
                c.useCache = on;
                csv.row(on ? "random_cache_on" : "random_cache_off", d, 60, c);
            }
            for (int d : new int[]{10, 30, 100}) for (boolean on : new boolean[]{true, false}) {
                PastMlcs.Config c = new PastMlcs.Config();
                c.useCache = on;
                csv.row(on ? "similar_cache_on" : "similar_cache_off",
                        SequenceSet.similar(d, 40, SIMILAR_RATE, SEED), 40, c);
            }
        }
        if (all || which.equals("beam")) try (Csv csv = new Csv("beam")) {
            for (int w : new int[]{16, 64, 256, 1024, 4096}) {
                PastMlcs.Config c = new PastMlcs.Config();
                c.beamWidth = w;
                csv.row("PAST_MLCS", 1000, 80, c);
            }
        }
        if (all || which.equals("baseline")) try (Csv csv = new Csv("baseline")) {
            for (int n = 40; n <= 55; n += 5) {
                csv.row("PAST_MLCS", 100, n, new PastMlcs.Config());
                PastMlcs.Config c = new PastMlcs.Config();
                c.usePruning = false;
                csv.row("no_pruning", 100, n, c);
                csv.baseline(100, n);
            }
        }
    }

    /** Runs a configuration RUNS times and writes one CSV line with the medians. */
    private static final class Csv implements AutoCloseable {
        private final PrintWriter out;

        Csv(String name) throws IOException {
            Path p = Paths.get("results", name + ".csv");
            out = new PrintWriter(Files.newBufferedWriter(p));
            System.out.println("\n== " + p);
            line("algorithm,sequences,length,threads,beam,mlcs,lower_bound,median_ms,sd_ms,"
                    + "lower_bound_ms,dag_ms,peak_heap_mb,generated,pruned,dag_nodes,bounds_computed,cache_hits");
        }

        void row(String name, int d, int n, PastMlcs.Config cfg) {
            row(name, SequenceSet.random(d, n, SEED), n, cfg);
        }

        void row(String name, String[] s, int n, PastMlcs.Config cfg) {
            PastMlcs.Result[] r = new PastMlcs.Result[1];
            double[] lb = new double[RUNS], dag = new double[RUNS];
            int[] run = {0};
            double[] m = measure(() -> {
                r[0] = new PastMlcs(s, SequenceSet.DNA, cfg).solve();
                lb[run[0]] = r[0].lowerBoundMs;
                dag[run[0]++] = r[0].dagMs;
                return r[0].length;
            });
            PastMlcs.Result x = r[0];
            line(String.format("%s,%d,%d,%d,%d,%d,%d,%.1f,%.1f,%.1f,%.1f,%.0f,%d,%d,%d,%d,%d", name, s.length, n,
                    cfg.threads, cfg.beamWidth, x.length, x.lowerBound, m[0], m[1], median(lb), median(dag), m[2],
                    x.generated, x.pruned, x.dagNodes, x.boundComputations, x.cacheHits));
        }

        void baseline(int d, int n) {
            String[] s = SequenceSet.random(d, n, SEED);
            int[] len = new int[1];
            double[] m = measure(() -> len[0] = Baselines.dominantPoints(s, SequenceSet.DNA));
            line(String.format("dominant_points,%d,%d,1,,%d,,%.1f,%.1f,,,%.0f,,,,,", d, n, len[0], m[0], m[1], m[2]));
        }

        private void line(String s) { out.println(s); out.flush(); System.out.println(s); }
        @Override public void close() { out.close(); }
    }

    /** Returns {median ms, standard deviation ms, peak heap MB}. */
    private static double[] measure(Supplier<Integer> job) {
        double[] ms = new double[RUNS], mb = new double[RUNS];
        for (int i = 0; i < RUNS; i++) {
            System.gc();
            // Sample the used heap every 2 ms. The value includes garbage not yet collected.
            Runtime rt = Runtime.getRuntime();
            AtomicLong peak = new AtomicLong();
            Thread sampler = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    peak.accumulateAndGet(rt.totalMemory() - rt.freeMemory(), Math::max);
                    LockSupport.parkNanos(2_000_000);
                }
            });
            sampler.setDaemon(true);
            sampler.start();
            long t = System.nanoTime();
            job.get();
            ms[i] = (System.nanoTime() - t) / 1e6;
            sampler.interrupt();
            mb[i] = peak.get() / 1048576.0;
        }
        double mean = Arrays.stream(ms).average().orElse(0);
        double var = Arrays.stream(ms).map(x -> (x - mean) * (x - mean)).sum() / (RUNS - 1);
        return new double[]{median(ms), Math.sqrt(var), median(mb)};
    }

    private static double median(double[] v) {
        double[] c = v.clone();
        Arrays.sort(c);
        return c[c.length / 2];
    }
}
