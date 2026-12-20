package org.ce.ui.gui;

import org.ce.calculation.QuantityDescriptor;
import org.ce.model.ProgressEvent;
import org.ce.model.ThermodynamicResult;
import org.ce.model.cluster.CvCfBasis;
import org.ce.model.mcs.MCSGeometry;
import org.ce.model.storage.Workspace.SystemId;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Main right-hand output workspace:
 * <ul>
 *   <li><b>Top — RESULTS</b>: 4-tab MCS workspace (Charts, Thermo &amp; CFs, Structure &amp; Order,
 *       Supercell View), plus specialized cards for CEC Editor, Ternary Plot, and Quaternary Square Plots.</li>
 *   <li><b>Bottom — OUTPUT</b>: dark console log with Clear button.</li>
 * </ul>
 */
public class OutputPanel extends JPanel {

    private static final Color BG         = new Color(0x1E1E1E);
    private static final Color HDR_BG     = new Color(0x2D2D2D);
    private static final Color HDR_FG     = new Color(0xBBBBBB);
    private static final Color BORDER_CLR = new Color(0x2D2D2D);
    private static final Color LOG_FG     = new Color(0xCCCCCC);

    private static final String CARD_WORKBENCH = "workbench";
    private static final String CARD_TERNARY   = "ternary";
    private static final String CARD_SQUARE    = "square";

    private final ResultChartPanel    chartPanel;
    private final ThermoTablePanel    thermoTablePanel;
    private final StructureOrderPanel structureOrderPanel;
    private final SupercellViewerPanel supercellViewerPanel;

    private final JLabel ternaryPlotLabel = new JLabel("", SwingConstants.CENTER);
    private final JLabel squarePlotLabelA = new JLabel("", SwingConstants.CENTER);
    private final JLabel squarePlotLabelB = new JLabel("", SwingConstants.CENTER);

    private final JTabbedPane resultsTabs = new JTabbedPane();
    private final JPanel resultsBody;
    private final CardLayout resultsBodyLayout = new CardLayout();
    private final JTextArea logArea = new JTextArea();

    private List<ThermodynamicResult> lastRows = List.of();
    private MCSGeometry lastGeometry = null;
    private List<String> lastElements = List.of();

