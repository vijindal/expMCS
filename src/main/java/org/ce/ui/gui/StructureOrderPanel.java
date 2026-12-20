package org.ce.ui.gui;

import org.ce.model.ThermodynamicResult;
import org.ce.model.ThermodynamicResult.PairSro;
import org.ce.model.ThermodynamicResult.TetrahedronSro;
import org.ce.model.mcs.ClusterAnalyzer.ClusterDistribution;

import javax.swing.*;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.List;
import java.util.Map;

/**
 * Displays structural and order observables attached to a {@link ThermodynamicResult}:
 * <ul>
 *   <li>Cowley-Warren Pair SRO ({@code 1NN} and {@code 2NN})</li>
 *   <li>Quaternary Tetrahedron SRO (when present)</li>
 *   <li>BCC B2 Bragg-Williams LRO ({@code eta_c})</li>
 *   <li>1NN connected-component solute cluster size distribution</li>
 * </ul>
 */
public class StructureOrderPanel extends JPanel {

    private static final Color BG       = new Color(0x1E1E1E);
    private static final Color CARD_BG  = new Color(0x252526);
    private static final Color BORDER   = new Color(0x3C3C3C);
    private static final Color LABEL_FG = new Color(0xBBBBBB);
    private static final Color DIM_FG   = new Color(0x858585);
    private static final Color POS_CLR  = new Color(0xCE9178); // clustering (alpha > 0)
    private static final Color NEG_CLR  = new Color(0x4EC9B0); // ordering (alpha < 0)

