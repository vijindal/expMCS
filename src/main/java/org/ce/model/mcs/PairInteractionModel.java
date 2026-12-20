package org.ce.model.mcs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-shell pairwise interaction Hamiltonian ({@code V_ij^(s)}) implementing
 * {@link LocalEnergyModel} for static ({@code b = 0}) BCC lattice Monte Carlo.
 *
 * <p>Follows the standard pair-interaction energy convention used by BraWl /
 * Woodgate &amp; Staunton (Phys. Rev. B 105, 115124, 2022; arXiv:2503.13235):
 * {@code E = 0.5 * Σ_s Σ_i Σ_{j ∈ N_s(i)} V^(s)[σ_i][σ_j]}.</p>
 */
public final class PairInteractionModel implements LocalEnergyModel {

    /** Exact conversion factor from Rydberg/atom to J/mol (CODATA). */
    public static final double RYDBERG_TO_J_PER_MOL = 1_312_749.708;

    private static final int[][][] BCC_SHELL_OFFSETS = buildBccShellOffsets();

    private final int nSites;
    private final int numComp;
    private final int nShells;
    private final double[][][] vShells;   // [shell][spI][spJ] in J/mol
    private final int[][][] neighbors;     // [shell][site][coord]

    public PairInteractionModel(int L, int numComp, double[][][] vShells) {
        if (vShells == null || vShells.length == 0 || vShells.length > BCC_SHELL_OFFSETS.length) {
            throw new IllegalArgumentException(
                    "Supported BCC shell count is 1.." + BCC_SHELL_OFFSETS.length);
        }
        int maxOff = maxOffset(vShells.length);
        if (2 * L <= maxOff) {
            throw new IllegalArgumentException(
                    "Supercell L=" + L + " is too small for " + vShells.length
                            + " BCC shells (need 2*L > " + maxOff + " to avoid self-images)");
        }
        this.nShells = vShells.length;
        this.numComp = numComp;
        this.nSites = 2 * L * L * L;
        this.vShells = new double[nShells][numComp][numComp];
        for (int s = 0; s < nShells; s++) {
            for (int a = 0; a < numComp; a++) {
                System.arraycopy(vShells[s][a], 0, this.vShells[s][a], 0, numComp);
            }
        }
        this.neighbors = buildBccNeighbors(L, nShells);
    }

    /** Builds a {@code PairInteractionModel} directly aligned with {@link MCSGeometry} site ordering. */
    public static PairInteractionModel forGeometry(MCSGeometry geo, double[][][] vShells) {
        if (vShells == null || vShells.length == 0 || vShells.length > BCC_SHELL_OFFSETS.length) {
            throw new IllegalArgumentException(
                    "Supported BCC shell count is 1.." + BCC_SHELL_OFFSETS.length);
        }
        int L = geo.L;
        int maxOff = maxOffset(vShells.length);
        if (2 * L <= maxOff) {
            throw new IllegalArgumentException(
                    "Supercell L=" + L + " is too small for " + vShells.length
                            + " BCC shells (need 2*L > " + maxOff + ")");
        }
        int M = 2 * L;
        int N = geo.nSites();
        Map<Long, Integer> lookup = new HashMap<>(N * 2);
        int[] ux = new int[N], uy = new int[N], uz = new int[N];
        for (int i = 0; i < N; i++) {
            var p = geo.positions.get(i);
            ux[i] = Math.floorMod((int) Math.rint(2.0 * p.getX()), M);
            uy[i] = Math.floorMod((int) Math.rint(2.0 * p.getY()), M);
            uz[i] = Math.floorMod((int) Math.rint(2.0 * p.getZ()), M);
            lookup.put(packKey(ux[i], uy[i], uz[i], M), i);
        }
        int[][][] nb = new int[vShells.length][N][];
        for (int s = 0; s < vShells.length; s++) {
            int[][] offs = BCC_SHELL_OFFSETS[s];
            for (int i = 0; i < N; i++) {
                int[] list = new int[offs.length];
                for (int c = 0; c < offs.length; c++) {
                    int nx = Math.floorMod(ux[i] + offs[c][0], M);
                    int ny = Math.floorMod(uy[i] + offs[c][1], M);
                    int nz = Math.floorMod(uz[i] + offs[c][2], M);
                    Integer j = lookup.get(packKey(nx, ny, nz, M));
                    if (j == null) {
                        throw new IllegalStateException("Missing BCC neighbor for site " + i + " shell " + (s + 1));
                    }
                    list[c] = j;
                }
                nb[s][i] = list;
            }
        }
        return new PairInteractionModel(N, geo.numComp, vShells, nb);
    }

