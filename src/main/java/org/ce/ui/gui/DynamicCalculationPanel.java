package org.ce.ui.gui;

import org.ce.calculation.CalculationDescriptor.JobSpecifications;
import org.ce.calculation.CalculationDescriptor.Mode;
import org.ce.calculation.CalculationDescriptor.ModelSpecifications;
import org.ce.calculation.CalculationDescriptor.Parameter;
import org.ce.calculation.CalculationDescriptor.Property;
import org.ce.calculation.ConditionsScan;
import org.ce.calculation.QuantityDescriptor;
import org.ce.calculation.Range;
import org.ce.calculation.workflow.CalculationService;
import org.ce.model.ModelSession;
import org.ce.model.ProgressEvent;
import org.ce.model.mcs.McsSuggester;
import org.ce.model.storage.Workspace.SystemId;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * MCS-focused simulation control panel in the Explorer sidebar.
 *
 * <p>Provides system identity selectors, segmented Run Mode (Single Point,
 * T-Scan with Thermodynamic Integration, Composition Scan), MCS engine parameters
 * ({@code L}, {@code nEquil}, {@code nAvg}, {@code REMC}, {@code Seed}), and
 * multi-quantity selection for scan plots.</p>
 */
public class DynamicCalculationPanel extends JPanel {

    private static final Color BG        = new Color(0x1E1E1E);
    private static final Color CARD_BG   = new Color(0x252526);
    private static final Color BORDER    = new Color(0x3C3C3C);
    private static final Color LABEL_FG  = new Color(0xBBBBBB);
    private static final Color DIM_FG    = new Color(0x858585);
    private static final Color ACCENT_FG = new Color(0x9CDCFE);
    private static final Color WARN_FG   = new Color(0xDCDCAA);
    private static final Color ERR_FG    = new Color(0xF44747);

    private static final Color DOT_READY = new Color(0x4EC9B0);
    private static final Color DOT_BUSY  = new Color(0xDCDCAA);
    private static final Color DOT_NONE  = new Color(0xF44747);

    public enum RunMode { SINGLE, T_SCAN, X_SCAN }

    private final WorkbenchContext          context;
    private final CalculationService        service;
    private final Consumer<String>          statusSink;
    private final Consumer<String>          logSink;
    private final Consumer<Object>          resultSink;
    private final Consumer<ProgressEvent>   chartSink;
    private final Runnable                  clearOutputSink;
    private final QuantitiesPanel           quantitiesPanel;

    // ── System identity ───────────────────────────────────────────────────────
    private final JComboBox<String> elementsCombo  = makeEditable(
            "Nb-Ti", "Nb-Zr", "V-Zr", "Nb-Ti-V", "Mo-Nb-Ta", "Nb-Ti-V-Zr", "Al-Nb-Ti-V");
    private final JComboBox<String> structureCombo = makeEditable("BCC_A2", "BCC_B2", "FCC_A1", "HCP_A3");
    private final JComboBox<String> modelCombo     = makeEditable("T", "T2");

    private final DotIcon sessionDot   = new DotIcon(DOT_NONE);
    private final JLabel  sessionLabel = new JLabel("No session");
    private boolean       buildingSession = false;

    // ── Run Mode toggle ───────────────────────────────────────────────────────
    private RunMode runMode = RunMode.T_SCAN;
    private final JToggleButton singleBtn = new JToggleButton("Single Pt");
    private final JToggleButton tScanBtn  = new JToggleButton("T-Scan (TI)");
    private final JToggleButton xScanBtn  = new JToggleButton("x-Scan");

