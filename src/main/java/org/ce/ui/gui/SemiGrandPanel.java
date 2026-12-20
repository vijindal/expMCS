package org.ce.ui.gui;

import org.ce.calculation.CalculationDescriptor.ModelSpecifications;
import org.ce.calculation.CalculationResult;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.Range;
import org.ce.calculation.workflow.CalculationService;
import org.ce.model.ModelSession;
import org.ce.model.ProgressEvent;
import org.ce.model.ThermodynamicResult;
import org.ce.model.mcs.McsSuggester;
import org.ce.model.storage.Workspace.SystemId;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Semi-Grand Canonical Monte Carlo (SGMC) sidebar panel at fixed {@code (T, Δμ)}.
 *
 * <p>Drives {@link CalculationService#calculateSemiGrandScan} using
 * {@link org.ce.model.mcs.SemiGrandCanonicalEngine}, sampling equilibrium
 * composition {@code <x>}, enthalpy, CFs, and SRO/LRO.</p>
 */
public class SemiGrandPanel extends JPanel {

    private static final Color BG       = new Color(0x1E1E1E);
    private static final Color CARD_BG  = new Color(0x252526);
    private static final Color BORDER   = new Color(0x3C3C3C);
    private static final Color LABEL_FG = new Color(0xBBBBBB);
    private static final Color DIM_FG   = new Color(0x858585);
    private static final Color ERR_FG   = new Color(0xF44747);

    private final WorkbenchContext        context;
    private final CalculationService      service;
    private final Consumer<String>        statusSink;
    private final Consumer<String>        logSink;
    private final Consumer<Object>        resultSink;
    private final Consumer<ProgressEvent> chartSink;
    private final Runnable                clearOutputSink;

    private final JComboBox<String> elementsCombo  = makeEditable("Nb-Ti", "Nb-Zr", "Nb-Ti-V", "Nb-Ti-V-Zr");
    private final JComboBox<String> structureCombo = makeEditable("BCC_A2", "BCC_B2", "FCC_A1");
    private final JComboBox<String> modelCombo     = makeEditable("T", "T2");

    private final JSpinner tStartSpinner = new JSpinner(new SpinnerNumberModel(1000.0, 1.0, 10000.0, 50.0));
    private final JSpinner tEndSpinner   = new JSpinner(new SpinnerNumberModel(1000.0, 1.0, 10000.0, 50.0));
    private final JSpinner tStepSpinner  = new JSpinner(new SpinnerNumberModel(200.0, 1.0, 5000.0, 50.0));

    private final JPanel muPanel = new JPanel(new GridBagLayout());
    private final Map<String, JSpinner> deltaMuSpinners = new LinkedHashMap<>();

    private final JSpinner   lSpinner     = new JSpinner(new SpinnerNumberModel(6, 2, 24, 1));
    private final JSpinner   equilSpinner = new JSpinner(new SpinnerNumberModel(2160, 0, 10000000, 100));
    private final JSpinner   avgSpinner   = new JSpinner(new SpinnerNumberModel(4320, 10, 10000000, 100));
    private final JTextField seedField    = new JTextField();

    private final JButton runButton   = new JButton("Run SGMC");
    private final JButton abortButton = new JButton("Abort");
    private SwingWorker<?, ?> activeWorker = null;
    private boolean syncingCombos = false;

    public SemiGrandPanel(org.ce.ExpMcsContext appCtx,
                          WorkbenchContext context,
                          Consumer<String> statusSink,
                          Consumer<String> logSink,
                          Consumer<Object> resultSink,
                          Consumer<ProgressEvent> chartSink,
                          Runnable clearOutputSink) {
        this.context         = context;
        this.service         = appCtx.getCalculationService();
        this.statusSink      = statusSink;
        this.logSink         = logSink;
        this.resultSink      = resultSink;
        this.chartSink       = chartSink;
        this.clearOutputSink = clearOutputSink;

        setBackground(BG);
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel form = new JPanel(new GridBagLayout());
        form.setOpaque(false);
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;
        int r = 0;

        g.gridy = r++; g.insets = new Insets(0, 0, 8, 0);
        form.add(buildSystemCard(), g);

        g.gridy = r++; g.insets = new Insets(0, 0, 8, 0);
        form.add(buildTempCard(), g);

        muPanel.setBackground(CARD_BG);
        muPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        g.gridy = r++; g.insets = new Insets(0, 0, 8, 0);
        form.add(muPanel, g);

        g.gridy = r; g.insets = new Insets(0, 0, 0, 0);
        form.add(buildMcsCard(), g);

        JPanel scrollWrap = new JPanel(new BorderLayout());
        scrollWrap.setOpaque(false);
        scrollWrap.add(form, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(scrollWrap,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        add(scroll, BorderLayout.CENTER);

        runButton.addActionListener(e -> startSgmc());
        abortButton.addActionListener(e -> { if (activeWorker != null) activeWorker.cancel(true); });
        abortButton.setEnabled(false);
        abortButton.setForeground(ERR_FG);
        runButton.setPreferredSize(new Dimension(0, 32));
        abortButton.setPreferredSize(new Dimension(0, 32));
        JPanel btns = new JPanel(new GridLayout(1, 2, 6, 0));
        btns.setOpaque(false);
        btns.add(runButton);
        btns.add(abortButton);
        btns.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER),
                BorderFactory.createEmptyBorder(8, 0, 0, 0)));
        add(btns, BorderLayout.SOUTH);

        DocumentListener pushSys = new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { onSystemEdited(); }
            public void removeUpdate(DocumentEvent e)  { onSystemEdited(); }
            public void changedUpdate(DocumentEvent e) { onSystemEdited(); }
        };
        editorDoc(elementsCombo).addDocumentListener(pushSys);
        editorDoc(structureCombo).addDocumentListener(pushSys);
        editorDoc(modelCombo).addDocumentListener(pushSys);
        elementsCombo.addActionListener(e -> onSystemEdited());
        structureCombo.addActionListener(e -> onSystemEdited());
        modelCombo.addActionListener(e -> onSystemEdited());

        lSpinner.addChangeListener(e -> {
            var s = McsSuggester.suggest((Integer) lSpinner.getValue());
            equilSpinner.setValue(s.nEquil());
            avgSpinner.setValue(s.nAvg());
        });

        context.addChangeListener(this::syncFromContext);
        syncFromContext();
        rebuildDeltaMuPanel();
    }

    private JPanel buildSystemCard() {
        JPanel card = new JPanel(new GridBagLayout());
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;

        g.gridy = 0; g.gridwidth = 2; g.insets = new Insets(0, 0, 2, 0);
        card.add(sectionLabel("SYSTEM IDENTITY"), g);
        g.gridy = 1; g.insets = new Insets(0, 0, 6, 0);
        card.add(elementsCombo, g);
        g.gridy = 2; g.gridwidth = 1; g.weightx = 0.55; g.insets = new Insets(0, 0, 0, 4);
        card.add(structureCombo, g);
        g.gridx = 1; g.weightx = 0.45; g.insets = new Insets(0, 0, 0, 0);
        card.add(modelCombo, g);
        return card;
    }

    private JPanel buildTempCard() {
        JPanel card = new JPanel(new GridBagLayout());
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;

        g.gridy = 0; g.insets = new Insets(0, 0, 4, 0);
        card.add(sectionLabel("TEMPERATURE (K)"), g);
        JPanel grid = new JPanel(new GridLayout(1, 3, 4, 0));
        grid.setOpaque(false);
        grid.add(miniField("Start", tStartSpinner));
        grid.add(miniField("End", tEndSpinner));
        grid.add(miniField("Step", tStepSpinner));
        g.gridy = 1; g.insets = new Insets(0, 0, 0, 0);
        card.add(grid, g);
        return card;
    }

    private JPanel buildMcsCard() {
        JPanel card = new JPanel(new GridBagLayout());
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;

        g.gridy = 0; g.insets = new Insets(0, 0, 4, 0);
        card.add(sectionLabel("MCS PARAMETERS"), g);
        JPanel grid = new JPanel(new GridLayout(1, 3, 4, 0));
        grid.setOpaque(false);
        grid.add(miniField("L", lSpinner));
        grid.add(miniField("Equil", equilSpinner));
        grid.add(miniField("Avg", avgSpinner));
        g.gridy = 1; g.insets = new Insets(0, 0, 6, 0);
        card.add(grid, g);

        JPanel seedRow = new JPanel(new BorderLayout(6, 0));
        seedRow.setOpaque(false);
        JLabel sl = new JLabel("Seed (opt.)");
        sl.setForeground(LABEL_FG);
        sl.setFont(sl.getFont().deriveFont(11f));
        seedRow.add(sl, BorderLayout.WEST);
        seedRow.add(seedField, BorderLayout.CENTER);
        g.gridy = 2; g.insets = new Insets(0, 0, 0, 0);
        card.add(seedRow, g);
        return card;
    }

    private void rebuildDeltaMuPanel() {
        muPanel.removeAll();
        deltaMuSpinners.clear();
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;
        int r = 0;

        g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
        muPanel.add(sectionLabel("CHEMICAL POTENTIALS \u0394\u03BC (J/mol)"), g);

        List<String> elems = currentElements();
        if (!elems.isEmpty()) {
            JLabel refLbl = new JLabel(elems.get(0) + ": reference (\u0394\u03BC = 0)");
            refLbl.setForeground(DIM_FG);
            refLbl.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
            muPanel.add(refLbl, g);

            for (int i = 1; i < elems.size(); i++) {
                String el = elems.get(i);
                JSpinner sp = new JSpinner(new SpinnerNumberModel(0.0, -500000.0, 500000.0, 500.0));
                deltaMuSpinners.put(el, sp);
                JPanel row = new JPanel(new BorderLayout(6, 0));
                row.setOpaque(false);
                JLabel l = new JLabel("\u0394\u03BC(" + el + ")");
                l.setForeground(LABEL_FG);
                l.setFont(l.getFont().deriveFont(11f));
                row.add(l, BorderLayout.WEST);
                row.add(sp, BorderLayout.CENTER);
                g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
                muPanel.add(row, g);
            }
        }
        muPanel.revalidate();
        muPanel.repaint();
    }

    private void startSgmc() {
        String el = editorText(elementsCombo), str = editorText(structureCombo), mod = editorText(modelCombo);
        if (el.isBlank() || str.isBlank() || mod.isBlank()) return;
        List<String> elems = currentElements();
        if (elems.size() < 2) return;

        Long seed = null;
        String seedText = seedField.getText().trim();
        if (!seedText.isEmpty()) {
            try { seed = Long.parseLong(seedText); }
            catch (NumberFormatException ex) { logSink.accept("Error: invalid seed '" + seedText + "'"); return; }
        }

        double[] deltaMu = new double[elems.size()];
        for (int i = 1; i < elems.size(); i++) {
            deltaMu[i] = ((Number) deltaMuSpinners.get(elems.get(i)).getValue()).doubleValue();
        }
        Map<String, Range> equiatomic = new LinkedHashMap<>();
        double x0 = 1.0 / elems.size();
        for (int i = 1; i < elems.size(); i++) equiatomic.put(elems.get(i), Range.fixed(x0));

        ConditionsScan scan = new ConditionsScan(
                new Range(((Number) tStartSpinner.getValue()).doubleValue(),
                          ((Number) tEndSpinner.getValue()).doubleValue(),
                          ((Number) tStepSpinner.getValue()).doubleValue()),
                equiatomic);

        var mcs = new CalculationService.McsParams(
                ((Number) lSpinner.getValue()).intValue(),
                ((Number) equilSpinner.getValue()).intValue(),
                ((Number) avgSpinner.getValue()).intValue(),
                seed, false);

        clearOutputSink.run();
        runButton.setEnabled(false);
        abortButton.setEnabled(true);
        if (statusSink != null) statusSink.accept("Running Semi-Grand Canonical MC...");

        activeWorker = new SwingWorker<List<ThermodynamicResult>, String>() {
            @Override
            protected List<ThermodynamicResult> doInBackground() throws Exception {
                ModelSession session = service.getOrBuildSession(
                        new ModelSpecifications(el, str, mod, ModelSession.EngineConfig.MCS),
                        this::publish);
                return service.calculateSemiGrandScan(session, scan, deltaMu, mcs, this::publish, chartSink);
            }

            @Override
            protected void process(List<String> chunks) { chunks.forEach(logSink::accept); }

            @Override
            protected void done() {
                activeWorker = null;
                runButton.setEnabled(true);
                abortButton.setEnabled(false);
                try {
                    List<ThermodynamicResult> pts = get();
                    ModelSession built = service.getLastCachedSession();
                    if (built != null) context.setActiveSession(built);
                    resultSink.accept(new CalculationResult.Grid(List.of(pts)));
                    if (statusSink != null) statusSink.accept("SGMC complete.");
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    logSink.accept("SGMC Error: " + cause.getMessage());
                    if (statusSink != null) statusSink.accept("SGMC failed: " + cause.getMessage());
                }
            }
        };
        activeWorker.execute();
    }

    private void onSystemEdited() {
        if (syncingCombos) return;
        String el = editorText(elementsCombo), str = editorText(structureCombo), mod = editorText(modelCombo);
        if (!el.isBlank() && !str.isBlank() && !mod.isBlank()) context.setSystem(el, str, mod);
        rebuildDeltaMuPanel();
    }

    private void syncFromContext() {
        SystemId sys = context.getSystem();
        if (sys == null) return;
        syncingCombos = true;
        try {
            setEditorText(elementsCombo, sys.elements());
            setEditorText(structureCombo, sys.structure());
            setEditorText(modelCombo, sys.model());
        } finally {
            syncingCombos = false;
        }
        rebuildDeltaMuPanel();
    }

    private List<String> currentElements() {
        try {
            return new SystemId(editorText(elementsCombo), editorText(structureCombo), editorText(modelCombo)).elementList();
        } catch (Exception e) {
            return List.of("Nb", "Ti");
        }
    }

    private static JPanel miniField(String label, JSpinner spinner) {
        JPanel pnl = new JPanel(new BorderLayout(0, 1));
        pnl.setOpaque(false);
        JLabel l = new JLabel(label, SwingConstants.CENTER);
        l.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        l.setForeground(DIM_FG);
        pnl.add(l, BorderLayout.NORTH);
        spinner.setPreferredSize(new Dimension(1, 22));
        pnl.add(spinner, BorderLayout.CENTER);
        return pnl;
    }

    private static JLabel sectionLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        l.setForeground(DIM_FG);
        return l;
    }

    private static JComboBox<String> makeEditable(String... items) {
        JComboBox<String> cb = new JComboBox<>(items);
        cb.setEditable(true);
        cb.setPreferredSize(new Dimension(90, 24));
        return cb;
    }

    private static javax.swing.text.Document editorDoc(JComboBox<String> cb) {
        return ((JTextField) cb.getEditor().getEditorComponent()).getDocument();
    }

    private static String editorText(JComboBox<String> cb) {
        return ((JTextField) cb.getEditor().getEditorComponent()).getText().trim();
    }

    private static void setEditorText(JComboBox<String> cb, String text) {
        JTextField tf = (JTextField) cb.getEditor().getEditorComponent();
        if (!tf.getText().equals(text)) tf.setText(text);
    }
}
