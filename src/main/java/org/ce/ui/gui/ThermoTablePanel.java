package org.ce.ui.gui;

import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.CvCfBasis;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * Tabbed / split table view for completed MCS results:
 * <ul>
 *   <li>Left: all scan points ({@code T}, {@code x}, {@code H}, {@code σH}, {@code G}, {@code S}, {@code Cp})</li>
 *   <li>Right: CVCF correlation functions ({@code <CF> ± σ_CF}) for the selected point</li>
 *   <li>CSV export button</li>
 * </ul>
 */
public class ThermoTablePanel extends JPanel {

    private static final Color BG       = new Color(0x1E1E1E);
    private static final Color CARD_BG  = new Color(0x252526);
    private static final Color BORDER   = new Color(0x3C3C3C);
    private static final Color LABEL_FG = new Color(0xBBBBBB);
    private static final Color DIM_FG   = new Color(0x858585);

    private final DefaultTableModel scanModel = new DefaultTableModel(
            new Object[] { "T (K)", "x", "H (J/mol)", "\u03C3H", "G (J/mol)", "S (J/mol\u00B7K)", "Cp (J/mol\u00B7K)" }, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable scanTable = new JTable(scanModel);

    private final DefaultTableModel cfModel = new DefaultTableModel(
            new Object[] { "CF", "\u27E8CF\u27E9", "\u03C3_CF" }, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable cfTable = new JTable(cfModel);

    private final JButton exportCsvBtn = new JButton("Export CSV");
    private final JLabel cfHeaderLabel = new JLabel("CVCF CORRELATION FUNCTIONS");

    private List<ThermodynamicResult> rows = List.of();
    private List<String> cfNames = List.of();
    private IntConsumer rowSelectCallback;

    public ThermoTablePanel() {
        setBackground(BG);
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        configureTable(scanTable);
        configureTable(cfTable);
        scanTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        scanTable.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                int idx = scanTable.getSelectedRow();
                if (idx >= 0 && idx < rows.size()) {
                    showCfsForPoint(rows.get(idx));
                    if (rowSelectCallback != null) rowSelectCallback.accept(idx);
                }
            }
        });

        // Top bar
        JPanel topBar = new JPanel(new BorderLayout());
        topBar.setOpaque(false);
        JLabel hint = new JLabel("Select any scan point row to inspect its CFs, SRO/LRO, and supercell");
        hint.setForeground(DIM_FG);
        hint.setFont(hint.getFont().deriveFont(11f));
        exportCsvBtn.setEnabled(false);
        exportCsvBtn.addActionListener(e -> exportCsv());
        topBar.add(hint, BorderLayout.WEST);
        topBar.add(exportCsvBtn, BorderLayout.EAST);
        add(topBar, BorderLayout.NORTH);

        // Left: scan table
        JPanel scanCard = makeCard("THERMODYNAMIC PROPERTIES", new JScrollPane(scanTable));