    // ── Conditions form ───────────────────────────────────────────────────────
    private final JPanel formBody = new JPanel(new GridBagLayout());
    private final JSpinner tSingleSpinner = new JSpinner(new SpinnerNumberModel(1000.0, 1.0, 10000.0, 50.0));
    private final JSpinner tStartSpinner  = new JSpinner(new SpinnerNumberModel(400.0, 1.0, 10000.0, 50.0));
    private final JSpinner tEndSpinner    = new JSpinner(new SpinnerNumberModel(2000.0, 1.0, 10000.0, 50.0));
    private final JSpinner tStepSpinner   = new JSpinner(new SpinnerNumberModel(200.0, 1.0, 5000.0, 50.0));

    private final JComboBox<String> scanElementCombo = new JComboBox<>();
    private final JSpinner xStartSpinner = new JSpinner(new SpinnerNumberModel(0.1, 0.0, 1.0, 0.05));
    private final JSpinner xEndSpinner   = new JSpinner(new SpinnerNumberModel(0.9, 0.0, 1.0, 0.05));
    private final JSpinner xStepSpinner  = new JSpinner(new SpinnerNumberModel(0.1, 0.01, 1.0, 0.05));

    private final Map<String, JSpinner> fixedCompSpinners = new LinkedHashMap<>();
    private final JLabel dependentCompLabel = new JLabel();

    // ── MCS Engine controls ───────────────────────────────────────────────────
    private final JSpinner  lSpinner     = new JSpinner(new SpinnerNumberModel(6, 2, 24, 1));
    private final JSpinner  equilSpinner = new JSpinner(new SpinnerNumberModel(2160, 0, 10000000, 100));
    private final JSpinner  avgSpinner   = new JSpinner(new SpinnerNumberModel(4320, 10, 10000000, 100));
    private final JLabel    siteBadge    = new JLabel();
    private final JLabel    mcsHintLabel = new JLabel();
    private final JCheckBox remcCheck    = new JCheckBox("REMC (Parallel Tempering)");
    private final JTextField seedField   = new JTextField();

    // ── Execution controls ────────────────────────────────────────────────────
    private final JButton      runButton   = new JButton("Run Simulation");
    private final JButton      abortButton = new JButton("Abort");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private SwingWorker<?, ?>  activeWorker = null;
    private boolean            syncingCombos = false;

