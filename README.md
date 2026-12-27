# PAST_MLCS in Java

SENG303 - Design and Analysis of Algorithms, course project.

An implementation of the algorithm described in Z. Kong et al., "An Efficient Parallel and
Adaptive Algorithm for Large-Scale Multiple Longest Common Subsequence Problems",
IEEE Access, vol. 14, 2026, doi: 10.1109/ACCESS.2026.3659505.

## Build and run

Requires JDK 8 or newer. No external libraries.

    javac -d out src/SequenceSet.java src/PastMlcs.java src/Baselines.java src/Main.java
    java -cp out Main demo                  # the paper's two-sequence example, step by step
    java -cp out Main verify                # 500 random instances checked against DP
    java -cp out Main solve 1000 70         # 1000 random DNA sequences of length 70
    java -cp out Main solve example.fasta   # FASTA, or plain text with one sequence per line
    java -Xmx4g -cp out Main bench all      # experiments, written to results/*.csv

A single experiment: `bench length`, `count`, `threads`, `cache`, `beam` or `baseline`.

## Files

| File | Content |
|---|---|
| `SequenceSet.java` | Input, successor table, upper bound U(p) |
| `PastMlcs.java` | Beam search lower bound, cache, parallel layered DAG, backtracking |
| `Baselines.java` | d-dimensional DP and the classic dominant-point method |
| `Main.java` | Demo, verification, experiments |

## Differences from the paper

- One concurrent hash table is used instead of the paper's LRU cache plus thread-local caches.
- Threads take the next unprocessed point instead of a fixed block of m/n points.
- Input is random DNA with a fixed seed. "Similar" data are copies of one random ancestor
  with a 2% substitution rate.
- The competing algorithms of the paper (Quick-DP, Top_MLCS, BEST-MLCS, KP-MLCS) are not
  reimplemented. The dominant-point baseline returns only the MLCS length.
- `peak_heap_mb` is sampled heap use and includes garbage that was not collected yet.
