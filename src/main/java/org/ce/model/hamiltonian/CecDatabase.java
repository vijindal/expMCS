package org.ce.model.hamiltonian;

import org.ce.model.storage.DataStore.HamiltonianStore;
import org.ce.model.storage.Workspace.SystemId;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Decides where a system's CECs come from. This is the single place that does so:
 * {@code ModelSession.Builder}, the CLI {@code view} command and the web and MCP
 * frontends all call {@link #lookup}, so every caller gets the same numbers for the
 * same system.
 *
 * <p><b>CEC databases.</b> A stored Hamiltonian whose JSON carries
 * {@code "database": true} is a database. Any subsystem of its elements (two or more,
 * same structure and model) is served from it by {@link SubsystemExtractor}: binary
 * and lower-order CECs are inherited unchanged in the CVCF basis (Jindal &amp; Lele
 * 2025, Eq. 30), so they are extracted, never transformed. No separate file is kept per
 * subsystem; one stored for an element set a database covers is ignored.</p>
 *
 * <p><b>Element order.</b> CVCF term names label species by letter (A, B, C, ...) in
 * the database's element order, and some callers still pass composition positionally.
 * A subsystem must therefore list its elements in the database's relative order
 * ({@code Nb-Ti}, not {@code Ti-Nb}); anything else is rejected rather than silently
 * reordered.</p>
 *
 * <p>An element set that no database covers falls back to its own stored file, if
 * one exists.</p>
 */
public final class CecDatabase {

    private CecDatabase() {}

    /** A stored Hamiltonian marked as a CEC database. */
    public record Database(String id, List<String> elements, String structure, String model, CECEntry entry) {}

    /**
     * The CECs for one system and where they came from.
     *
     * @param entry      the CECs to use
     * @param sourceId   a label for the source: the database ID, the database ID plus the
     *                   subsystem in brackets (e.g. {@code Nb-Ti-V-Zr_BCC_A2_T_CVCF[Nb-Ti]}),
     *                   or a stored file's own ID
     * @param databaseId the database it came from, or null for a stand-alone stored file
     */
    public record Resolved(CECEntry entry, String sourceId, String databaseId) {
        public boolean fromDatabase() { return databaseId != null; }
        /** True when {@link #entry} is a subsystem extracted from a larger database. */
        public boolean extracted() { return databaseId != null && !databaseId.equals(sourceId); }
    }

    /** True if {@code entry} is marked as a CEC database. */
    public static boolean isDatabase(CECEntry entry) {
        return entry != null && Boolean.TRUE.equals(entry.database);
    }

    /** Every stored CEC database, in ID order. */
    public static List<Database> list(HamiltonianStore store) throws IOException {
        List<Database> out = new ArrayList<>();
        for (String id : store.listIds()) {
            if (!id.endsWith("_CVCF")) continue;
            CECEntry e = store.load(id);
            if (!isDatabase(e) || e.elements == null || e.structurePhase == null) continue;
            out.add(new Database(id, new SystemId(e.elements, e.structurePhase, "T").elementList(),
                    e.structurePhase, bareModel(e.model == null ? "T" : e.model), e));
        }
        return out;
    }

    /**
     * One system a caller can run.
     *
     * @param id         the system's Hamiltonian ID, e.g. {@code Nb-Ti_BCC_A2_T_CVCF}
     * @param databaseId the CEC database it is served from, or null for a stand-alone stored file
     */
    public record SystemEntry(String id, List<String> elements, String structure, String model,
                              String databaseId, boolean hasTempTerms) {}

    /**
     * Every system that {@link #lookup} can resolve: each database and every subsystem
     * of it (two or more elements, in database order), then each stored {@code _CVCF}
     * file whose elements no database covers.
     */
    public static List<SystemEntry> listSystems(HamiltonianStore store) throws IOException {
        List<Database> dbs = list(store);
        List<SystemEntry> out = new ArrayList<>();
        for (Database db : dbs) {
            List<String> els = db.elements();
            int K = els.size();
            // Subsets by size, largest first; within a size, in database order.
            for (int size = K; size >= 2; size--) {
                for (int mask = (1 << K) - 1; mask > 0; mask--) {
                    if (Integer.bitCount(mask) != size) continue;
                    List<String> sub = new ArrayList<>();
                    for (int i = 0; i < K; i++) if ((mask & (1 << (K - 1 - i))) != 0) sub.add(els.get(i));
                    CECEntry e = size == K ? db.entry() : SubsystemExtractor.extract(db.entry(), els, sub);
                    out.add(new SystemEntry(String.join("-", sub) + "_" + db.structure() + "_" + db.model() + "_CVCF",
                            List.copyOf(sub), db.structure(), db.model(), db.id(), e.hasTemperatureDependentTerms()));
                }
            }
        }
        for (String id : store.listIds()) {
            if (!id.endsWith("_CVCF")) continue;
            CECEntry e = store.load(id);
            if (isDatabase(e) || e.elements == null || e.structurePhase == null) continue;
            List<String> els = new SystemId(e.elements, e.structurePhase, "T").elementList();
            String model = bareModel(e.model == null ? "T" : e.model);
            boolean covered = dbs.stream().anyMatch(db -> db.structure().equalsIgnoreCase(e.structurePhase)
                    && db.model().equalsIgnoreCase(model) && db.elements().containsAll(els));
            if (covered) continue;
            out.add(new SystemEntry(id, els, e.structurePhase, model, null, e.hasTemperatureDependentTerms()));
        }
        return out;
    }

    /**
     * Resolves the CECs for {@code system}: from the CEC database that covers its
     * elements, else from the system's own stored file.
     *
     * @throws IllegalArgumentException if the elements are covered by a database but
     *         are listed out of the database's order, repeat an element, or number fewer
     *         than two
     * @throws IllegalStateException if more than one database covers the elements, or no
     *         CECs exist for the system at all
     */
    public static Resolved lookup(HamiltonianStore store, SystemId system) throws IOException {
        String structure = system.structure().trim();
        String model = bareModel(system.model());
        List<String> want = system.elementList();

        List<Database> covering = new ArrayList<>();
        for (Database db : list(store)) {
            if (db.structure().equalsIgnoreCase(structure) && db.model().equalsIgnoreCase(model)
                    && db.elements().containsAll(want)) {
                covering.add(db);
            }
        }
        if (covering.size() > 1) {
            throw new IllegalStateException("Elements " + system.elements()
                    + " are covered by more than one CEC database " + covering.stream().map(Database::id).toList()
                    + ". Keep one database per element set.");
        }
        if (covering.size() == 1) {
            Database db = covering.get(0);
            checkOrder(want, db);
            if (want.size() == db.elements().size()) {
                return new Resolved(db.entry(), db.id(), db.id());
            }
            CECEntry sub = SubsystemExtractor.extract(db.entry(), db.elements(), want);
            return new Resolved(sub, db.id() + "[" + String.join("-", want) + "]", db.id());
        }

        String ownId = String.join("-", want) + "_" + structure + "_" + model + "_CVCF";
        if (store.exists(ownId)) {
            return new Resolved(store.load(ownId), ownId, null);
        }
        List<String> dbs = list(store).stream().map(Database::id).toList();
        throw new IllegalStateException("No CECs for " + system.elements() + " / " + structure + " / " + model
                + ": no CEC database covers these elements" + (dbs.isEmpty() ? "" : " (databases: " + dbs + ")")
                + " and no stored Hamiltonian '" + ownId + "' exists.");
    }

    /** Requires {@code want} to be at least two distinct elements in the database's relative order. */
    private static void checkOrder(List<String> want, Database db) {
        if (want.size() < 2) {
            throw new IllegalArgumentException("A system needs at least 2 elements, got " + want + ".");
        }
        int prev = -1;
        for (String el : want) {
            int idx = db.elements().indexOf(el);
            if (idx <= prev) {
                List<String> ordered = db.elements().stream().filter(want::contains).toList();
                throw new IllegalArgumentException("Elements must be distinct and listed in the CEC database's order: use "
                        + String.join("-", ordered) + ", not " + String.join("-", want)
                        + " (database " + db.id() + ").");
            }
            prev = idx;
        }
    }

    /** {@code T_CVCF} -> {@code T}; the CVCF basis is implied everywhere. */
    private static String bareModel(String model) {
        String m = model.trim();
        return m.toUpperCase(Locale.ROOT).endsWith("_CVCF") ? m.substring(0, m.length() - 5) : m;
    }
}