    public DynamicCalculationPanel(org.ce.ExpMcsContext appCtx,
                                   WorkbenchContext context,
                                   Consumer<String> statusSink,
                                   Consumer<String> logSink,
                                   Consumer<Object> resultSink,
                                   Consumer<ProgressEvent> chartSink,
                                   Runnable clearOutputSink,
                                   QuantityDescriptor.SelectionModel quantityModel) {
        this.context         = context;
        this.service         = appCtx.getCalculationService();
        this.statusSink      = statusSink;
        this.logSink         = logSink;
        this.resultSink      = resultSink;
        this.chartSink       = chartSink;
        this.clearOutputSink = clearOutputSink;
        this.quantitiesPanel = new QuantitiesPanel(quantityModel, context);

        setBackground(BG);
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        add(buildSystemCard(), BorderLayout.NORTH);

        // Wire system identity listeners
        DocumentListener pushSystem = new DocumentListener() {
            public void insertUpdate(DocumentEvent e)  { onSystemEdited(); }
            public void removeUpdate(DocumentEvent e)  { onSystemEdited(); }
            public void changedUpdate(DocumentEvent e) { onSystemEdited(); }
        };
        editorDoc(elementsCombo).addDocumentListener(pushSystem);
        editorDoc(structureCombo).addDocumentListener(pushSystem);
        editorDoc(modelCombo).addDocumentListener(pushSystem);
        elementsCombo.addActionListener(e -> onSystemEdited());
        structureCombo.addActionListener(e -> onSystemEdited());
        modelCombo.addActionListener(e -> onSystemEdited());

        context.addChangeListener(this::syncCombosFromContext);
        context.addSessionListener(this::onSessionChanged);

        // Wire Run Mode toggle
        ButtonGroup modeGroup = new ButtonGroup();
        for (JToggleButton btn : List.of(singleBtn, tScanBtn, xScanBtn)) {
            modeGroup.add(btn);
            btn.setFocusPainted(false);
            btn.setFont(btn.getFont().deriveFont(Font.BOLD, 10f));
        }
        tScanBtn.setSelected(true);
        singleBtn.addActionListener(e -> setRunMode(RunMode.SINGLE));
        tScanBtn.addActionListener(e -> setRunMode(RunMode.T_SCAN));
        xScanBtn.addActionListener(e -> setRunMode(RunMode.X_SCAN));

        scanElementCombo.addActionListener(e -> rebuildForm());

        // Wire McsSuggester auto-rescaling when L changes
        lSpinner.addChangeListener(e -> updateMcsSuggestion());
        updateMcsSuggestion();

        // Scrollable form body
        formBody.setBackground(BG);
        JPanel scrollWrap = new JPanel(new BorderLayout());
        scrollWrap.setOpaque(false);
        scrollWrap.add(formBody, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(scrollWrap,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getViewport().setBackground(BG);
        add(scroll, BorderLayout.CENTER);

        add(buildFooter(), BorderLayout.SOUTH);

        // Initial populate
        pushSystemToContext();
        syncCombosFromContext();
        rebuildForm();
        updateButtonState();
    }

    // =========================================================================
    // System Identity Card
    // =========================================================================

    private JPanel buildSystemCard() {
        elementsCombo.setPreferredSize(null);
        structureCombo.setPreferredSize(null);
        modelCombo.setPreferredSize(null);

        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(CARD_BG);
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));

        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;

        int row = 0;
        g.gridy = row++; g.gridwidth = 2; g.insets = new Insets(0, 0, 2, 0);
        p.add(sectionLabel("SYSTEM IDENTITY"), g);

        g.gridy = row++; g.insets = new Insets(0, 0, 6, 0);
        p.add(elementsCombo, g);

        g.gridy = row++; g.gridwidth = 1; g.weightx = 0.55; g.insets = new Insets(0, 0, 6, 4);
        p.add(structureCombo, g);
        g.gridx = 1; g.weightx = 0.45; g.insets = new Insets(0, 0, 6, 0);
        p.add(modelCombo, g);

        g.gridx = 0; g.gridy = row; g.gridwidth = 2; g.weightx = 1.0; g.insets = new Insets(0, 0, 0, 0);
        JPanel statusRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        statusRow.setOpaque(false);
        sessionLabel.setForeground(ACCENT_FG);
        sessionLabel.setFont(sessionLabel.getFont().deriveFont(11f));
        statusRow.add(new JLabel(sessionDot));
        statusRow.add(sessionLabel);
        p.add(statusRow, g);

        return p;
    }