    private PairInteractionModel(int nSites, int numComp, double[][][] vShells, int[][][] neighbors) {
        this.nSites = nSites;
        this.numComp = numComp;
        this.nShells = vShells.length;
        this.vShells = new double[nShells][numComp][numComp];
        for (int s = 0; s < nShells; s++) {
            for (int a = 0; a < numComp; a++) {
                System.arraycopy(vShells[s][a], 0, this.vShells[s][a], 0, numComp);
            }
        }
        this.neighbors = neighbors;
    }

    /** Loads a BraWl-format {@code *_V_ijs.txt} file in Rydberg/atom, converted to J/mol. */
    public static double[][][] loadBrawlVij(Path path, int numComp, int nShells) throws IOException {
        return loadBrawlVij(path, numComp, nShells, RYDBERG_TO_J_PER_MOL);
    }

    /** Loads a BraWl-format {@code *_V_ijs.txt} file and multiplies entries by {@code unitScale}. */
    public static double[][][] loadBrawlVij(Path path, int numComp, int nShells, double unitScale) throws IOException {
        List<Double> vals = new ArrayList<>();
        for (String line : Files.readAllLines(path)) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            for (String tok : t.split("\\s+")) {
                vals.add(Double.parseDouble(tok));
            }
        }
        int expected = nShells * numComp * numComp;
        if (vals.size() != expected) {
            throw new IllegalArgumentException(
                    "Expected " + expected + " values in " + path + ", found " + vals.size());
        }
        double[][][] v = new double[nShells][numComp][numComp];
        int idx = 0;
        for (int s = 0; s < nShells; s++) {
            for (int i = 0; i < numComp; i++) {
                for (int j = 0; j < numComp; j++) {
                    v[s][i][j] = vals.get(idx++) * unitScale;
                }
            }
        }
        return v;
    }

    public int nSites() { return nSites; }
    public int numComp() { return numComp; }
    public int nShells() { return nShells; }

    @Override
    public double totalEnergy(LatticeConfig config) {
        int[] occ = config.getRawOcc();
        double sum = 0.0;
        for (int s = 0; s < nShells; s++) {
            double[][] vs = vShells[s];
            int[][] nbs = neighbors[s];
            for (int i = 0; i < nSites; i++) {
                double[] row = vs[occ[i]];
                int[] list = nbs[i];
                for (int j : list) {
                    sum += row[occ[j]];
                }
            }
        }
        return 0.5 * sum;
    }

    @Override
    public double deltaEFlip(LatticeConfig config, int site, int newSp) {
        int[] occ = config.getRawOcc();
        int oldSp = occ[site];
        if (oldSp == newSp) return 0.0;
        double dE = 0.0;
        for (int s = 0; s < nShells; s++) {
            double[] vNew = vShells[s][newSp];
            double[] vOld = vShells[s][oldSp];
            for (int j : neighbors[s][site]) {
                int spJ = occ[j];
                dE += vNew[spJ] - vOld[spJ];
            }
        }
        return dE;
    }

    @Override
    public double deltaEExchange(LatticeConfig config, int i, int j) {
        int[] occ = config.getRawOcc();
        int spI = occ[i];
        int spJ = occ[j];
        if (spI == spJ || i == j) return 0.0;
        double dE = 0.0;
        for (int s = 0; s < nShells; s++) {
            double[][] vs = vShells[s];
            double[] vJ = vs[spJ];
            double[] vI = vs[spI];
            for (int nb : neighbors[s][i]) {
                if (nb == j) continue;
                int spN = occ[nb];
                dE += vJ[spN] - vI[spN];
            }
            for (int nb : neighbors[s][j]) {
                if (nb == i) continue;
                int spN = occ[nb];
                dE += vI[spN] - vJ[spN];
            }
        }
        return dE;
    }

    private static int maxOffset(int nShells) {
        int max = 0;
        for (int s = 0; s < nShells; s++) {
            for (int[] o : BCC_SHELL_OFFSETS[s]) {
                max = Math.max(max, Math.max(Math.abs(o[0]), Math.max(Math.abs(o[1]), Math.abs(o[2]))));
            }
        }
        return max;
    }

    private static long packKey(int x, int y, int z, int M) {
        return ((long) x * M + y) * M + z;
    }

    private static int[][][] buildBccNeighbors(int L, int nShells) {
        int M = 2 * L;
        int N = 2 * L * L * L;
        int[] ux = new int[N], uy = new int[N], uz = new int[N];
        Map<Long, Integer> lookup = new HashMap<>(N * 2);
        int idx = 0;
        for (int x = 0; x < L; x++) {
            for (int y = 0; y < L; y++) {
                for (int z = 0; z < L; z++) {
                    ux[idx] = 2 * x; uy[idx] = 2 * y; uz[idx] = 2 * z;
                    lookup.put(packKey(ux[idx], uy[idx], uz[idx], M), idx++);
                    ux[idx] = 2 * x + 1; uy[idx] = 2 * y + 1; uz[idx] = 2 * z + 1;
                    lookup.put(packKey(ux[idx], uy[idx], uz[idx], M), idx++);
                }
            }
        }
        int[][][] nb = new int[nShells][N][];
        for (int s = 0; s < nShells; s++) {
            int[][] offs = BCC_SHELL_OFFSETS[s];
            for (int i = 0; i < N; i++) {
                int[] list = new int[offs.length];
                for (int c = 0; c < offs.length; c++) {
                    int nx = Math.floorMod(ux[i] + offs[c][0], M);
                    int ny = Math.floorMod(uy[i] + offs[c][1], M);
                    int nz = Math.floorMod(uz[i] + offs[c][2], M);
                    list[c] = lookup.get(packKey(nx, ny, nz, M));
                }
                nb[s][i] = list;
            }
        }
        return nb;
    }

    private static int[][][] buildBccShellOffsets() {
        List<int[][]> shells = new ArrayList<>();
        // Shell 1: (±1, ±1, ±1) — 8 neighbors
        List<int[]> s1 = new ArrayList<>();
        for (int a : new int[]{-1, 1}) for (int b : new int[]{-1, 1}) for (int c : new int[]{-1, 1}) s1.add(new int[]{a, b, c});
        shells.add(s1.toArray(int[][]::new));
        // Shell 2: (±2, 0, 0) perms — 6 neighbors
        shells.add(new int[][]{{2,0,0},{-2,0,0},{0,2,0},{0,-2,0},{0,0,2},{0,0,-2}});
        // Shell 3: (±2, ±2, 0) perms — 12 neighbors
        List<int[]> s3 = new ArrayList<>();
        for (int a : new int[]{-2, 2}) for (int b : new int[]{-2, 2}) {
            s3.add(new int[]{a, b, 0}); s3.add(new int[]{a, 0, b}); s3.add(new int[]{0, a, b});
        }
        shells.add(s3.toArray(int[][]::new));
        // Shell 4: (±3, ±1, ±1) perms — 24 neighbors
        List<int[]> s4 = new ArrayList<>();
        for (int a : new int[]{-3, 3}) for (int b : new int[]{-1, 1}) for (int c : new int[]{-1, 1}) {
            s4.add(new int[]{a, b, c}); s4.add(new int[]{b, a, c}); s4.add(new int[]{b, c, a});
        }
        shells.add(s4.toArray(int[][]::new));
        // Shell 5: (±2, ±2, ±2) — 8 neighbors
        List<int[]> s5 = new ArrayList<>();
        for (int a : new int[]{-2, 2}) for (int b : new int[]{-2, 2}) for (int c : new int[]{-2, 2}) s5.add(new int[]{a, b, c});
        shells.add(s5.toArray(int[][]::new));
        // Shell 6: (±4, 0, 0) perms — 6 neighbors
        shells.add(new int[][]{{4,0,0},{-4,0,0},{0,4,0},{0,-4,0},{0,0,4},{0,0,-4}});
        return shells.toArray(int[][][]::new);
    }
}
