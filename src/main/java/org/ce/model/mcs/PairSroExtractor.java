package org.ce.model.mcs;

import org.ce.model.ThermodynamicResult.PairSro;
import org.ce.model.ThermodynamicResult.TetrahedronSro;
import org.ce.model.cluster.CMatrixPipeline;
import org.ce.model.cluster.ClusterPrimitives.Vector3D;
import org.ce.model.cluster.CvCfBasis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts Cowley-Warren pair short-range order parameters
 * {@code alpha_ij = 1 - p_ij / (x_i * x_j)} across neighbour shells
 * ({@code "1NN"}, {@code "2NN"}, ...) from the final {@link LatticeConfig}.
 */
public final class PairSroExtractor implements ObservableExtractor {

    public static final PairSroExtractor INSTANCE = new PairSroExtractor();

    private PairSroExtractor() {}

    @Override
    public StructuralObservables extract(MCSGeometry geo, MetropolisMC.MCResult result, LatticeConfig finalConfig) {
        if (geo == null || finalConfig == null || geo.cfEmbeddings == null) {
            return new StructuralObservables(null, null);
        }

        // Collect one embedding list per distinct 2-site clusterType
        Map<Integer, List<Embeddings.Embedding>> pairByType = new LinkedHashMap<>();
        for (List<Embeddings.Embedding> col : geo.cfEmbeddings) {
            if (col == null || col.isEmpty()) continue;
            Embeddings.Embedding first = col.get(0);
            if (first.size() == 2) {
                pairByType.putIfAbsent(first.getClusterType(), col);
            }
        }
        if (pairByType.isEmpty()) {
            return new StructuralObservables(null, null);
        }

        // Sort pair cluster types by periodic minimum-image distance ascending -> 1NN, 2NN, ...
        List<Map.Entry<Integer, List<Embeddings.Embedding>>> shells = new ArrayList<>(pairByType.entrySet());
        shells.sort(Comparator.comparingDouble(e -> minImageDistSq(geo, e.getValue().get(0))));

        double[] x = finalConfig.composition();
        int K = finalConfig.getNumComp();
        int[] occ = finalConfig.getRawOcc();

        Map<String, List<PairSro>> out = new LinkedHashMap<>();
        double[] avgCFs = (result != null) ? result.getAvgCFs() : null;
        org.ce.model.cluster.CvCfBasis cvcf = (geo.basis instanceof org.ce.model.cluster.CvCfBasis b) ? b : null;

        for (int s = 0; s < shells.size(); s++) {
            String label = (s + 1) + "NN";
            String cfPrefix = (s == 0) ? "v21" : (s == 1) ? "v22" : null;
            List<PairSro> avgPairs = (cfPrefix != null && cvcf != null && avgCFs != null)
                    ? fromCvcfAvg(cvcf, avgCFs, x, K, cfPrefix) : null;
            if (avgPairs != null) {
                out.put(label, avgPairs);
                continue;
            }

            List<Embeddings.Embedding> embs = shells.get(s).getValue();
            long[][] counts = new long[K][K];
            for (Embeddings.Embedding emb : embs) {
                int[] sites = emb.getSiteIndices();
                counts[occ[sites[0]]][occ[sites[1]]]++;
            }
            double total = embs.size();
            List<PairSro> pairs = new ArrayList<>();
            for (int i = 0; i < K; i++) {
                for (int j = i + 1; j < K; j++) {
                    double p = (counts[i][j] + counts[j][i]) / (2.0 * total);
                    double ref = x[i] * x[j];
                    double alpha = (ref > 0.0) ? 1.0 - (p / ref) : Double.NaN;
                    pairs.add(new PairSro(i, j, p, ref, alpha));
                }
            }
            out.put(label, pairs);
        }

        double[] b2Lro = ClusterAnalyzer.b2OrderParameters(geo, finalConfig);
        Map<Integer, ClusterAnalyzer.ClusterDistribution> clusters = new LinkedHashMap<>();
        for (int c = 0; c < K; c++) {
            if (x[c] > 0.0) {
                clusters.put(c, ClusterAnalyzer.analyze1nnClusters(geo, finalConfig, c));
            }
        }
        Map<String, TetrahedronSro> multipointSro = (cvcf != null && avgCFs != null)
                ? extractMultipointSro(cvcf, avgCFs, x) : null;
        return new StructuralObservables(out, multipointSro, b2Lro, clusters);
    }

