package org.ce.ui.gui;

import org.ce.model.cluster.ClusterPrimitives.Vector3D;
import org.ce.model.mcs.LatticeConfig;
import org.ce.model.mcs.MCSGeometry;
import org.ce.model.mcs.SupercellSnapshotExporter;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Interactive Java2D 3D orthographic projection of the equilibrated MCS supercell
 * ({@link LatticeConfig} + {@link MCSGeometry}) with Z-slice filtering, 1NN
 * solute bond highlighting, and OVITO (.xyz) / VASP (POSCAR) export.
 */
public class SupercellViewerPanel extends JPanel {

    private static final Color BG       = new Color(0x1E1E1E);
    private static final Color CARD_BG  = new Color(0x252526);
    private static final Color BORDER   = new Color(0x3C3C3C);
    private static final Color LABEL_FG = new Color(0xBBBBBB);
    private static final Color DIM_FG   = new Color(0x858585);
    private static final Color[] PALETTE = {
        new Color(0x569CD6), // species 0 (blue)
        new Color(0x4EC9B0), // species 1 (teal)
        new Color(0xCE9178), // species 2 (orange)
        new Color(0xDCDCAA), // species 3 (yellow)
        new Color(0xC586C0)  // species 4+ (purple)
    };

    private final ProjectionCanvas canvas = new ProjectionCanvas();
    private final JLabel infoLabel = new JLabel("No supercell snapshot loaded");
    private final JPanel legendPanel = new JPanel();
    private final JSlider zSliceSlider = new JSlider(1, 6, 6);
    private final JLabel zSliceLabel = new JLabel("All");
    private final JCheckBox bondsCheck = new JCheckBox("1NN Solute Bonds", true);
    private final JSpinner a0Spinner = new JSpinner(new SpinnerNumberModel(3.30, 1.0, 20.0, 0.05));
    private final JButton exportXyzBtn = new JButton("Export OVITO (.xyz)");
    private final JButton exportPoscarBtn = new JButton("Export VASP (POSCAR)");

    private MCSGeometry geometry;
    private LatticeConfig config;
    private List<String> elements = List.of();