    private JPanel buildFooter() {
        runButton.addActionListener(e -> startExecution());
        abortButton.addActionListener(e -> { if (activeWorker != null) activeWorker.cancel(true); });
        abortButton.setEnabled(false);
        abortButton.setForeground(ERR_FG);
        runButton.setPreferredSize(new Dimension(0, 32));
        abortButton.setPreferredSize(new Dimension(0, 32));

        JPanel btnRow = new JPanel(new GridLayout(1, 2, 6, 0));
        btnRow.setOpaque(false);
        btnRow.add(runButton);
        btnRow.add(abortButton);

        progressBar.setStringPainted(true);
        progressBar.setString("Idle");
        progressBar.setPreferredSize(new Dimension(0, 16));
        progressBar.setFont(progressBar.getFont().deriveFont(10f));

        JPanel footer = new JPanel(new BorderLayout(0, 6));
        footer.setBackground(BG);
        footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER),
                BorderFactory.createEmptyBorder(8, 0, 0, 0)));
        footer.add(btnRow, BorderLayout.NORTH);
        footer.add(progressBar, BorderLayout.SOUTH);
        return footer;
    }

    // =========================================================================
    // Form Rebuild
    // =========================================================================

    private void setRunMode(RunMode mode) {
        this.runMode = mode;
        quantitiesPanel.setTiAvailable(mode == RunMode.T_SCAN);
        rebuildForm();
    }

    private void rebuildForm() {
        formBody.removeAll();
        fixedCompSpinners.clear();

        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;
        int row = 0;

        // 1. Run Mode toggle bar
        JPanel modeRow = new JPanel(new GridLayout(1, 3, 3, 0));
        modeRow.setOpaque(false);
        modeRow.add(singleBtn);
        modeRow.add(tScanBtn);
        modeRow.add(xScanBtn);
        g.gridy = row++; g.insets = new Insets(0, 0, 8, 0);
        formBody.add(modeRow, g);

        // 2. Conditions Card
        g.gridy = row++; g.insets = new Insets(0, 0, 8, 0);
        formBody.add(buildConditionsCard(), g);

        // 3. MCS Parameters Card
        g.gridy = row++; g.insets = new Insets(0, 0, 8, 0);
        formBody.add(buildMcsCard(), g);

        // 4. Plot Quantities Card
        JPanel qtyCard = new JPanel(new BorderLayout());
        qtyCard.setBackground(CARD_BG);
        qtyCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        qtyCard.add(quantitiesPanel, BorderLayout.CENTER);
        g.gridy = row++; g.insets = new Insets(0, 0, 4, 0);
        formBody.add(qtyCard, g);

        // Bottom glue
        g.gridy = row; g.weighty = 1.0; g.fill = GridBagConstraints.BOTH;
        JPanel spacer = new JPanel();
        spacer.setOpaque(false);
        formBody.add(spacer, g);

        formBody.revalidate();
        formBody.repaint();
        updateButtonState();
    }

    private JPanel buildConditionsCard() {
        JPanel card = new JPanel(new GridBagLayout());
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));

        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1.0;
        g.gridx = 0;
        int r = 0;

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.add(sectionLabel("CONDITIONS"), BorderLayout.WEST);
        JLabel tiNote = new JLabel(runMode == RunMode.T_SCAN ? "TI -> G, S" : "H, Cp, CFs, SRO");
        tiNote.setFont(tiNote.getFont().deriveFont(10f));
        tiNote.setForeground(ACCENT_FG);
        hdr.add(tiNote, BorderLayout.EAST);
        g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
        card.add(hdr, g);

        // Temperature row(s)
        if (runMode == RunMode.T_SCAN) {
            g.gridy = r++; g.insets = new Insets(0, 0, 2, 0);
            card.add(fieldLabel("Temperature T (K)"), g);
            JPanel tGrid = new JPanel(new GridLayout(1, 3, 4, 0));
            tGrid.setOpaque(false);
            tGrid.add(miniField("Start", tStartSpinner));
            tGrid.add(miniField("End", tEndSpinner));
            tGrid.add(miniField("Step", tStepSpinner));
            g.gridy = r++; g.insets = new Insets(0, 0, 8, 0);
            card.add(tGrid, g);
        } else {
            g.gridy = r++; g.insets = new Insets(0, 0, 2, 0);
            card.add(fieldLabel("Temperature T (K)"), g);
            tSingleSpinner.setPreferredSize(new Dimension(1, 24));
            g.gridy = r++; g.insets = new Insets(0, 0, 8, 0);
            card.add(tSingleSpinner, g);
        }

        // Composition rows
        List<String> elems = currentSystemId().elementList();
        if (elems.size() >= 2) {
            String depEl = elems.get(0);
            List<String> indep = elems.subList(1, elems.size());

            if (runMode == RunMode.X_SCAN) {
                String prevSelected = (String) scanElementCombo.getSelectedItem();
                scanElementCombo.removeAllItems();
                for (String el : indep) scanElementCombo.addItem(el);
                if (prevSelected != null && indep.contains(prevSelected)) {
                    scanElementCombo.setSelectedItem(prevSelected);
                }
                String scanEl = (String) scanElementCombo.getSelectedItem();

                if (indep.size() > 1) {
                    g.gridy = r++; g.insets = new Insets(0, 0, 2, 0);
                    card.add(fieldLabel("Scan Element"), g);
                    g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
                    card.add(scanElementCombo, g);
                }

                g.gridy = r++; g.insets = new Insets(0, 0, 2, 0);
                card.add(fieldLabel("x(" + scanEl + ") Range"), g);
                JPanel xGrid = new JPanel(new GridLayout(1, 3, 4, 0));
                xGrid.setOpaque(false);
                xGrid.add(miniField("Start", xStartSpinner));
                xGrid.add(miniField("End", xEndSpinner));
                xGrid.add(miniField("Step", xStepSpinner));
                g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
                card.add(xGrid, g);

                double defFixed = Math.round((1.0 / elems.size()) * 100.0) / 100.0;
                for (String el : indep) {
                    if (el.equals(scanEl)) continue;
                    JSpinner sp = new JSpinner(new SpinnerNumberModel(defFixed, 0.0, 1.0, 0.05));
                    sp.addChangeListener(e -> updateDependentCompositionLabel());
                    fixedCompSpinners.put(el, sp);
                    g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
                    card.add(labeledRow("x(" + el + ") fixed", sp), g);
                }
            } else {
                double defVal = Math.round((1.0 / elems.size()) * 1000.0) / 1000.0;
                for (String el : indep) {
                    JSpinner sp = new JSpinner(new SpinnerNumberModel(defVal, 0.0, 1.0, 0.05));
                    sp.addChangeListener(e -> updateDependentCompositionLabel());
                    fixedCompSpinners.put(el, sp);
                    g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
                    card.add(labeledRow("x(" + el + ")", sp), g);
                }
            }

            dependentCompLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            updateDependentCompositionLabel();
            g.gridy = r++; g.insets = new Insets(2, 0, 0, 0);
            card.add(dependentCompLabel, g);
            if (runMode == RunMode.X_SCAN) {
                dependentCompLabel.setText(depEl + " (derived: 1 - sum)");
                dependentCompLabel.setForeground(DIM_FG);
            }
        }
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
        int r = 0;

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        hdr.add(sectionLabel("MCS ENGINE"), BorderLayout.WEST);
        siteBadge.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        hdr.add(siteBadge, BorderLayout.EAST);
        g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
        card.add(hdr, g);

        JPanel row = new JPanel(new GridLayout(1, 3, 4, 0));
        row.setOpaque(false);
        row.add(miniField("L", lSpinner));
        row.add(miniField("Equil", equilSpinner));
        row.add(miniField("Avg", avgSpinner));
        g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
        card.add(row, g);

        mcsHintLabel.setFont(mcsHintLabel.getFont().deriveFont(10f));
        mcsHintLabel.setForeground(DIM_FG);
        g.gridy = r++; g.insets = new Insets(0, 0, 6, 0);
        card.add(mcsHintLabel, g);

        remcCheck.setOpaque(false);
        remcCheck.setForeground(LABEL_FG);
        remcCheck.setFont(remcCheck.getFont().deriveFont(11f));
        remcCheck.setEnabled(runMode == RunMode.T_SCAN);
        if (runMode != RunMode.T_SCAN) remcCheck.setSelected(false);
        remcCheck.setToolTipText("Run Parallel Tempering (ReplicaExchangeEngine) across the temperature ladder");
        g.gridy = r++; g.insets = new Insets(0, 0, 4, 0);
        card.add(remcCheck, g);

        seedField.setToolTipText("Optional integer RNG seed for deterministic runs (leave blank for random)");
        seedField.setPreferredSize(new Dimension(1, 22));
        g.gridy = r; g.insets = new Insets(0, 0, 0, 0);
        card.add(labeledRow("Seed (opt.)", seedField), g);

        return card;
    }

    private void updateMcsSuggestion() {
        int L = (Integer) lSpinner.getValue();
        McsSuggester.Suggestion s = McsSuggester.suggest(L);
        equilSpinner.setValue(s.nEquil());
        avgSpinner.setValue(s.nAvg());
        int N = 2 * L * L * L;
        siteBadge.setText("N = " + N + (L < 6 ? " (small)" : " sites"));
        siteBadge.setForeground(L < 6 ? WARN_FG : ACCENT_FG);
        mcsHintLabel.setText(String.format("Suggested: >=%d equil, >=%d avg", s.nEquil(), s.nAvg()));
    }

    private void updateDependentCompositionLabel() {
        List<String> elems = currentSystemId().elementList();
        if (elems.isEmpty()) return;
        String depEl = elems.get(0);
        if (runMode == RunMode.X_SCAN) {
            dependentCompLabel.setText(depEl + " (derived: 1 - sum)");
            dependentCompLabel.setForeground(DIM_FG);
            return;
        }
        double sum = 0.0;
        for (JSpinner sp : fixedCompSpinners.values()) {
            sum += ((Number) sp.getValue()).doubleValue();
        }
        double rem = 1.0 - sum;
        dependentCompLabel.setText(String.format("x(%s) = %.4f (derived)", depEl, rem));
        dependentCompLabel.setForeground(rem < -1e-6 || rem > 1.0 + 1e-6 ? ERR_FG : DIM_FG);
    }

    // =========================================================================
    // Context push/pull & session observer
    // =========================================================================

    private void onSystemEdited() {
        if (syncingCombos) return;
        String el = editorText(elementsCombo);
        if (el.isBlank()) {
            // Skip transient removeUpdate fired by JTextComponent.setText()
            updateButtonState();
            return;
        }
        pushSystemToContext();
    }

    private void pushSystemToContext() {
        String el  = editorText(elementsCombo);
        String str = editorText(structureCombo);
        String mod = editorText(modelCombo);
        if (!el.isBlank() && !str.isBlank() && !mod.isBlank()) {
            context.setSystem(el, str, mod);
        }
        updateButtonState();
    }

    private void syncCombosFromContext() {
        SystemId sys = context.getSystem();
        if (sys == null) return;
        syncingCombos = true;
        try {
            setEditorText(elementsCombo,  sys.elements());
            setEditorText(structureCombo, sys.structure());
            setEditorText(modelCombo,     sys.model());
        } finally {
            syncingCombos = false;
        }
        rebuildForm();
    }

    private SystemId currentSystemId() {
        String el = editorText(elementsCombo);
        if (el.isBlank()) {
            SystemId ctxSys = context.getSystem();
            if (ctxSys != null) el = ctxSys.elements();
            else {
                ModelSession s = context.getActiveSession();
                if (s != null) el = s.systemId.elements();
            }
        }
        try {
            SystemId sys = new SystemId(el, editorText(structureCombo), editorText(modelCombo));
            if (sys.elementList().isEmpty()) throw new IllegalArgumentException("Empty element list");
            return sys;
        } catch (IllegalArgumentException ex) {
            return new SystemId("Nb-Ti", "BCC_A2", "T");
        }
    }

    private void onSessionChanged(ModelSession session) {
        if (session != null) {
            sessionDot.setColor(DOT_READY);
            sessionLabel.setText("Ready: " + session.label());
        } else if (buildingSession) {
            sessionDot.setColor(DOT_BUSY);
            sessionLabel.setText("Building...");
        } else {
            sessionDot.setColor(DOT_NONE);
            sessionLabel.setText("No session");
        }
        repaint();
        updateButtonState();
    }

    // =========================================================================
    // Execution
    // =========================================================================

    private void startExecution() {
        String el  = editorText(elementsCombo);
        String str = editorText(structureCombo);
        String mod = editorText(modelCombo);
        if (el.isBlank() || str.isBlank() || mod.isBlank()) {
            logSink.accept("Error: Elements, Structure, and Model must be specified.");
            return;
        }

        Long seed = null;
        String seedText = seedField.getText().trim();
        if (!seedText.isEmpty()) {
            try {
                seed = Long.parseLong(seedText);
            } catch (NumberFormatException ex) {
                logSink.accept("Error: Seed must be an integer (got '" + seedText + "').");
                return;
            }
        }

        Range tRange;
        Map<String, Range> compRanges = new LinkedHashMap<>();
        List<String> elems = currentSystemId().elementList();

        if (runMode == RunMode.SINGLE) {
            double t = ((Number) tSingleSpinner.getValue()).doubleValue();
            tRange = Range.fixed(t);
            for (String sym : elems.subList(1, elems.size())) {
                double x = ((Number) fixedCompSpinners.get(sym).getValue()).doubleValue();
                compRanges.put(sym, Range.fixed(x));
            }
        } else if (runMode == RunMode.T_SCAN) {
            tRange = new Range(
                    ((Number) tStartSpinner.getValue()).doubleValue(),
                    ((Number) tEndSpinner.getValue()).doubleValue(),
                    ((Number) tStepSpinner.getValue()).doubleValue());
            for (String sym : elems.subList(1, elems.size())) {
                double x = ((Number) fixedCompSpinners.get(sym).getValue()).doubleValue();
                compRanges.put(sym, Range.fixed(x));
            }
        } else {
            double t = ((Number) tSingleSpinner.getValue()).doubleValue();
            tRange = Range.fixed(t);
            String scanEl = (String) scanElementCombo.getSelectedItem();
            for (String sym : elems.subList(1, elems.size())) {
                if (sym.equals(scanEl)) {
                    compRanges.put(sym, new Range(
                            ((Number) xStartSpinner.getValue()).doubleValue(),
                            ((Number) xEndSpinner.getValue()).doubleValue(),
                            ((Number) xStepSpinner.getValue()).doubleValue()));
                } else {
                    double x = ((Number) fixedCompSpinners.get(sym).getValue()).doubleValue();
                    compRanges.put(sym, Range.fixed(x));
                }
            }
        }

        ConditionsScan scan;
        try {
            scan = new ConditionsScan(tRange, compRanges);
        } catch (IllegalArgumentException ex) {
            logSink.accept("Error in scan conditions: " + ex.getMessage());
            return;
        }

        clearOutputSink.run();

        ModelSpecifications modelSpecs = new ModelSpecifications(el, str, mod, ModelSession.EngineConfig.MCS);
        JobSpecifications specs = new JobSpecifications(Property.ENTHALPY, Mode.ANALYSIS);
        specs.set(Parameter.CONDITIONS_SCAN, scan);
        specs.set(Parameter.MCS_L, ((Number) lSpinner.getValue()).intValue());
        specs.set(Parameter.MCS_NEQUIL, ((Number) equilSpinner.getValue()).intValue());
        specs.set(Parameter.MCS_NAVG, ((Number) avgSpinner.getValue()).intValue());
        if (seed != null) specs.set(Parameter.MCS_SEED, seed);
        specs.set(Parameter.MCS_REMC, remcCheck.isSelected() && runMode == RunMode.T_SCAN);

        buildingSession = true;
        sessionDot.setColor(DOT_BUSY);
        sessionLabel.setText("Running...");
        runButton.setEnabled(false);
        abortButton.setEnabled(true);
        progressBar.setValue(0);
        progressBar.setString("Running MCS...");
        if (statusSink != null) statusSink.accept("Running MCS (" + runMode + ")...");
        repaint();

        Consumer<ProgressEvent> forwardProgress = evt -> {
            if (chartSink != null) chartSink.accept(evt);
            if (evt instanceof ProgressEvent.ScanPoint sp) {
                int pct = sp.total > 0 ? (int) Math.round(100.0 * sp.index / sp.total) : 0;
                SwingUtilities.invokeLater(() -> {
                    progressBar.setValue(pct);
                    progressBar.setString("Point " + sp.index + " / " + sp.total);
                });
            } else if (evt instanceof ProgressEvent.McSweep ms && runMode == RunMode.SINGLE && ms.totalSteps > 0) {
                if (ms.step % Math.max(1, ms.totalSteps / 40) == 0 || ms.step == ms.totalSteps) {
                    int pct = (int) Math.round(100.0 * ms.step / ms.totalSteps);
                    SwingUtilities.invokeLater(() -> {
                        progressBar.setValue(pct);
                        progressBar.setString((ms.equilibration ? "Equil " : "Avg ") + pct + "%");
                    });
                }
            }
        };

        activeWorker = new SwingWorker<Object, String>() {
            @Override
            protected Object doInBackground() throws Exception {
                return service.execute(modelSpecs, specs, this::publish, forwardProgress);
            }

            @Override
            protected void process(List<String> chunks) {
                chunks.forEach(logSink::accept);
            }

            @Override
            protected void done() {
                buildingSession = false;
                activeWorker = null;
                try {
                    Object result = get();
                    ModelSession built = service.getLastCachedSession();
                    if (built != null) context.setActiveSession(built);
                    if (result != null) resultSink.accept(result);
                    progressBar.setValue(100);
                    progressBar.setString("Complete");
                    if (statusSink != null) statusSink.accept("MCS calculation complete.");
                } catch (java.util.concurrent.CancellationException ce) {
                    sessionDot.setColor(DOT_NONE);
                    sessionLabel.setText("Aborted");
                    progressBar.setString("Aborted");
                    if (statusSink != null) statusSink.accept("Calculation aborted.");
                    logSink.accept("Calculation aborted by user.");
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    sessionDot.setColor(DOT_NONE);
                    sessionLabel.setText("Build/run failed");
                    progressBar.setString("Failed");
                    repaint();
                    if (statusSink != null) statusSink.accept("Error: " + cause.getMessage());
                    logSink.accept("Error: " + cause.getMessage());
                } finally {
                    updateButtonState();
                    abortButton.setEnabled(false);
                }
            }
        };
        activeWorker.execute();
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private void updateButtonState() {
        String el  = editorText(elementsCombo);
        String str = editorText(structureCombo);
        String mod = editorText(modelCombo);
        boolean systemValid = !el.isBlank() && !str.isBlank() && !mod.isBlank();
        runButton.setEnabled(systemValid && !buildingSession && activeWorker == null);
    }

    private static JPanel miniField(String label, JSpinner spinner) {
        JPanel pnl = new JPanel(new BorderLayout(0, 1));
        pnl.setOpaque(false);
        JLabel l = new JLabel(label, SwingConstants.CENTER);
        l.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        l.setForeground(DIM_FG);
        pnl.add(l, BorderLayout.NORTH);
        spinner.setMinimumSize(new Dimension(30, 22));
        spinner.setPreferredSize(new Dimension(1, 22));
        pnl.add(spinner, BorderLayout.CENTER);
        return pnl;
    }

    private static JPanel labeledRow(String label, JComponent field) {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        JLabel l = fieldLabel(label);
        row.add(l, BorderLayout.WEST);
        row.add(field, BorderLayout.CENTER);
        return row;
    }

    private static JLabel fieldLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        label.setForeground(LABEL_FG);
        return label;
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

    private static final class DotIcon implements Icon {
        private Color color;
        DotIcon(Color c) { this.color = c; }
        void setColor(Color c) { this.color = c; }
        @Override public int getIconWidth()  { return 12; }
        @Override public int getIconHeight() { return 12; }
        @Override public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(color);
            g2.fillOval(x + 1, y + 1, 10, 10);
            g2.dispose();
        }
    }
}
