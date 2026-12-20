package org.ce.ui.gui;

import org.ce.calculation.QuantityDescriptor;

import javax.swing.*;
import java.awt.*;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Compact checkbox strip for thermodynamic quantity selection.
 *
 * <p>Embedded inside the MCS simulation panel and shared with {@link OutputPanel}
 * via {@link QuantityDescriptor.SelectionModel} so toggling quantities repaints
 * scan charts immediately.</p>
 *
 * <p>In {@code expMCS}, {@code H}, {@code Cp}, and {@code σH} are produced on every
 * MCS run, while {@code G} and {@code S} are produced via Thermodynamic Integration
 * on constant-composition temperature scans.</p>
 */
public class QuantitiesPanel extends JPanel {

    private final QuantityDescriptor.SelectionModel selectionModel;
    private final Map<QuantityDescriptor, JCheckBox> checkboxes = new EnumMap<>(QuantityDescriptor.class);

    public QuantitiesPanel(QuantityDescriptor.SelectionModel selectionModel,
                           WorkbenchContext context) {
        this.selectionModel = selectionModel;

        setOpaque(false);
        setLayout(new BorderLayout(0, 4));

        // Section title
        JLabel title = new JLabel("PLOT QUANTITIES");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 10f));
        title.setForeground(new Color(0x858585));
        add(title, BorderLayout.NORTH);

        // Checkbox grid — 3 columns
        JPanel grid = new JPanel(new GridLayout(0, 3, 4, 2));
        grid.setOpaque(false);

        for (QuantityDescriptor q : QuantityDescriptor.values()) {
            JCheckBox cb = new JCheckBox(q.symbol);
            cb.setSelected(selectionModel.isSelected(q));
            cb.setOpaque(false);
            cb.setForeground(new Color(0xD4D4D4));
            cb.setFont(cb.getFont().deriveFont(11f));
            String tiHint = (q == QuantityDescriptor.GIBBS_ENERGY || q == QuantityDescriptor.ENTROPY)
                    ? " (via T-scan TI)" : "";
            cb.setToolTipText(q.displayName + " (" + q.unit + ")" + tiHint);
            cb.addActionListener(e -> selectionModel.set(q, cb.isSelected()));
            checkboxes.put(q, cb);
            grid.add(cb);
        }
        add(grid, BorderLayout.CENTER);

        // Sync checkboxes when selection model changes externally
        selectionModel.addChangeListener(this::syncFromModel);
    }

    /** Enables or disables TI-derived quantities (G, S) depending on whether a T-scan is active. */
    public void setTiAvailable(boolean tiAvailable) {
        for (QuantityDescriptor q : List.of(QuantityDescriptor.GIBBS_ENERGY, QuantityDescriptor.ENTROPY)) {
            JCheckBox cb = checkboxes.get(q);
            if (cb != null) {
                cb.setEnabled(true); // keep selectable, update tooltip hint
                cb.setToolTipText(q.displayName + " (" + q.unit + ")"
                        + (tiAvailable ? " — computed by TI" : " — requires T-scan (TI)"));
            }
        }
    }

    /** Syncs checkbox ticks from the model (e.g. after external programmatic change). */
    private void syncFromModel() {
        for (QuantityDescriptor q : QuantityDescriptor.values()) {
            JCheckBox cb = checkboxes.get(q);
            boolean sel = selectionModel.isSelected(q);
            if (cb.isSelected() != sel) cb.setSelected(sel);
        }
    }

    // =========================================================================
    // Preferred size hint — compact strip
    // =========================================================================

    @Override
    public Dimension getPreferredSize() {
        Dimension d = super.getPreferredSize();
        d.width = Math.max(d.width, 200);
        return d;
    }
}