    /**
     * Computes exact ensemble-averaged multipoint (triangle and tetrahedron) occupation
     * probabilities and normalized SRO {@code α = 1 - p / p_rand} directly from the
     * transformed CVCF C-matrix ({@link CvCfBasis#cvcfCMatrixData}), avoiding the pitfall
     * of treating signed {@code diff}-type correlation functions as probabilities
     * (Goff et al., Phys. Rev. B 104, 054109, 2021; Jindal &amp; Lele, Calphad 89, 2025, Eq. 41).
     */
    public static Map<String, TetrahedronSro> extractMultipointSro(
            CvCfBasis cvcf, double[] avgCFs, double[] x) {
        CMatrixPipeline.CMatrixData cm = cvcf != null ? cvcf.cvcfCMatrixData : null;
        if (cm == null || cm.cvConfigs == null || cm.cmat == null || cm.cmat.isEmpty()) return null;
        int ncf = cvcf.numNonPointCfs;
        if (avgCFs == null || avgCFs.length < ncf || x == null || x.length != cvcf.numComponents) return null;

        double[] vFull = CMatrixPipeline.buildFullCVCFVector(avgCFs, x, ncf);
        double[][] firstBlock = cm.cmat.get(0).isEmpty() ? null : cm.cmat.get(0).get(0);
        if (firstBlock == null || firstBlock.length == 0 || firstBlock[0].length != vFull.length) return null;

        int tcdis = cm.cmat.size();
        int[] lc = new int[tcdis];
        for (int t = 0; t < tcdis; t++) lc[t] = cm.cmat.get(t).size();
        double[][][] cv = CMatrixPipeline.evaluateCVs(vFull, cm.cmat, cm.lcv, tcdis, lc);

        Map<String, TetrahedronSro> out = new LinkedHashMap<>();
        StringBuilder sb = new StringBuilder();
        for (int t = 0; t < tcdis; t++) {
            for (int j = 0; j < lc[t]; j++) {
                int[][] cfgs = cm.cvConfigs.get(t).get(j);
                for (int v = 0; v < cm.lcv[t][j]; v++) {
                    int[] species = cfgs[v];
                    if (species.length < 3) continue; // pairs are already in pairSro
                    double ref = 1.0;
                    sb.setLength(0);
                    sb.append('t').append(t);
                    if (lc[t] > 1) sb.append('g').append(j);
                    sb.append('_');
                    for (int s : species) {
                        ref *= x[s];
                        sb.append((char) ('A' + s));
                    }
                    if (ref <= 0.0) continue;
                    double p = cv[t][j][v];
                    double alpha = 1.0 - (p / ref);
                    String label = sb.toString();
                    out.put(label, new TetrahedronSro(label, p, ref, alpha));
                }
            }
        }
        return out.isEmpty() ? null : out;
    }

    static double minImageDistSq(MCSGeometry geo, Embeddings.Embedding emb) {
        int[] s = emb.getSiteIndices();
        Vector3D p0 = geo.positions.get(s[0]);
        Vector3D p1 = geo.positions.get(s[1]);
        double L = geo.L;
        double dx = p1.getX() - p0.getX(); dx -= L * Math.rint(dx / L);
        double dy = p1.getY() - p0.getY(); dy -= L * Math.rint(dy / L);
        double dz = p1.getZ() - p0.getZ(); dz -= L * Math.rint(dz / L);
        return dx * dx + dy * dy + dz * dz;
    }

    private static List<PairSro> fromCvcfAvg(
            org.ce.model.cluster.CvCfBasis cvcf,
            double[] avgCFs,
            double[] x,
            int K,
            String prefix) {
        List<PairSro> pairs = new ArrayList<>();
        for (int i = 0; i < K; i++) {
            for (int j = i + 1; j < K; j++) {
                String name = prefix + (char) ('A' + i) + (char) ('A' + j);
                int idx = cvcf.indexOfCf(name);
                if (idx < 0 || idx >= avgCFs.length) return null;
                double p = avgCFs[idx];
                double ref = x[i] * x[j];
                double alpha = (ref > 0.0) ? 1.0 - (p / ref) : Double.NaN;
                pairs.add(new PairSro(i, j, p, ref, alpha));
            }
        }
        return pairs;
    }
}