    public SupercellViewerPanel() {
        setBackground(BG);
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        // Left: interactive 3D projection canvas
        JPanel viewCard = new JPanel(new BorderLayout(0, 4));
        viewCard.setBackground(CARD_BG);
        viewCard.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));

        JPanel hdr = new JPanel(new BorderLayout());
        hdr.setOpaque(false);
        JLabel title = new JLabel("EQUILIBRATED SUPERCELL (DRAG TO ROTATE)");
        title.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        title.setForeground(LABEL_FG);
        infoLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        infoLabel.setForeground(DIM_FG);
        hdr.add(title, BorderLayout.WEST);
        hdr.add(infoLabel, BorderLayout.EAST);
        viewCard.add(hdr, BorderLayout.NORTH);
        viewCard.add(canvas, BorderLayout.CENTER);
        add(viewCard, BorderLayout.CENTER);

        // Right: controls & export
        JPanel side = new JPanel();
        side.setBackground(CARD_BG);
        side.setPreferredSize(new Dimension(225, 0));
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));

        JLabel dispHdr = new JLabel("DISPLAY & EXPORT");
        dispHdr.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
        dispHdr.setForeground(LABEL_FG);
        dispHdr.setAlignmentX(LEFT_ALIGNMENT);
        side.add(dispHdr);
        side.add(Box.createVerticalStrut(8));

        legendPanel.setOpaque(false);
        legendPanel.setLayout(new BoxLayout(legendPanel, BoxLayout.Y_AXIS));
        legendPanel.setAlignmentX(LEFT_ALIGNMENT);
        side.add(legendPanel);
        side.add(Box.createVerticalStrut(10));

        JPanel sliceHdr = new JPanel(new BorderLayout());
        sliceHdr.setOpaque(false);
        sliceHdr.setAlignmentX(LEFT_ALIGNMENT);
        sliceHdr.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        JLabel zTitle = new JLabel("Z-Slice Depth");
        zTitle.setForeground(LABEL_FG);
        zTitle.setFont(zTitle.getFont().deriveFont(11f));
        zSliceLabel.setForeground(DIM_FG);
        zSliceLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        sliceHdr.add(zTitle, BorderLayout.WEST);
        sliceHdr.add(zSliceLabel, BorderLayout.EAST);
        side.add(sliceHdr);

        zSliceSlider.setOpaque(false);
        zSliceSlider.setAlignmentX(LEFT_ALIGNMENT);
        zSliceSlider.addChangeListener(e -> {
            int max = zSliceSlider.getMaximum();
            int val = zSliceSlider.getValue();
            zSliceLabel.setText(val >= max ? "All (0-" + max + ")" : "z <= " + val);
            canvas.setZSlice(val);
        });
        side.add(zSliceSlider);
        side.add(Box.createVerticalStrut(8));

        bondsCheck.setOpaque(false);
        bondsCheck.setForeground(LABEL_FG);
        bondsCheck.setFont(bondsCheck.getFont().deriveFont(11f));
        bondsCheck.setAlignmentX(LEFT_ALIGNMENT);
        bondsCheck.addActionListener(e -> canvas.setShowBonds(bondsCheck.isSelected()));
        side.add(bondsCheck);
        side.add(Box.createVerticalStrut(12));

        JPanel a0Row = new JPanel(new BorderLayout(6, 0));
        a0Row.setOpaque(false);
        a0Row.setAlignmentX(LEFT_ALIGNMENT);
        a0Row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        JLabel a0Lbl = new JLabel("a0 (A):");
        a0Lbl.setForeground(LABEL_FG);
        a0Lbl.setFont(a0Lbl.getFont().deriveFont(11f));
        a0Row.add(a0Lbl, BorderLayout.WEST);
        a0Row.add(a0Spinner, BorderLayout.CENTER);
        side.add(a0Row);
        side.add(Box.createVerticalStrut(8));

        exportXyzBtn.setAlignmentX(LEFT_ALIGNMENT);
        exportXyzBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        exportPoscarBtn.setAlignmentX(LEFT_ALIGNMENT);
        exportPoscarBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        exportXyzBtn.setEnabled(false);
        exportPoscarBtn.setEnabled(false);
        exportXyzBtn.addActionListener(e -> exportSnapshot(true));
        exportPoscarBtn.addActionListener(e -> exportSnapshot(false));
        side.add(exportXyzBtn);
        side.add(Box.createVerticalStrut(6));
        side.add(exportPoscarBtn);
        side.add(Box.createVerticalGlue());

        add(side, BorderLayout.EAST);
    }

    public void showSnapshot(MCSGeometry geo, LatticeConfig cfg, List<String> elems) {
        this.geometry = geo;
        this.config = cfg;
        this.elements = elems != null ? elems : List.of();

        legendPanel.removeAll();
        boolean ready = geo != null && cfg != null;
        exportXyzBtn.setEnabled(ready);
        exportPoscarBtn.setEnabled(ready);

        if (!ready) {
            infoLabel.setText("Run MCS to inspect supercell");
            canvas.setData(null, null);
            legendPanel.revalidate();
            legendPanel.repaint();
            return;
        }

        int L = geo.getL();
        infoLabel.setText("L=" + L + " · " + cfg.getN() + " atoms");
        zSliceSlider.setMaximum(L);
        zSliceSlider.setValue(L);
        zSliceLabel.setText("All (0-" + L + ")");

        double[] comp = cfg.composition();
        for (int k = 0; k < cfg.getNumComp(); k++) {
            String sym = k < this.elements.size() ? this.elements.get(k) : ("S" + k);
            JLabel item = new JLabel(String.format("● %s (%.1f%%)", sym, comp[k] * 100.0));
            item.setForeground(PALETTE[k % PALETTE.length]);
            item.setFont(new Font(Font.MONOSPACED, Font.BOLD, 11));
            item.setAlignmentX(LEFT_ALIGNMENT);
            legendPanel.add(item);
            legendPanel.add(Box.createVerticalStrut(3));
        }
        legendPanel.revalidate();
        legendPanel.repaint();
        canvas.setData(geo, cfg);
    }

    private void exportSnapshot(boolean xyz) {
        if (geometry == null || config == null) return;
        double a0 = ((Number) a0Spinner.getValue()).doubleValue();
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File(xyz ? "supercell.xyz" : "POSCAR"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            String content = xyz
                    ? SupercellSnapshotExporter.toXyz(geometry, config, elements, a0)
                    : SupercellSnapshotExporter.toPoscar(geometry, config, elements, a0);
            Files.writeString(fc.getSelectedFile().toPath(), content, StandardCharsets.UTF_8);
            JOptionPane.showMessageDialog(this,
                    "Saved snapshot to " + fc.getSelectedFile().getName(),
                    "Snapshot Exported", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to export snapshot: " + ex.getMessage(),
                    "Export Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static final class ProjectionCanvas extends JPanel {
        private MCSGeometry geo;
        private LatticeConfig cfg;
        private double rotX = 0.45;
        private double rotY = 0.65;
        private int zSlice = 6;
        private boolean showBonds = true;
        private Point lastDrag = null;

        ProjectionCanvas() {
            setBackground(BG);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter drag = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) { lastDrag = e.getPoint(); }
                @Override public void mouseDragged(MouseEvent e) {
                    if (lastDrag == null) return;
                    rotY += (e.getX() - lastDrag.x) * 0.01;
                    rotX += (e.getY() - lastDrag.y) * 0.01;
                    lastDrag = e.getPoint();
                    repaint();
                }
                @Override public void mouseReleased(MouseEvent e) { lastDrag = null; }
            };
            addMouseListener(drag);
            addMouseMotionListener(drag);
        }

        void setData(MCSGeometry geo, LatticeConfig cfg) {
            this.geo = geo;
            this.cfg = cfg;
            if (geo != null) this.zSlice = geo.getL();
            repaint();
        }

        void setZSlice(int zSlice) { this.zSlice = zSlice; repaint(); }
        void setShowBonds(boolean showBonds) { this.showBonds = showBonds; repaint(); }

        private record ProjectedAtom(int sx, int sy, double depth, int sp, Vector3D pos) {}

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth(), h = getHeight();
            if (geo == null || cfg == null) {
                g.setColor(DIM_FG);
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                String msg = "Run an MCS calculation to visualize the equilibrated supercell";
                FontMetrics fm = g.getFontMetrics();
                g.drawString(msg, (w - fm.stringWidth(msg)) / 2, h / 2);
                return;
            }

            List<Vector3D> positions = geo.getPositions();
            int N = Math.min(positions.size(), cfg.getN());
            double half = geo.getL() * 0.5;
            double scale = Math.min(w, h) / (geo.getL() * 1.9);
            double cosY = Math.cos(rotY), sinY = Math.sin(rotY);
            double cosX = Math.cos(rotX), sinX = Math.sin(rotX);

            List<ProjectedAtom> atoms = new ArrayList<>(N);
            for (int i = 0; i < N; i++) {
                Vector3D p = positions.get(i);
                if (p.getZ() > zSlice + 1e-6) continue;
                double x = p.getX() - half, y = p.getY() - half, z = p.getZ() - half;
                double x1 = x * cosY - z * sinY;
                double z1 = x * sinY + z * cosY;
                double y2 = y * cosX - z1 * sinX;
                double z2 = y * sinX + z1 * cosX;
                int sx = (int) Math.round(w * 0.5 + x1 * scale);
                int sy = (int) Math.round(h * 0.5 + y2 * scale);
                atoms.add(new ProjectedAtom(sx, sy, z2, cfg.getOccupation(i), p));
            }
            atoms.sort(Comparator.comparingDouble(ProjectedAtom::depth));

            if (showBonds && atoms.size() <= 1500) {
                g.setColor(new Color(0x4EC9B0, false));
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.28f));
                g.setStroke(new BasicStroke(1.1f));
                for (int i = 0; i < atoms.size(); i++) {
                    ProjectedAtom a = atoms.get(i);
                    if (a.sp == 0) continue; // highlight solute-solute 1NN bonds (species >= 1)
                    for (int j = i + 1; j < atoms.size(); j++) {
                        ProjectedAtom b = atoms.get(j);
                        if (b.sp != a.sp) continue;
                        double dx = a.pos.getX() - b.pos.getX();
                        double dy = a.pos.getY() - b.pos.getY();
                        double dz = a.pos.getZ() - b.pos.getZ();
                        if (dx * dx + dy * dy + dz * dz <= 0.80) {
                            g.drawLine(a.sx, a.sy, b.sx, b.sy);
                        }
                    }
                }
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1.0f));
            }

            for (ProjectedAtom a : atoms) {
                int r = Math.max(3, (int) Math.round(4.6 + a.depth * 0.22));
                g.setColor(PALETTE[a.sp % PALETTE.length]);
                g.fillOval(a.sx - r, a.sy - r, 2 * r, 2 * r);
                g.setColor(new Color(0x1E1E1E));
                g.drawOval(a.sx - r, a.sy - r, 2 * r, 2 * r);
            }
        }
    }
}
