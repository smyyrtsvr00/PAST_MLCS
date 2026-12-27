import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * PAST_MLCS (Kong et al., IEEE Access 2026), our own implementation from the paper.
 *   Step 1: beam search gives a lower bound Lmlcs            (Section III-A)
 *   Step 2: upper bounds are cached in a hash table          (Section III-B)
 *   Step 3: the DAG is built layer by layer, in parallel     (Section III-C)
 */
public final class PastMlcs {

    /** Switches for the experiments. */
    public static final class Config {
        public int threads = Runtime.getRuntime().availableProcessors();
        public int beamWidth = 256;     // theta in the paper
        public boolean useCache = true;
        public boolean usePruning = true;
        public boolean trace = false;
        public int maxSolutions = 10;   // how many MLCS strings to list
    }

    public static final class Result {
        public int length, lowerBound;
        public BigInteger solutionCount = BigInteger.ONE;
        public List<String> solutions = new ArrayList<>();
        public long generated, pruned, cacheHits, boundComputations, dagNodes;
        public double prepareMs, lowerBoundMs, dagMs, totalMs;
    }

    /** A match point used as a hash key. */
    private static final class Point {
        final short[] c;
        final int hash;
        Point(short[] c) { this.c = c; this.hash = Arrays.hashCode(c); }
        private Point(short[] c, int hash) { this.c = c; this.hash = hash; }
        Point copy() { return new Point(c.clone(), hash); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            return o instanceof Point && ((Point) o).hash == hash && Arrays.equals(((Point) o).c, c);
        }
        @Override public String toString() {
            return Arrays.toString(c).replace('[', '(').replace(']', ')');
        }
    }

    /** Cache value: the upper bound never changes, the level may grow. */
    private static final class CacheEntry {
        final int upper;
        volatile int level;
        CacheEntry(int upper, int level) { this.upper = upper; this.level = level; }
    }

    /** DAG node. Its coordinates are dropped after expansion; only edges are kept. */
    private static final class Node {
        Point point;
        final char ch;
        final List<Node> preds = new ArrayList<>(2);
        BigInteger paths = BigInteger.ZERO;
        Node(Point point, char ch) { this.point = point; this.ch = ch; }
        synchronized void addPred(Node p) { preds.add(p); }
    }

    /** Beam search candidate. */
    private static final class Candidate {
        final Point point;
        final long sum;
        final double sad;
        Candidate(Point point) {
            this.point = point;
            long s = 0;
            for (short x : point.c) s += x;
            double mean = (double) s / point.c.length, dev = 0;
            for (short x : point.c) dev += Math.abs(x - mean);
            sum = s;
            sad = dev;
        }
    }

    /** Smaller coordinate sum first, then smaller deviation; coordinates make ties repeatable. */
    private static final Comparator<Candidate> BEST_FIRST = (a, b) -> {
        int r = Long.compare(a.sum, b.sum);
        if (r == 0) r = Double.compare(a.sad, b.sad);
        for (int i = 0; r == 0 && i < a.point.c.length; i++) r = a.point.c[i] - b.point.c[i];
        return r;
    };

    private interface Job { void run(int index) throws Exception; }

    private final String[] input;
    private final String alphabet;
    private final Config cfg;
    private SequenceSet set;
    private ExecutorService pool;

    public PastMlcs(String[] input, String alphabet, Config cfg) {
        this.input = input;
        this.alphabet = alphabet;
        this.cfg = cfg;
    }

    public Result solve() {
        Result r = new Result();
        pool = Executors.newFixedThreadPool(cfg.threads);
        try {
            long t0 = System.nanoTime();
            set = new SequenceSet(input, alphabet);
            long t1 = System.nanoTime();
            r.lowerBound = cfg.usePruning ? estimateLowerBound() : 0;
            long t2 = System.nanoTime();
            buildDag(r);
            long t3 = System.nanoTime();
            r.prepareMs = (t1 - t0) / 1e6;
            r.lowerBoundMs = (t2 - t1) / 1e6;
            r.dagMs = (t3 - t2) / 1e6;
            r.totalMs = (t3 - t0) / 1e6;
        } finally {
            pool.shutdown();
        }
        return r;
    }