        // Right: CF table
        JPanel cfCard = new JPanel(new BorderLayout(0, 6));
        cfCard.setBackground(CARD_BG);
        cfCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        cfHeaderLabel.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        cfHeaderLabel.setForeground(LABEL_FG);
        cfCard.add(cfHeaderLabel, BorderLayout.NORTH);
        cfCard.add(new JScrollPane(cfTable), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scanCard, cfCard);
        split.setResizeWeight(0.64);
        split.setDividerSize(5);
        split.setBorder(null);
        split.setBackground(BG);
        add(split, BorderLayout.CENTER);
    }

    public void setOnRowSelected(IntConsumer callback) {
        this.rowSelectCallback = callback;
    }

    public void showResults(List<ThermodynamicResult> results, CvCfBasis basis) {
        this.rows = results != null ? results : List.of();
        this.cfNames = (basis != null && basis.cfNames != null) ? basis.cfNames : List.of();
        scanModel.setRowCount(0);
        cfModel.setRowCount(0);
        exportCsvBtn.setEnabled(!this.rows.isEmpty());

        for (ThermodynamicResult r : this.rows) {
            scanModel.addRow(new Object[] {
                    String.format("%.1f", r.temperature),
                    formatComp(r.composition),
                    fmt(r.enthalpy, 4),
                    fmt(r.stdEnthalpy, 4),
                    fmt(r.gibbsEnergy, 4),
                    fmt(r.entropy, 5),
                    fmt(r.heatCapacity, 5)
            });
        }
        if (!this.rows.isEmpty()) {
            int sel = this.rows.size() - 1;
            scanTable.setRowSelectionInterval(sel, sel);
            showCfsForPoint(this.rows.get(sel));
        } else {
            cfHeaderLabel.setText("CVCF CORRELATION FUNCTIONS");
        }
    }

    private void showCfsForPoint(ThermodynamicResult r) {
        cfModel.setRowCount(0);
        if (r == null || r.avgCFs == null) {
            cfHeaderLabel.setText("CVCF CORRELATION FUNCTIONS");
            return;
        }
        cfHeaderLabel.setText(String.format("CORRELATION FUNCTIONS  (T=%.1f K)", r.temperature));
        for (int i = 0; i < r.avgCFs.length; i++) {
            String name = i < cfNames.size() ? cfNames.get(i) : ("CF[" + i + "]");
            String std = (r.stdCFs != null && i < r.stdCFs.length && Double.isFinite(r.stdCFs[i]))
                    ? String.format("%.6f", r.stdCFs[i])
                    : "\u2014";
            cfModel.addRow(new Object[] { name, String.format("%+.6f", r.avgCFs[i]), std });
        }
    }

    private void exportCsv() {
        if (rows.isEmpty()) return;
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("expmcs_results.csv"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("T_K,composition,H_J_mol,sigmaH_J_mol,G_J_mol,S_J_molK,Cp_J_molK");
            int ncf = rows.get(0).avgCFs != null ? rows.get(0).avgCFs.length : 0;
            for (int i = 0; i < ncf; i++) {
                String name = i < cfNames.size() ? cfNames.get(i) : ("CF_" + i);
                sb.append(',').append(name);
            }
            sb.append('\n');
            for (ThermodynamicResult r : rows) {
                sb.append(r.temperature).append(',')
                  .append('"').append(formatComp(r.composition)).append('"').append(',')
                  .append(r.enthalpy).append(',')
                  .append(r.stdEnthalpy).append(',')
                  .append(r.gibbsEnergy).append(',')
                  .append(r.entropy).append(',')
                  .append(r.heatCapacity);
                for (int i = 0; i < ncf; i++) {
                    double v = (r.avgCFs != null && i < r.avgCFs.length) ? r.avgCFs[i] : Double.NaN;
                    sb.append(',').append(v);
                }
                sb.append('\n');
            }
            Files.writeString(fc.getSelectedFile().toPath(), sb.toString(), StandardCharsets.UTF_8);
            JOptionPane.showMessageDialog(this,
                    "Exported " + rows.size() + " rows to " + fc.getSelectedFile().getName(),
                    "CSV Exported", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Export failed: " + ex.getMessage(),
                    "Export Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static String formatComp(double[] x) {
        if (x == null || x.length == 0) return "";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < x.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(String.format("%.4f", x[i]));
        }
        return sb.append(']').toString();
    }

    private static String fmt(double v, int dec) {
        return Double.isFinite(v) ? String.format("%." + dec + "f", v) : "\u2014";
    }

    private static JPanel makeCard(String title, JComponent content) {
        JPanel card = new JPanel(new BorderLayout(0, 6));
        card.setBackground(CARD_BG);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        JLabel hdr = new JLabel(title);
        hdr.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        hdr.setForeground(LABEL_FG);
        card.add(hdr, BorderLayout.NORTH);
        card.add(content, BorderLayout.CENTER);
        return card;
    }

    private static void configureTable(JTable table) {
        table.setFillsViewportHeight(true);
        table.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        table.setBackground(CARD_BG);
        table.setForeground(new Color(0xD4D4D4));
        table.setGridColor(BORDER);
        table.setSelectionBackground(new Color(0x094771));
        table.setSelectionForeground(Color.WHITE);
        table.getTableHeader().setBackground(new Color(0x2D2D2D));
        table.getTableHeader().setForeground(LABEL_FG);
    }
}
