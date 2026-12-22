package org.ce.model.hamiltonian;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.ce.calculation.EciValidator;
import org.ce.model.ModelSession;
import org.ce.model.ModelSession.EngineConfig;
import org.ce.model.cluster.CvCfBasis;
import org.ce.model.storage.DataStore.HamiltonianStore;
import org.ce.model.storage.Workspace;
import org.ce.model.storage.Workspace.SystemId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Where a system's CECs come from: {@link CecDatabase} and its use by {@link ModelSession.Builder}. */
class CecDatabaseTest {

    private static final String DB = "Nb-Ti-V-Zr_BCC_A2_T_CVCF";

    /** The shipped workspace store (./data/CEWorkbench). */
    private static HamiltonianStore shipped() {
        return new HamiltonianStore(new Workspace());
    }

    @Test
    void everySubsystemOfTheShippedDatabaseResolvesAndValidates() throws Exception {
        HamiltonianStore store = shipped();
        List<CecDatabase.SystemEntry> fromDb = CecDatabase.listSystems(store).stream()
                .filter(s -> DB.equals(s.databaseId())).toList();
        assertEquals(11, fromDb.size(), "6 binaries + 4 ternaries + the quaternary");

        for (CecDatabase.SystemEntry s : fromDb) {
            CecDatabase.Resolved r = CecDatabase.lookup(store,
                    new SystemId(String.join("-", s.elements()), "BCC_A2", "T"));
            assertEquals(DB, r.databaseId());
            assertEquals(s.elements().size() < 4, r.extracted(), s.id());
            // Strict check: every term name maps onto the subsystem's basis and every basis CF is covered,
            // so nothing is silently left at 0.
            var v = EciValidator.validate(r.entry(),
                    CvCfBasis.getNonPointCfNames("BCC_A2", "T", s.elements().size()));
            assertTrue(v.isValid(), s.id() + ": " + v.message());
        }
    }

    @Test
    void binaryExtractionCarriesTheDatabasePairValues() throws Exception {
        // Nb-Zr 1NN / 2NN pair CECs as stored in the database (CF_47, CF_41): a = 7401.6, 3700.8 J/mol.
        CecDatabase.Resolved r = CecDatabase.lookup(shipped(), new SystemId("Nb-Zr", "BCC_A2", "T"));
        assertEquals(DB + "[Nb-Zr]", r.sourceId());
        CECEntry.CECTerm v21 = term(r.entry(), "v21AB"), v22 = term(r.entry(), "v22AB");
        assertEquals(7401.6, v21.a, 1e-9);
        assertEquals(6.6432, v21.b, 1e-9);
        assertEquals(3700.8, v22.a, 1e-9);
    }

    @Test
    void sessionBuilderUsesTheDatabaseForASubsystem() throws Exception {
        ModelSession s = new ModelSession.Builder(shipped())
                .build(new SystemId("Ti-V", "BCC_A2", "T"), EngineConfig.MCS, null);
        assertEquals(DB + "[Ti-V]", s.resolvedHamiltonianId);
        assertEquals(4, s.cecEntry.cecTerms.length);
    }

    @Test
    void elementsOutOfDatabaseOrderAreRejected() {
        var e = assertThrows(IllegalArgumentException.class,
                () -> CecDatabase.lookup(shipped(), new SystemId("Ti-Nb", "BCC_A2", "T")));
        assertTrue(e.getMessage().contains("use Nb-Ti"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> CecDatabase.lookup(shipped(), new SystemId("Nb-Nb", "BCC_A2", "T")));
    }

    @Test
    void databaseWinsOverAStandaloneFileAndUncoveredSystemsFallBack(@TempDir Path root) throws Exception {
        HamiltonianStore store = new HamiltonianStore(new Workspace(root));
        CECEntry db = shipped().load(DB);
        store.save(DB, db);

        CECEntry standalone = CecDatabase.lookup(store, new SystemId("Nb-Ti", "BCC_A2", "T")).entry();
        for (CECEntry.CECTerm t : standalone.cecTerms) t.a = 999.0;   // a conflicting stand-alone copy
        standalone.database = null;
        store.save("Nb-Ti_BCC_A2_T_CVCF", standalone);

        CecDatabase.Resolved r = CecDatabase.lookup(store, new SystemId("Nb-Ti", "BCC_A2", "T"));
        assertEquals(DB + "[Nb-Ti]", r.sourceId(), "the database must win over a stand-alone file");
        assertEquals(6240.0, term(r.entry(), "v21AB").a, 1e-9);

        // An element set no database covers still loads its own file.
        CECEntry other = new ObjectMapper().readValue(
                Files.readString(new Workspace().hamiltonianFile("Mo-Nb-Ta_BCC_A2_T_CVCF")), CECEntry.class);
        store.save("Mo-Nb-Ta_BCC_A2_T_CVCF", other);
        CecDatabase.Resolved o = CecDatabase.lookup(store, new SystemId("Mo-Nb-Ta", "BCC_A2", "T"));
        assertFalse(o.fromDatabase());
        assertEquals("Mo-Nb-Ta_BCC_A2_T_CVCF", o.sourceId());

        var missing = assertThrows(IllegalStateException.class,
                () -> CecDatabase.lookup(store, new SystemId("Cu-Au", "BCC_A2", "T")));
        assertTrue(missing.getMessage().contains("no CEC database covers"), missing.getMessage());
    }

    @Test
    void twoDatabasesCoveringTheSameElementsIsAnError(@TempDir Path root) throws Exception {
        HamiltonianStore store = new HamiltonianStore(new Workspace(root));
        CECEntry db = shipped().load(DB);
        store.save(DB, db);
        CECEntry ternary = CecDatabase.lookup(store, new SystemId("Nb-Ti-V", "BCC_A2", "T")).entry();
        ternary.database = true;
        store.save("Nb-Ti-V_BCC_A2_T_CVCF", ternary);
        assertThrows(IllegalStateException.class,
                () -> CecDatabase.lookup(store, new SystemId("Nb-Ti", "BCC_A2", "T")));
    }

    private static CECEntry.CECTerm term(CECEntry e, String name) {
        for (CECEntry.CECTerm t : e.cecTerms) if (name.equals(t.name)) return t;
        throw new AssertionError("No term " + name + " in " + e.elements);
    }
}
