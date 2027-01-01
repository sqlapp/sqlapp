/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

/** The way of one Schema change, with the state of each step. */
final class MigrationStepsPanel extends JPanel {
	private static final long serialVersionUID = 1L;

	private record Step(JLabel label, Supplier<String> state) {
	}

	private final JPanel table = new JPanel(new GridBagLayout());
	private final transient List<Step> steps = new ArrayList<>();
	final List<JButton> buttons = new ArrayList<>();

	MigrationStepsPanel() {
		super(new BorderLayout());
		setBorder(BorderFactory.createEmptyBorder(24, 24, 24, 24));
		final var content = new JPanel(new BorderLayout(0, 16));
		final var title = new JLabel("Change the Schema step by step");
		title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
		content.add(title, BorderLayout.NORTH);
		content.add(table, BorderLayout.CENTER);
		content.add(new JLabel("Each step can be used alone. Nothing is applied to a database before the confirmation"
				+ " of step 5."), BorderLayout.SOUTH);
		add(content, BorderLayout.NORTH);
	}

	/**
	 * @param state read when the screen is shown
	 */
	JButton add(final String name, final String purpose, final Supplier<String> state, final String action,
			final Runnable run) {
		final int row = steps.size() * 2;
		final var constraints = new GridBagConstraints();
		constraints.anchor = GridBagConstraints.WEST;
		constraints.insets = new Insets(8, 0, 0, 24);
		constraints.gridy = row;
		final var heading = new JLabel(steps.size() + 1 + ". " + name);
		heading.setFont(heading.getFont().deriveFont(Font.BOLD));
		table.add(heading, constraints);
		final var shown = new JLabel(state.get());
		constraints.gridx = 1;
		constraints.weightx = 1;
		table.add(shown, constraints);
		final var button = new JButton(action);
		button.addActionListener(event -> {
			run.run();
			refresh();
		});
		constraints.gridx = 2;
		constraints.weightx = 0;
		constraints.fill = GridBagConstraints.HORIZONTAL;
		table.add(button, constraints);
		constraints.gridx = 0;
		constraints.gridy = row + 1;
		constraints.gridwidth = 2;
		constraints.insets = new Insets(0, 16, 4, 24);
		table.add(new JLabel(purpose), constraints);
		steps.add(new Step(shown, state));
		buttons.add(button);
		return button;
	}

	void refresh() {
		steps.forEach(step -> step.label().setText(step.state().get()));
	}

	String state(final int step) {
		return steps.get(step).label().getText();
	}
}