    public OutputPanel(WorkbenchContext context, QuantityDescriptor.SelectionModel selectionModel) {
        setLayout(new BorderLayout());
        setBackground(BG);

        chartPanel = new ResultChartPanel(context, selectionModel);
        thermoTablePanel = new ThermoTablePanel();
        structureOrderPanel = new StructureOrderPanel();
        supercellViewerPanel = new SupercellViewerPanel();

        thermoTablePanel.setOnRowSelected(idx -> {
            if (idx >= 0 && idx < lastRows.size()) {
                ThermodynamicResult pt = lastRows.get(idx);
                chartPanel.setHighlightedResult(pt);
                structureOrderPanel.showResult(pt, lastElements);
                supercellViewerPanel.showSnapshot(lastGeometry, pt.finalConfig, lastElements);
            }
        });

        resultsTabs.setBackground(BG);
        resultsTabs.setForeground(HDR_FG);
        resultsTabs.addTab("Charts (Live / Scan)", chartPanel);
        resultsTabs.addTab("Thermo & CFs", thermoTablePanel);
        resultsTabs.addTab("Structure & Order", structureOrderPanel);
        resultsTabs.addTab("Supercell View", supercellViewerPanel);

        resultsBody = new JPanel(resultsBodyLayout);
        resultsBody.setBackground(BG);
        resultsBody.add(resultsTabs, CARD_WORKBENCH);

        ternaryPlotLabel.setOpaque(true);
        ternaryPlotLabel.setBackground(BG);
        JScrollPane ternaryScroll = new JScrollPane(ternaryPlotLabel);
        ternaryScroll.setBorder(null);
        ternaryScroll.getViewport().setBackground(BG);
        resultsBody.add(ternaryScroll, CARD_TERNARY);

        squarePlotLabelA.setOpaque(true);
        squarePlotLabelA.setBackground(BG);
        squarePlotLabelB.setOpaque(true);
        squarePlotLabelB.setBackground(BG);
        JPanel squarePair = new JPanel(new GridLayout(1, 2, 4, 0));
        squarePair.setOpaque(true);
        squarePair.setBackground(BG);
        squarePair.add(squarePlotLabelA);
        squarePair.add(squarePlotLabelB);
        JScrollPane squareScroll = new JScrollPane(squarePair);
        squareScroll.setBorder(null);
        squareScroll.getViewport().setBackground(BG);
        resultsBody.add(squareScroll, CARD_SQUARE);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                buildResultsSection(),
                buildLogSection());
        split.setResizeWeight(0.76);
        split.setDividerSize(6);
        split.setContinuousLayout(true);
        split.setBorder(null);
        split.setBackground(BG);
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean initialized = false;
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                if (!initialized && split.getHeight() > 0) {
                    initialized = true;
                    split.setDividerLocation(0.76);
                    split.removeComponentListener(this);
                }
            }
        });

        add(split, BorderLayout.CENTER);
    }

    private JPanel buildResultsSection() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(BG);
        panel.add(makeSectionHeader("RESULTS", null), BorderLayout.NORTH);
        panel.add(resultsBody, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildLogSection() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBackground(BG);

        JButton clearBtn = new JButton("Clear");
        clearBtn.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
        clearBtn.setFocusPainted(false);
        clearBtn.addActionListener(e -> clearLog());
        panel.add(makeSectionHeader("OUTPUT", clearBtn), BorderLayout.NORTH);

        logArea.setEditable(false);
        logArea.setBackground(BG);
        logArea.setForeground(LOG_FG);
        logArea.setCaretColor(LOG_FG);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        logArea.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        logArea.setText("Ready — configure MCS parameters on the left and click Run Simulation.\n");

        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(null);
        scroll.setBackground(BG);
        scroll.getViewport().setBackground(BG);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private JPanel makeSectionHeader(String title, JComponent rightAction) {
        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setBackground(HDR_BG);
        hdr.setPreferredSize(new Dimension(0, 28));
        hdr.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER_CLR),
                BorderFactory.createEmptyBorder(0, 12, 0, 8)));
        JLabel lbl = new JLabel(title);
        lbl.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        lbl.setForeground(HDR_FG);
        hdr.add(lbl, BorderLayout.WEST);
        if (rightAction != null) hdr.add(rightAction, BorderLayout.EAST);
        return hdr;
    }

    // =========================================================================
    // Public API
    // =========================================================================

    public void appendLog(String text) {
        String line = text.endsWith("\n") ? text : text + "\n";
        SwingUtilities.invokeLater(() -> {
            logArea.append(line);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    public void clearLog() {
        SwingUtilities.invokeLater(() -> logArea.setText(""));
    }

    public void onChartEvent(ProgressEvent event) {
        SwingUtilities.invokeLater(() -> {
            resultsBodyLayout.show(resultsBody, CARD_WORKBENCH);
            if (event instanceof ProgressEvent.McSweep ms) {
                if (!ms.equilibration && ms.cfs != null && ms.cfs.length > 0 && Double.isFinite(ms.energyPerSite)) {
                    StringBuilder sb = new StringBuilder();
                    sb.append(String.format("  sweep %4d  E/site = %.4f  acc = %.3f",
                            ms.step, ms.energyPerSite, ms.acceptanceRate));
                    sb.append("  CFs: [");
                    for (int i = 0; i < ms.cfs.length; i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(String.format("%.4f", ms.cfs[i]));
                    }
                    sb.append("]");
                    logArea.append(sb + "\n");
                    logArea.setCaretPosition(logArea.getDocument().getLength());
                }
            }
            chartPanel.onEvent(event);
        });
    }

    public void showResult(ThermodynamicResult result, MCSGeometry geo, List<String> elements) {
        showResultsInternal(result != null ? List.of(result) : List.of(), "SINGLE", geo, elements);
    }

    public void showResult(ThermodynamicResult result) {
        showResult(result, null, List.of());
    }

    public void showLineScanResult(List<ThermodynamicResult> results, String scanType,
                                   MCSGeometry geo, List<String> elements) {
        showResultsInternal(results, scanType, geo, elements);
    }

    public void showLineScanResult(List<ThermodynamicResult> results, String scanType) {
        showLineScanResult(results, scanType, null, List.of());
    }

    private void showResultsInternal(List<ThermodynamicResult> results, String scanType,
                                     MCSGeometry geo, List<String> elements) {
        SwingUtilities.invokeLater(() -> {
            this.lastRows = results != null ? results : List.of();
            this.lastGeometry = geo;
            this.lastElements = elements != null ? elements : List.of();

            resultsBodyLayout.show(resultsBody, CARD_WORKBENCH);

            if (lastRows.size() == 1 && "SINGLE".equals(scanType)) {
                chartPanel.showResult(lastRows.get(0));
            } else {
                chartPanel.showLineScanResult(lastRows, scanType);
            }

            CvCfBasis basis = geo != null ? geo.getBasis() : null;
            thermoTablePanel.showResults(lastRows, basis);

            ThermodynamicResult focus = lastRows.isEmpty() ? null : lastRows.get(lastRows.size() - 1);
            structureOrderPanel.showResult(focus, this.lastElements);
            supercellViewerPanel.showSnapshot(geo, focus != null ? focus.finalConfig : null, this.lastElements);
        });
    }

    public void showMapResult(List<List<ThermodynamicResult>> grid) {
        SwingUtilities.invokeLater(() -> {
            resultsBodyLayout.show(resultsBody, CARD_WORKBENCH);
            chartPanel.showMapResult(grid);
        });
    }

    public void showTernaryPlot(BufferedImage image) {
        SwingUtilities.invokeLater(() -> {
            ternaryPlotLabel.setIcon(new ImageIcon(image));
            ternaryPlotLabel.setText(null);
            resultsBodyLayout.show(resultsBody, CARD_TERNARY);
        });
    }

    public void showTernaryError(String message) {
        SwingUtilities.invokeLater(() -> {
            ternaryPlotLabel.setIcon(null);
            ternaryPlotLabel.setText("<html><span style='color:#F44747'>" + message + "</span></html>");
            resultsBodyLayout.show(resultsBody, CARD_TERNARY);
        });
    }

    public void showSquarePlot(BufferedImage imageAbcd, BufferedImage imageAbdc) {
        SwingUtilities.invokeLater(() -> {
            squarePlotLabelA.setIcon(new ImageIcon(imageAbcd));
            squarePlotLabelA.setText(null);
            squarePlotLabelB.setIcon(new ImageIcon(imageAbdc));
            squarePlotLabelB.setText(null);
            resultsBodyLayout.show(resultsBody, CARD_SQUARE);
        });
    }

    public void showSquareError(String message) {
        SwingUtilities.invokeLater(() -> {
            squarePlotLabelA.setIcon(null);
            squarePlotLabelA.setText("<html><span style='color:#F44747'>" + message + "</span></html>");
            squarePlotLabelB.setIcon(null);
            squarePlotLabelB.setText(null);
            resultsBodyLayout.show(resultsBody, CARD_SQUARE);
        });
    }

    public void clearResult() {
        SwingUtilities.invokeLater(() -> {
            lastRows = List.of();
            chartPanel.clear();
            thermoTablePanel.showResults(List.of(), null);
            structureOrderPanel.showResult(null, List.of());
            supercellViewerPanel.showSnapshot(null, null, List.of());
            resultsBodyLayout.show(resultsBody, CARD_WORKBENCH);
            resultsTabs.setSelectedIndex(0);
        });
    }

    // =========================================================================
    // Inner class: ResultChartPanel (Pure MCS / REMC / TI / Scan Charts)
    // =========================================================================

    private static class ResultChartPanel extends JPanel {

        private static final Color PLOT_BG   = new Color(0x252526);
        private static final Color GRID_CLR  = new Color(0x2D2D2D);
        private static final Color AXIS_FG   = new Color(0x858585);
        private static final Color EQUIL_CLR = new Color(0x569CD6);
        private static final Color AVG_CLR   = new Color(0x4EC9B0);
        private static final Color ACC_CLR   = new Color(0xDCDCAA);
        private static final Color BORDER    = new Color(0x3C3C3C);
        private static final Color STRIP_BG  = new Color(0x252526);
        private static final Color LABEL_DIM = new Color(0x858585);
        private static final Color VALUE_FG  = new Color(0xD4D4D4);

        private static final Color LS_G_CLR  = new Color(0x569CD6);
        private static final Color LS_H_CLR  = new Color(0x4EC9B0);
        private static final Color LS_S_CLR  = new Color(0x9CDCFE);
        private static final Color LS_CP_CLR = new Color(0xCE9178);
        private static final Color LS_SD_CLR = new Color(0xDCDCAA);

        private static final int ML = 64, MB = 34, MT = 24, MR = 58;
        private static final int STRIP_H = 54;

        private enum Mode { IDLE, MCS, REMC, LINESCAN, MAP }

        private Mode mode = Mode.IDLE;

        private final List<double[]> equilData = new ArrayList<>();
        private final List<double[]> avgData   = new ArrayList<>();
        private final List<double[]> accData   = new ArrayList<>();

        private final List<ThermodynamicResult> lsResults = new ArrayList<>();
        private String lsScanType = "T";
        private List<List<ThermodynamicResult>> mapGrid = new ArrayList<>();

        private ThermodynamicResult lastResult = null;
        private String systemText = "no system selected";
        private Point hoverPos = null;

        private final QuantityDescriptor.SelectionModel selectionModel;

        ResultChartPanel(WorkbenchContext context, QuantityDescriptor.SelectionModel selectionModel) {
            this.selectionModel = selectionModel;
            setBackground(BG);
            context.addChangeListener(() -> {
                if (context.hasSystem()) {
                    SystemId s = context.getSystem();
                    systemText = s.elements() + "  /  " + s.structure() + "  /  " + s.model();
                } else {
                    systemText = "no system selected";
                }
                repaint();
            });
            selectionModel.addChangeListener(this::repaint);

            MouseAdapter hover = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) { hoverPos = e.getPoint(); repaint(); }
                @Override public void mouseExited(MouseEvent e) { hoverPos = null; repaint(); }
            };
            addMouseMotionListener(hover);
            addMouseListener(hover);
        }

        void clear() {
            mode = Mode.IDLE;
            equilData.clear();
            avgData.clear();
            accData.clear();
            lsResults.clear();
            mapGrid = new ArrayList<>();
            lastResult = null;
            repaint();
        }

        void onEvent(ProgressEvent evt) {
            if (evt instanceof ProgressEvent.EngineStart es) {
                equilData.clear();
                avgData.clear();
                accData.clear();
                mode = "REMC".equals(es.engineType) ? Mode.REMC : Mode.MCS;
            } else if (evt instanceof ProgressEvent.McSweep ms) {
                if (Double.isFinite(ms.energyPerSite)) {
                    if (ms.equilibration) equilData.add(new double[] { ms.step, ms.energyPerSite });
                    else avgData.add(new double[] { ms.step, ms.energyPerSite });
                }
                if (Double.isFinite(ms.acceptanceRate)) {
                    accData.add(new double[] { ms.step, ms.acceptanceRate * 100.0 });
                }
            }
            repaint();
        }

        void showResult(ThermodynamicResult result) {
            lastResult = result;
            repaint();
        }

        void setHighlightedResult(ThermodynamicResult result) {
            lastResult = result;
            repaint();
        }

        void showLineScanResult(List<ThermodynamicResult> results, String scanType) {
            lsResults.clear();
            lsResults.addAll(results);
            lsScanType = scanType;
            mode = Mode.LINESCAN;
            lastResult = results.isEmpty() ? null : results.get(results.size() - 1);
            repaint();
        }

        void showMapResult(List<List<ThermodynamicResult>> grid) {
            mapGrid = grid;
            mode = Mode.MAP;
            if (!grid.isEmpty()) {
                List<ThermodynamicResult> midRow = grid.get(grid.size() / 2);
                lastResult = midRow.isEmpty() ? null : midRow.get(midRow.size() / 2);
            }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth(), h = getHeight();
            g.setColor(BG);
            g.fillRect(0, 0, w, h);

            int chartH = h - STRIP_H;
            drawChart(g, w, chartH);
            drawStrip(g, 0, chartH, w, STRIP_H);
        }

        private void drawChart(Graphics2D g, int w, int h) {
            int px = ML, py = MT, pw = w - ML - MR, ph = h - MT - MB;
            if (pw <= 10 || ph <= 10) return;

            g.setColor(PLOT_BG);
            g.fillRect(px, py, pw, ph);

            if (mode == Mode.LINESCAN) {
                drawLineScanChart(g, px, py, pw, ph, w);
                g.setColor(BORDER);
                g.drawRect(px, py, pw, ph);
                return;
            }
            if (mode == Mode.MAP) {
                drawHeatMap(g, px, py, pw, ph);
                g.setColor(BORDER);
                g.drawRect(px, py, pw, ph);
                return;
            }
            if (mode == Mode.IDLE) {
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                g.setColor(LABEL_DIM);
                String msg = "Run an MCS calculation to see live sweep trajectories and thermodynamic scans";
                FontMetrics fm = g.getFontMetrics();
                g.drawString(msg, px + (pw - fm.stringWidth(msg)) / 2, py + ph / 2);
                g.setColor(BORDER);
                g.drawRect(px, py, pw, ph);
                return;
            }

            // Live MCS / REMC mode
            boolean isRemc = mode == Mode.REMC || (equilData.isEmpty() && avgData.isEmpty() && !accData.isEmpty());
            List<double[]> allEnergy = new ArrayList<>(equilData);
            allEnergy.addAll(avgData);

            List<double[]> primarySeries = isRemc ? accData : allEnergy;
            if (primarySeries.isEmpty()) {
                g.setColor(BORDER);
                g.drawRect(px, py, pw, ph);
                return;
            }

            double xMin = primarySeries.get(0)[0], xMax = primarySeries.get(primarySeries.size() - 1)[0];
            if (xMax <= xMin) xMax = xMin + 1;

            double yMin = Double.MAX_VALUE, yMax = -Double.MAX_VALUE;
            for (double[] pt : primarySeries) {
                if (pt[1] < yMin) yMin = pt[1];
                if (pt[1] > yMax) yMax = pt[1];
            }
            double yPad = (yMax - yMin) * 0.12;
            if (yPad == 0) yPad = isRemc ? 5.0 : 0.5;
            yMin -= yPad; yMax += yPad;

            drawGridAndAxes(g, px, py, pw, ph, xMin, xMax, yMin, yMax,
                    isRemc ? "REMC Round" : "Sweep",
                    isRemc ? "Swap Acceptance (%)" : "E / site (J/mol)",
                    !isRemc && !accData.isEmpty() ? "Accept (%)" : null,
                    0, 100);

            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
            g.setColor(AXIS_FG);
            String title = (isRemc ? "Replica Exchange (REMC) Swap Rate" : "Monte Carlo — Energy per Site & Acceptance")
                    + "  [" + systemText + "]";
            FontMetrics fm = g.getFontMetrics();
            g.drawString(title, px + (pw - fm.stringWidth(title)) / 2, py - 7);

            Shape oldClip = g.getClip();
            g.setClip(px, py, pw, ph);
            if (isRemc) {
                drawPolyline(g, accData, ACC_CLR, px, py, pw, ph, xMin, xMax, yMin, yMax);
            } else {
                if (!avgData.isEmpty()) {
                    int bx = toX(avgData.get(0)[0], xMin, xMax, px, pw);
                    g.setColor(new Color(0x555555));
                    g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{4f, 4f}, 0f));
                    g.drawLine(bx, py, bx, py + ph);
                    g.setStroke(new BasicStroke(1f));
                }
                drawPolyline(g, equilData, EQUIL_CLR, px, py, pw, ph, xMin, xMax, yMin, yMax);
                drawPolyline(g, avgData, AVG_CLR, px, py, pw, ph, xMin, xMax, yMin, yMax);
                drawPolyline(g, accData, ACC_CLR, px, py, pw, ph, xMin, xMax, 0, 100);
            }
            g.setClip(oldClip);

            g.setColor(BORDER);
            g.drawRect(px, py, pw, ph);
        }

        private void drawGridAndAxes(Graphics2D g, int px, int py, int pw, int ph,
                double xMin, double xMax, double yMin, double yMax,
                String xTitle, String yLeftTitle, String yRightTitle, double yrMin, double yrMax) {
            int nGrid = 5;
            g.setStroke(new BasicStroke(1f));
            g.setColor(GRID_CLR);
            for (int i = 0; i <= nGrid; i++) {
                double f = (double) i / nGrid;
                g.drawLine(px, py + (int) (f * ph), px + pw, py + (int) (f * ph));
                g.drawLine(px + (int) (f * pw), py, px + (int) (f * pw), py + ph);
            }

            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            g.setColor(AXIS_FG);
            FontMetrics fm = g.getFontMetrics();
            for (int i = 0; i <= nGrid; i++) {
                double f = (double) i / nGrid;
                String sl = formatAxisVal(yMax - f * (yMax - yMin));
                g.drawString(sl, px - fm.stringWidth(sl) - 4, py + (int) (f * ph) + fm.getAscent() / 2);
                if (yRightTitle != null) {
                    String sr = formatAxisVal(yrMax - f * (yrMax - yrMin));
                    g.drawString(sr, px + pw + 4, py + (int) (f * ph) + fm.getAscent() / 2);
                }
                double xv = xMin + f * (xMax - xMin);
                String sx = Math.abs(xMax - xMin) > 2 ? String.format("%.0f", xv) : String.format("%.2f", xv);
                g.drawString(sx, px + (int) (f * pw) - fm.stringWidth(sx) / 2, py + ph + 14);
            }

            g.drawString(xTitle, px + (pw - fm.stringWidth(xTitle)) / 2, py + ph + 28);

            Graphics2D gL = (Graphics2D) g.create();
            gL.translate(14, py + ph / 2);
            gL.rotate(-Math.PI / 2);
            gL.drawString(yLeftTitle, -gL.getFontMetrics().stringWidth(yLeftTitle) / 2, 0);
            gL.dispose();

            if (yRightTitle != null) {
                Graphics2D gR = (Graphics2D) g.create();
                gR.translate(px + pw + MR - 10, py + ph / 2);
                gR.rotate(Math.PI / 2);
                gR.drawString(yRightTitle, -gR.getFontMetrics().stringWidth(yRightTitle) / 2, 0);
                gR.dispose();
            }
        }

        private void drawLineScanChart(Graphics2D g, int px, int py, int pw, int ph, int totalW) {
            if (lsResults.isEmpty()) return;

            var selected = selectionModel.selected();
            if (selected.isEmpty()) {
                g.setColor(LABEL_DIM);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                String msg = "Select one or more Plot Quantities on the left";
                g.drawString(msg, px + (pw - g.getFontMetrics().stringWidth(msg)) / 2, py + ph / 2);
                return;
            }

            List<QuantityDescriptor> leftQs = new ArrayList<>(), rightQs = new ArrayList<>();
            String leftUnit = null, rightUnit = null;
            for (QuantityDescriptor q : selected) {
                if (leftUnit == null) { leftUnit = q.unit; leftQs.add(q); }
                else if (q.unit.equals(leftUnit)) leftQs.add(q);
                else if (rightUnit == null) { rightUnit = q.unit; rightQs.add(q); }
                else if (q.unit.equals(rightUnit)) rightQs.add(q);
            }

            double xMin = Double.MAX_VALUE, xMax = -Double.MAX_VALUE;
            for (ThermodynamicResult r : lsResults) {
                double v = getScanAtVal(r);
                xMin = Math.min(xMin, v);
                xMax = Math.max(xMax, v);
            }
            if (xMax <= xMin) xMax = xMin + 1;

            double[] yBounds = computeBounds(leftQs);
            double[] yrBounds = rightQs.isEmpty() ? new double[]{0, 1} : computeBounds(rightQs);

            drawGridAndAxes(g, px, py, pw, ph, xMin, xMax, yBounds[0], yBounds[1],
                    "T".equals(lsScanType) ? "Temperature (K)" : "Composition x\u2082",
                    leftUnit != null ? leftUnit : "",
                    rightQs.isEmpty() ? null : rightUnit,
                    yrBounds[0], yrBounds[1]);

            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 11));
            g.setColor(AXIS_FG);
            String title = ("T".equals(lsScanType) ? "Temperature Scan (MCS + TI)" : "Composition Scan (MCS)")
                    + "  [" + systemText + "]";
            FontMetrics fm = g.getFontMetrics();
            g.drawString(title, px + (pw - fm.stringWidth(title)) / 2, py - 7);

            Shape oldClip = g.getClip();
            g.setClip(px, py, pw, ph);
            for (QuantityDescriptor q : leftQs) {
                drawScanSeries(g, q, colorFor(q), px, py, pw, ph, xMin, xMax, yBounds[0], yBounds[1]);
            }
            for (QuantityDescriptor q : rightQs) {
                drawScanSeries(g, q, colorFor(q), px, py, pw, ph, xMin, xMax, yrBounds[0], yrBounds[1]);
            }

            // Highlight selected row
            if (lastResult != null) {
                int hx = toX(getScanAtVal(lastResult), xMin, xMax, px, pw);
                g.setColor(new Color(0x888888));
                g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{3f, 3f}, 0f));
                g.drawLine(hx, py, hx, py + ph);
                g.setStroke(new BasicStroke(1f));
            }
            g.setClip(oldClip);

            drawScanLegend(g, px + pw - 8, py + 8, leftQs, rightQs);

            // Interactive hover tooltip
            if (hoverPos != null && hoverPos.x >= px && hoverPos.x <= px + pw && hoverPos.y >= py && hoverPos.y <= py + ph) {
                ThermodynamicResult nearest = null;
                double bestDist = Double.MAX_VALUE;
                for (ThermodynamicResult r : lsResults) {
                    double d = Math.abs(toX(getScanAtVal(r), xMin, xMax, px, pw) - hoverPos.x);
                    if (d < bestDist) { bestDist = d; nearest = r; }
                }
                if (nearest != null) {
                    drawHoverCallout(g, nearest, px, py, pw);
                }
            }
        }

        private double[] computeBounds(List<QuantityDescriptor> qs) {
            double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
            for (QuantityDescriptor q : qs) {
                for (ThermodynamicResult r : lsResults) {
                    if (!q.available(r)) continue;
                    double v = q.extract(r);
                    mn = Math.min(mn, v);
                    mx = Math.max(mx, v);
                    if (q == QuantityDescriptor.ENTHALPY && Double.isFinite(r.stdEnthalpy)) {
                        mn = Math.min(mn, v - r.stdEnthalpy);
                        mx = Math.max(mx, v + r.stdEnthalpy);
                    }
                }
            }
            if (mn == Double.MAX_VALUE) { mn = -1; mx = 1; }
            double pad = (mx - mn) * 0.12;
            if (pad == 0) pad = 1;
            return new double[]{ mn - pad, mx + pad };
        }

        private void drawScanSeries(Graphics2D g, QuantityDescriptor q, Color c,
                int px, int py, int pw, int ph, double xMin, double xMax, double yMin, double yMax) {
            List<int[]> pts = new ArrayList<>();
            for (ThermodynamicResult r : lsResults) {
                if (!q.available(r)) continue;
                int x = toX(getScanAtVal(r), xMin, xMax, px, pw);
                double val = q.extract(r);
                int y = toY(val, yMin, yMax, py, ph);
                pts.add(new int[]{ x, y });

                if (q == QuantityDescriptor.ENTHALPY && Double.isFinite(r.stdEnthalpy) && r.stdEnthalpy > 0) {
                    int yTop = toY(val + r.stdEnthalpy, yMin, yMax, py, ph);
                    int yBot = toY(val - r.stdEnthalpy, yMin, yMax, py, ph);
                    g.setColor(c);
                    g.setStroke(new BasicStroke(1.2f));
                    g.drawLine(x, yTop, x, yBot);
                    g.drawLine(x - 3, yTop, x + 3, yTop);
                    g.drawLine(x - 3, yBot, x + 3, yBot);
                }
            }
            if (pts.isEmpty()) return;
            g.setColor(c);
            g.setStroke(new BasicStroke(1.8f));
            for (int i = 1; i < pts.size(); i++) {
                g.drawLine(pts.get(i - 1)[0], pts.get(i - 1)[1], pts.get(i)[0], pts.get(i)[1]);
            }
            for (int[] p : pts) g.fillOval(p[0] - 3, p[1] - 3, 6, 6);
        }

        private void drawHoverCallout(Graphics2D g, ThermodynamicResult r, int px, int py, int pw) {
            String tip = String.format("T=%.0f K | H=%.1f%s | G=%s | Cp=%s",
                    r.temperature,
                    r.enthalpy,
                    Double.isFinite(r.stdEnthalpy) ? String.format(" ± %.1f", r.stdEnthalpy) : "",
                    Double.isFinite(r.gibbsEnergy) ? String.format("%.1f", r.gibbsEnergy) : "—",
                    Double.isFinite(r.heatCapacity) ? String.format("%.4f", r.heatCapacity) : "—");
            g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            FontMetrics fm = g.getFontMetrics();
            int tw = fm.stringWidth(tip) + 12;
            int tx = Math.min(px + pw - tw - 4, px + 8);
            int ty = py + 8;
            g.setColor(new Color(0x1A1A1A));
            g.fillRoundRect(tx, ty, tw, 20, 4, 4);
            g.setColor(BORDER);
            g.drawRoundRect(tx, ty, tw, 20, 4, 4);
            g.setColor(VALUE_FG);
            g.drawString(tip, tx + 6, ty + 14);
        }

        private void drawScanLegend(Graphics2D g, int rx, int ty,
                List<QuantityDescriptor> lq, List<QuantityDescriptor> rq) {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            int y = ty;
            for (QuantityDescriptor q : lq) {
                g.setColor(colorFor(q));
                g.fillRect(rx - 64, y + 3, 12, 3);
                g.setColor(AXIS_FG);
                g.drawString(q.symbol, rx - 48, y + 8);
                y += 13;
            }
            for (QuantityDescriptor q : rq) {
                g.setColor(colorFor(q));
                g.fillRect(rx - 64, y + 3, 12, 3);
                g.setColor(AXIS_FG);
                g.drawString(q.symbol + " (R)", rx - 48, y + 8);
                y += 13;
            }
        }

        private static Color colorFor(QuantityDescriptor q) {
            return switch (q) {
                case GIBBS_ENERGY -> LS_G_CLR;
                case ENTHALPY -> LS_H_CLR;
                case ENTROPY -> LS_S_CLR;
                case HEAT_CAPACITY -> LS_CP_CLR;
                case STD_ENTHALPY -> LS_SD_CLR;
            };
        }

        private void drawHeatMap(Graphics2D g, int px, int py, int pw, int ph) {
            if (mapGrid.isEmpty()) return;
            QuantityDescriptor q = selectionModel.selected().iterator().hasNext()
                    ? selectionModel.selected().iterator().next()
                    : QuantityDescriptor.ENTHALPY;
            int nRows = mapGrid.size(), nCols = mapGrid.get(0).size();
            double zMin = Double.MAX_VALUE, zMax = -Double.MAX_VALUE;
            for (var row : mapGrid) for (var r : row) if (q.available(r)) {
                double v = q.extract(r); zMin = Math.min(zMin, v); zMax = Math.max(zMax, v);
            }
            if (zMin == Double.MAX_VALUE) { zMin = -1; zMax = 1; }
            if (zMax == zMin) zMax = zMin + 1;
            double cellW = (double) pw / nCols, cellH = (double) ph / nRows;
            for (int r = 0; r < nRows; r++) {
                for (int c = 0; c < nCols; c++) {
                    ThermodynamicResult res = mapGrid.get(r).get(c);
                    if (q.available(res)) {
                        double t = (q.extract(res) - zMin) / (zMax - zMin);
                        float f = (float) Math.max(0, Math.min(1, t));
                        g.setColor(new Color(f, 0.4f, 1f - f));
                        g.fillRect(px + (int) (c * cellW), py + (int) ((nRows - 1 - r) * cellH),
                                (int) Math.ceil(cellW), (int) Math.ceil(cellH));
                    }
                }
            }
        }

        private void drawPolyline(Graphics2D g, List<double[]> data, Color color,
                int px, int py, int pw, int ph, double xMin, double xMax, double yMin, double yMax) {
            if (data.isEmpty()) return;
            int n = data.size();
            int[] xs = new int[n], ys = new int[n];
            for (int i = 0; i < n; i++) {
                xs[i] = toX(data.get(i)[0], xMin, xMax, px, pw);
                ys[i] = toY(data.get(i)[1], yMin, yMax, py, ph);
            }
            g.setColor(color);
            g.setStroke(new BasicStroke(1.6f));
            if (n == 1) g.fillOval(xs[0] - 2, ys[0] - 2, 4, 4);
            else g.drawPolyline(xs, ys, n);
        }

        private void drawStrip(Graphics2D g, int x, int y, int w, int h) {
            g.setColor(STRIP_BG);
            g.fillRect(x, y, w, h);
            g.setColor(BORDER);
            g.drawLine(x, y, x + w, y);

            if (lastResult == null) {
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
                g.setColor(LABEL_DIM);
                g.drawString("— awaiting MCS result —", x + 16, y + h / 2 + 4);
                return;
            }

            int colW = (w - 24) / 6;
            int x0 = x + 12, row1 = y + 16, row2 = y + 36;
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 10));
            g.setColor(LABEL_DIM);
            g.drawString("T (K)", x0, row1);
            g.drawString("x\u2082", x0 + colW, row1);
            g.drawString("H (J/mol)", x0 + 2 * colW, row1);
            g.drawString("\u03C3H (J/mol)", x0 + 3 * colW, row1);
            g.drawString("G (TI)", x0 + 4 * colW, row1);
            g.drawString("Cp / S", x0 + 5 * colW, row1);

            g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            g.setColor(VALUE_FG);
            g.drawString(String.format("%.1f", lastResult.temperature), x0, row2);
            g.drawString(lastResult.composition.length > 1 ? String.format("%.4f", lastResult.composition[1]) : "\u2014",
                    x0 + colW, row2);
            g.drawString(Double.isFinite(lastResult.enthalpy) ? String.format("%.2f", lastResult.enthalpy) : "\u2014",
                    x0 + 2 * colW, row2);
            g.drawString(Double.isFinite(lastResult.stdEnthalpy) ? String.format("±%.2f", lastResult.stdEnthalpy) : "\u2014",
                    x0 + 3 * colW, row2);
            g.drawString(Double.isFinite(lastResult.gibbsEnergy) ? String.format("%.2f", lastResult.gibbsEnergy) : "\u2014",
                    x0 + 4 * colW, row2);
            String cpStr = Double.isFinite(lastResult.heatCapacity) ? String.format("%.4f", lastResult.heatCapacity) : "\u2014";
            String sStr  = Double.isFinite(lastResult.entropy) ? String.format("%.3f", lastResult.entropy) : "\u2014";
            g.drawString(cpStr + " / " + sStr, x0 + 5 * colW, row2);
        }

        private double getScanAtVal(ThermodynamicResult r) {
            if ("T".equals(lsScanType)) return r.temperature;
            return r.composition.length > 1 ? r.composition[1] : r.composition[0];
        }

        private static int toX(double v, double vMin, double vMax, int px, int pw) {
            return px + (int) ((v - vMin) / (vMax - vMin) * pw);
        }

        private static int toY(double v, double vMin, double vMax, int py, int ph) {
            return py + ph - (int) ((v - vMin) / (vMax - vMin) * ph);
        }

        private static String formatAxisVal(double v) {
            double abs = Math.abs(v);
            if (abs == 0) return "0";
            if (abs >= 1000 || (abs > 0 && abs < 0.01)) return String.format("%.2e", v);
            return String.format("%.2f", v);
        }
    }
}