    private final DefaultTableModel sroModel = new DefaultTableModel(
            new Object[] { "Shell", "Pair", "P(i-j)", "x_i * x_j", "alpha" }, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable sroTable = new JTable(sroModel);

    private final DefaultTableModel tetModel = new DefaultTableModel(
            new Object[] { "CF", "P", "Reference", "alpha" }, 0) {
        @Override public boolean isCellEditable(int row, int column) { return false; }
    };
    private final JTable tetTable = new JTable(tetModel);

    private final JPanel b2BarsPanel = new JPanel();
    private final JComboBox<String> clusterSpeciesCombo = new JComboBox<>();
    private final JLabel clusterSummaryLabel = new JLabel("No cluster data");
    private final ClusterHistogramCanvas clusterCanvas = new ClusterHistogramCanvas();

    private ThermodynamicResult currentResult = null;
    private List<String> currentElements = List.of();

    public StructureOrderPanel() {
        setBackground(BG);
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        configureTable(sroTable);
        sroTable.getColumnModel().getColumn(4).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                    boolean isSelected, boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                setHorizontalAlignment(SwingConstants.RIGHT);
                if (!isSelected && value != null) {
                    String s = value.toString().trim();
                    if (s.startsWith("+")) c.setForeground(POS_CLR);
                    else if (s.startsWith("-")) c.setForeground(NEG_CLR);
                    else c.setForeground(LABEL_FG);
                }
                return c;
            }
        });
        configureTable(tetTable);

        // Top half: Pair SRO (left) | B2 LRO + Tetrahedron SRO (right)
        JPanel pairCard = makeCard("COWLEY-WARREN PAIR SRO", new JScrollPane(sroTable));

        JPanel rightTop = new JPanel(new BorderLayout(0, 8));
        rightTop.setOpaque(false);
        b2BarsPanel.setLayout(new BoxLayout(b2BarsPanel, BoxLayout.Y_AXIS));
        b2BarsPanel.setOpaque(false);
        JScrollPane b2Scroll = new JScrollPane(b2BarsPanel);
        b2Scroll.setBorder(null);
        b2Scroll.setOpaque(false);
        b2Scroll.getViewport().setOpaque(false);
        rightTop.add(makeCard("BCC B2 BRAGG-WILLIAMS LRO", b2Scroll), BorderLayout.CENTER);
        JPanel tetCard = makeCard("TETRAHEDRON SRO (EQ. 41)", new JScrollPane(tetTable));
        tetCard.setPreferredSize(new Dimension(0, 120));
        rightTop.add(tetCard, BorderLayout.SOUTH);

        JPanel topGrid = new JPanel(new GridLayout(1, 2, 8, 0));
        topGrid.setOpaque(false);
        topGrid.add(pairCard);
        topGrid.add(rightTop);

        // Bottom half: 1NN Cluster Distribution
        JPanel clusterHdrRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        clusterHdrRight.setOpaque(false);
        clusterSummaryLabel.setForeground(DIM_FG);
        clusterSummaryLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        clusterHdrRight.add(clusterSummaryLabel);
        clusterHdrRight.add(clusterSpeciesCombo);

        clusterSpeciesCombo.addActionListener(e -> refreshClusterChart());

        JPanel clusterCard = new JPanel(new BorderLayout(0, 6));
        clusterCard.setBackground(CARD_BG);
        clusterCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
        JPanel cTitleBar = new JPanel(new BorderLayout());
        cTitleBar.setOpaque(false);
        JLabel cTitle = new JLabel("1NN SOLUTE CLUSTER SIZE DISTRIBUTION");
        cTitle.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        cTitle.setForeground(LABEL_FG);
        cTitleBar.add(cTitle, BorderLayout.WEST);
        cTitleBar.add(clusterHdrRight, BorderLayout.EAST);
        clusterCard.add(cTitleBar, BorderLayout.NORTH);
        clusterCard.add(clusterCanvas, BorderLayout.CENTER);
        clusterCard.setPreferredSize(new Dimension(0, 180));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, topGrid, clusterCard);
        split.setResizeWeight(0.58);
        split.setDividerSize(5);
        split.setBorder(null);
        split.setBackground(BG);
        add(split, BorderLayout.CENTER);
    }

    public void showResult(ThermodynamicResult result, List<String> elements) {
        this.currentResult = result;
        this.currentElements = elements != null ? elements : List.of();
        sroModel.setRowCount(0);
        tetModel.setRowCount(0);
        b2BarsPanel.removeAll();
        clusterSpeciesCombo.removeAllItems();

        if (result == null) {
            clusterSummaryLabel.setText("No calculation result");
            clusterCanvas.setDistribution(null);
            b2BarsPanel.revalidate();
            b2BarsPanel.repaint();
            return;
        }

        // 1. Pair SRO
        if (result.sro != null) {
            for (var entry : result.sro.entrySet()) {
                String shell = entry.getKey();
                for (PairSro p : entry.getValue()) {
                    String pairName = elemName(p.i) + "-" + elemName(p.j);
                    sroModel.addRow(new Object[] {
                            shell,
                            pairName,
                            String.format("%.5f", p.probability),
                            String.format("%.5f", p.reference),
                            String.format("%+.5f", p.alpha)
                    });
                }
            }
        }

        // 2. Tetrahedron SRO
        if (result.tetrahedronSro != null) {
            for (TetrahedronSro t : result.tetrahedronSro.values()) {
                tetModel.addRow(new Object[] {
                        t.cfName,
                        String.format("%.5f", t.probability),
                        String.format("%.5f", t.reference),
                        String.format("%+.5f", t.alpha)
                });
            }
        }

        // 3. B2 LRO
        if (result.b2Lro != null && result.b2Lro.length > 0) {
            for (int c = 0; c < result.b2Lro.length; c++) {
                double eta = result.b2Lro[c];
                JPanel row = new JPanel(new BorderLayout(8, 2));
                row.setOpaque(false);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
                JLabel lbl = new JLabel(String.format("eta(%s) = %.4f", elemName(c), eta));
                lbl.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
                lbl.setForeground(LABEL_FG);
                lbl.setPreferredSize(new Dimension(130, 18));
                JProgressBar bar = new JProgressBar(0, 1000);
                bar.setValue((int) Math.min(1000, Math.round(eta * 1000)));
                bar.setForeground(new Color(0x569CD6));
                bar.setBackground(BG);
                row.add(lbl, BorderLayout.WEST);
                row.add(bar, BorderLayout.CENTER);
                b2BarsPanel.add(row);
                b2BarsPanel.add(Box.createVerticalStrut(4));
            }
        } else {
            JLabel none = new JLabel("B2 LRO not available for this result.");
            none.setForeground(DIM_FG);
            none.setFont(none.getFont().deriveFont(11f));
            b2BarsPanel.add(none);
        }
        b2BarsPanel.revalidate();
        b2BarsPanel.repaint();

        // 4. Cluster distributions
        if (result.clusterDistributions != null && !result.clusterDistributions.isEmpty()) {
            for (Integer sp : result.clusterDistributions.keySet()) {
                clusterSpeciesCombo.addItem(elemName(sp) + " (" + sp + ")");
            }
            if (clusterSpeciesCombo.getItemCount() > 1) {
                clusterSpeciesCombo.setSelectedIndex(1); // default to first solute
            }
        }
        refreshClusterChart();
    }

    private void refreshClusterChart() {
        if (currentResult == null || currentResult.clusterDistributions == null
                || currentResult.clusterDistributions.isEmpty()) {
            clusterSummaryLabel.setText("No cluster distribution data");
            clusterCanvas.setDistribution(null);
            return;
        }
        int idx = clusterSpeciesCombo.getSelectedIndex();
        if (idx < 0) return;
        Integer key = currentResult.clusterDistributions.keySet().stream().skip(idx).findFirst().orElse(null);
        ClusterDistribution dist = key != null ? currentResult.clusterDistributions.get(key) : null;
        if (dist == null) {
            clusterSummaryLabel.setText("No cluster distribution data");
            clusterCanvas.setDistribution(null);
            return;
        }
        clusterSummaryLabel.setText(String.format("%s: %d atoms · %d clusters · max size = %d",
                elemName(key), dist.totalSoluteAtoms(), dist.clusterCount(), dist.largestClusterSize()));
        clusterCanvas.setDistribution(dist);
    }

    private String elemName(int idx) {
        return (currentElements != null && idx >= 0 && idx < currentElements.size())
                ? currentElements.get(idx)
                : ("S" + idx);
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

    private static final class ClusterHistogramCanvas extends JPanel {
        private ClusterDistribution dist;

        ClusterHistogramCanvas() {
            setBackground(BG);
        }

        void setDistribution(ClusterDistribution dist) {
            this.dist = dist;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth(), h = getHeight();
            if (dist == null || dist.sizeCounts().isEmpty()) {
                g.setColor(DIM_FG);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                String msg = "Run MCS to compute 1NN solute cluster distribution";
                FontMetrics fm = g.getFontMetrics();
                g.drawString(msg, (w - fm.stringWidth(msg)) / 2, h / 2);
                return;
            }

            List<Map.Entry<Integer, Integer>> entries = dist.sizeCounts().entrySet().stream().toList();
            int maxCount = entries.stream().mapToInt(Map.Entry::getValue).max().orElse(1);
            int ml = 36, mr = 14, mt = 14, mb = 24;
            int pw = Math.max(20, w - ml - mr), ph = Math.max(20, h - mt - mb);
            int n = entries.size();
            double bw = (double) pw / n;

            g.setColor(BORDER);
            g.drawRect(ml, mt, pw, ph);

            for (int i = 0; i < n; i++) {
                var e = entries.get(i);
                int bh = Math.max(2, (int) Math.round(((double) e.getValue() / maxCount) * ph));
                int x = ml + (int) Math.round(i * bw + bw * 0.15);
                int barW = Math.max(4, (int) Math.round(bw * 0.7));
                int y = mt + ph - bh;
                g.setColor(new Color(0x4EC9B0));
                g.fillRect(x, y, barW, bh);

                g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 10));
                FontMetrics fm = g.getFontMetrics();
                String cnt = String.valueOf(e.getValue());
                g.setColor(LABEL_FG);
                g.drawString(cnt, x + (barW - fm.stringWidth(cnt)) / 2, Math.max(mt + 10, y - 3));
                String sz = "n=" + e.getKey();
                g.setColor(DIM_FG);
                if (barW >= fm.stringWidth(sz) || i % Math.max(1, n / 12) == 0) {
                    g.drawString(sz, x + (barW - fm.stringWidth(sz)) / 2, mt + ph + 14);
                }
            }
        }
    }
}