    /** Runs job(0..n-1) on the pool. Threads take the next free index, so the load stays balanced. */
    private void parallelFor(int n, Job job) {
        AtomicInteger nextIndex = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < Math.min(cfg.threads, n); t++) {
            futures.add(pool.submit(() -> {
                for (int i; (i = nextIndex.getAndIncrement()) < n; ) job.run(i);
                return null;
            }));
        }
        try {
            for (Future<?> f : futures) f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    // ---------------------------------------------------------------- Step 1: lower bound

    private int estimateLowerBound() {
        List<Candidate> beam = Collections.singletonList(new Candidate(new Point(new short[set.d])));
        int length = 0;
        while (true) {
            final List<Candidate> current = beam;
            ConcurrentHashMap<Point, Candidate> found = new ConcurrentHashMap<>();
            parallelFor(current.size(), i -> {
                for (int c = 0; c < set.sigma; c++) {
                    short[] q = new short[set.d];
                    if (!set.successor(current.get(i).point.c, c, q)) continue;
                    Point key = new Point(q);
                    if (!found.containsKey(key)) found.putIfAbsent(key, new Candidate(key));
                }
            });
            if (found.isEmpty()) break;
            length++;
            List<Candidate> sorted = new ArrayList<>(found.values());
            sorted.sort(BEST_FIRST);
            beam = new ArrayList<>(sorted.subList(0, Math.min(cfg.beamWidth, sorted.size())));
            if (cfg.trace) {
                System.out.print("  beam layer " + length + ":");
                for (Candidate x : beam)
                    System.out.printf(java.util.Locale.ROOT, " %s[sum=%d, SAD=%.1f]", x.point, x.sum, x.sad);
                System.out.println();
            }
        }
        if (cfg.trace) System.out.println("  => lower bound Lmlcs = " + length + "\n");
        return length;
    }

    // ---------------------------------------------------------------- Steps 2 and 3: DAG

    private void buildDag(Result r) {
        final int lower = r.lowerBound;
        final ConcurrentHashMap<Point, CacheEntry> cache = new ConcurrentHashMap<>();
        final LongAdder generated = new LongAdder(), pruned = new LongAdder(),
                hits = new LongAdder(), bounds = new LongAdder();

        Node origin = new Node(new Point(new short[set.d]), '\0');
        origin.paths = BigInteger.ONE;
        List<Node> layer = Collections.singletonList(origin);
        int k = 0;

        while (true) {
            final List<Node> current = layer;
            final int level = k + 1;
            final ConcurrentHashMap<Point, Node> nextLayer = new ConcurrentHashMap<>();

            parallelFor(current.size(), i -> {
                Node p = current.get(i);
                short[] buf = new short[set.d];
                for (int c = 0; c < set.sigma; c++) {
                    if (!set.successor(p.point.c, c, buf)) continue;
                    generated.increment();
                    Point key = new Point(buf);     // temporary key, copied only if it is stored

                    if (cfg.usePruning) {
                        int upper;
                        CacheEntry e = cfg.useCache ? cache.get(key) : null;
                        if (e != null) {
                            upper = e.upper;        // cache hit: no recomputation
                            e.level = level;
                            hits.increment();
                        } else {
                            upper = set.upperBound(buf);
                            bounds.increment();
                            // Admission condition, equation (7)
                            if (cfg.useCache && level + upper >= lower - 1) {
                                key = key.copy();
                                cache.putIfAbsent(key, new CacheEntry(upper, level));
                            }
                        }
                        // Useless match point theorem, equation (6)
                        if (level + upper < lower) { pruned.increment(); continue; }
                    }

                    Node q = nextLayer.get(key);
                    if (q == null) {
                        Point stored = key.c == buf ? key.copy() : key;
                        Node fresh = new Node(stored, set.alphabet.charAt(c));
                        q = nextLayer.putIfAbsent(stored, fresh);
                        if (q == null) q = fresh;
                    }
                    q.addPred(p);
                }
                p.point = null;                     // coordinates are no longer needed
            });

            // Keep only cache entries of the newest layer.
            cache.values().removeIf(e -> e.level != level);

            if (cfg.trace && !nextLayer.isEmpty()) {
                List<String> names = new ArrayList<>(), cached = new ArrayList<>();
                nextLayer.values().forEach(n -> names.add(n.ch + n.point.toString()));
                cache.forEach((key, e) -> cached.add("(" + e.level + "," + key + "," + e.upper + ")"));
                Collections.sort(names);
                Collections.sort(cached);
                System.out.println("  L" + level + " = " + names + "\n       cache = " + cached);
            }
            if (nextLayer.isEmpty()) break;

            layer = new ArrayList<>(nextLayer.values());
            // Each path spells a different string, so counting paths counts distinct MLCSs.
            for (Node n : layer) for (Node p : n.preds) n.paths = n.paths.add(p.paths);
            r.dagNodes += layer.size();
            k = level;
        }

        r.length = k;
        r.generated = generated.sum();
        r.pruned = pruned.sum();
        r.cacheHits = hits.sum();
        r.boundComputations = bounds.sum();
        if (k > 0) {
            r.solutionCount = BigInteger.ZERO;
            for (Node n : layer) r.solutionCount = r.solutionCount.add(n.paths);
        }
        for (Node n : layer) backtrack(n, new StringBuilder(), r.solutions);
        Collections.sort(r.solutions);
    }

    /** Walks from the last layer back to the origin and collects MLCS strings. */
    private void backtrack(Node n, StringBuilder suffix, List<String> out) {
        if (out.size() >= cfg.maxSolutions) return;
        if (n.preds.isEmpty()) { out.add(new StringBuilder(suffix).reverse().toString()); return; }
        suffix.append(n.ch);
        for (Node p : n.preds) backtrack(p, suffix, out);
        suffix.setLength(suffix.length() - 1);
    }
}
