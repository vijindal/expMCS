package org.ce.model.mcs;

import org.ce.model.cluster.ClusterPrimitives.Vector3D;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Connected-component cluster / precipitate size-distribution and periodic
 * percolation analyzer over nearest-neighbor (1NN) pair bonds in a {@link LatticeConfig}.
 */
public final class ClusterAnalyzer {

    public record ClusterDistribution(
            Map<Integer, Integer> sizeCounts,
            int totalSoluteAtoms,
            int clusterCount,
            int largestClusterSize,
            double weightAvgClusterSize,
            boolean percolates) {

        public ClusterDistribution(
                Map<Integer, Integer> sizeCounts,
                int totalSoluteAtoms,
                int clusterCount,
                int largestClusterSize) {
            this(sizeCounts, totalSoluteAtoms, clusterCount, largestClusterSize,
                    computeWeightAvg(sizeCounts, totalSoluteAtoms), false);
        }

        public double largestClusterFraction() {
            return totalSoluteAtoms > 0 ? (double) largestClusterSize / totalSoluteAtoms : 0.0;
        }

        private static double computeWeightAvg(Map<Integer, Integer> counts, int total) {
            if (total <= 0 || counts == null || counts.isEmpty()) return 0.0;
            double sumS2 = 0.0;
            for (var e : counts.entrySet()) {
                double s = e.getKey();
                sumS2 += s * s * e.getValue();
            }
            return sumS2 / total;
        }
    }

    private ClusterAnalyzer() {}

    /**
     * Finds connected 1NN clusters of {@code targetSpecies} on {@code config}.
     */
    public static ClusterDistribution analyze1nnClusters(
            MCSGeometry geo, LatticeConfig config, int targetSpecies) {
        int K = config.getNumComp();
        if (targetSpecies < 0 || targetSpecies >= K) {
            return new ClusterDistribution(Map.of(), 0, 0, 0, 0.0, false);
        }
        boolean[] mask = new boolean[K];
        mask[targetSpecies] = true;
        return analyze1nnClusters(geo, config, mask);
    }

    /**
     * Finds connected 1NN clusters of any species enabled in {@code speciesMask}
     * (supporting multi-species co-clustering, e.g. Nb+V or Ti+Zr domains),
     * including weight-averaged cluster size ({@code Σ s^2 n_s / Σ s n_s}) and
     * exact periodic-boundary spanning (3-torus percolation) detection.
     */
    public static ClusterDistribution analyze1nnClusters(
            MCSGeometry geo, LatticeConfig config, boolean[] speciesMask) {

        int N = config.getN();
        List<Embeddings.Embedding> nn1Pairs = find1nnPairs(geo);
        if (nn1Pairs == null || speciesMask == null) {
            return new ClusterDistribution(Map.of(), 0, 0, 0, 0.0, false);
        }

        @SuppressWarnings("unchecked")
        List<Integer>[] adj = new List[N];
        for (Embeddings.Embedding emb : nn1Pairs) {
            int[] s = emb.getSiteIndices();
            int a = s[0], b = s[1];
            if (speciesMask[config.getOccupation(a)] && speciesMask[config.getOccupation(b)]) {
                if (adj[a] == null) adj[a] = new ArrayList<>();
                if (adj[b] == null) adj[b] = new ArrayList<>();
                adj[a].add(b);
                adj[b].add(a);
            }
        }

        double L = geo.L;
        double halfL = 0.5 * L;
        boolean[] visited = new boolean[N];
        double[] dispX = new double[N];
        double[] dispY = new double[N];
        double[] dispZ = new double[N];
        Map<Integer, Integer> sizeCounts = new TreeMap<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        int totalSolutes = 0;
        int clusters = 0;
        int largest = 0;
        boolean percolates = false;

        for (int i = 0; i < N; i++) {
            if (!speciesMask[config.getOccupation(i)]) continue;
            totalSolutes++;
            if (visited[i]) continue;

            int size = 0;
            visited[i] = true;
            dispX[i] = dispY[i] = dispZ[i] = 0.0;
            queue.add(i);
            while (!queue.isEmpty()) {
                int u = queue.poll();
                size++;
                if (adj[u] != null) {
                    Vector3D pu = geo.positions.get(u);
                    for (int v : adj[u]) {
                        Vector3D pv = geo.positions.get(v);
                        double dx = pv.getX() - pu.getX(); dx -= L * Math.rint(dx / L);
                        double dy = pv.getY() - pu.getY(); dy -= L * Math.rint(dy / L);
                        double dz = pv.getZ() - pu.getZ(); dz -= L * Math.rint(dz / L);
                        double nx = dispX[u] + dx;
                        double ny = dispY[u] + dy;
                        double nz = dispZ[u] + dz;
                        if (!visited[v]) {
                            visited[v] = true;
                            dispX[v] = nx;
                            dispY[v] = ny;
                            dispZ[v] = nz;
                            queue.add(v);
                        } else if (!percolates
                                && (Math.abs(nx - dispX[v]) > halfL
                                || Math.abs(ny - dispY[v]) > halfL
                                || Math.abs(nz - dispZ[v]) > halfL)) {
                            percolates = true;
                        }
                    }
                }
            }
            clusters++;
            largest = Math.max(largest, size);
            sizeCounts.merge(size, 1, Integer::sum);
        }
        return new ClusterDistribution(
                sizeCounts, totalSolutes, clusters, largest,
                ClusterDistribution.computeWeightAvg(sizeCounts, totalSolutes),
                percolates);
    }

    private static List<Embeddings.Embedding> find1nnPairs(MCSGeometry geo) {
        if (geo == null || geo.cfEmbeddings == null) return null;
        List<Embeddings.Embedding> best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (List<Embeddings.Embedding> col : geo.cfEmbeddings) {
            if (col == null || col.isEmpty()) continue;
            Embeddings.Embedding first = col.get(0);
            if (first.size() == 2) {
                double d2 = PairSroExtractor.minImageDistSq(geo, first);
                if (d2 < bestDistSq) {
                    bestDistSq = d2;
                    best = col;
                }
            }
        }
        return best;
    }

    /**
     * Computes per-species Bragg-Williams B2 long-range order parameters
     * {@code eta[c] = |x_c(alpha) - x_c(beta)|} on a BCC lattice by separating
     * integer corner sites (alpha) from half-integer body-center sites (beta).
     */
    public static double[] b2OrderParameters(MCSGeometry geo, LatticeConfig config) {
        int N = config.getN();
        int K = config.getNumComp();
        int[] countsA = new int[K];
        int[] countsB = new int[K];
        int nA = 0;
        int nB = 0;

        for (int i = 0; i < N; i++) {
            var pos = geo.positions.get(i);
            boolean isCenter = Math.abs(pos.getX() - Math.rint(pos.getX())) > 0.25;
            int occ = config.getOccupation(i);
            if (isCenter) {
                countsB[occ]++;
                nB++;
            } else {
                countsA[occ]++;
                nA++;
            }
        }

        double[] eta = new double[K];
        if (nA == 0 || nB == 0) return eta;
        for (int c = 0; c < K; c++) {
            eta[c] = Math.abs((double) countsA[c] / nA - (double) countsB[c] / nB);
        }
        return eta;
    }
}
