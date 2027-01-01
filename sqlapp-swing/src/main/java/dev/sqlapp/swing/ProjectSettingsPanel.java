/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

import dev.sqlapp.swing.project.SqlappProject;
import dev.sqlapp.swing.project.SqlappProject.Item;

/** Paths of a project that does not use the usual folders. */
final class ProjectSettingsPanel extends JPanel {
	private static final long serialVersionUID = 1L;
	final Map<Item, JTextField> fields = new EnumMap<>(Item.class);

	ProjectSettingsPanel(final SqlappProject project) {
		super(new GridBagLayout());
		final var constraints = new GridBagConstraints();
		constraints.insets = new Insets(3, 3, 3, 3);
		constraints.anchor = GridBagConstraints.WEST;
		constraints.gridwidth = 3;
		add(new JLabel("<html>Leave a field empty to use the usual path. Paths are relative to<br>" + "the project folder "
				+ "or absolute, and are remembered on this computer only.</html>"), constraints);
		constraints.gridwidth = 1;
		for (final Item item : Item.values()) {
			constraints.gridy = item.ordinal() + 1;
			constraints.gridx = 0;
			constraints.weightx = 0;
			constraints.fill = GridBagConstraints.NONE;
			final var field = new JTextField(36);
			final var label = new JLabel(item.label());
			label.setLabelFor(field);
			add(label, constraints);
			final Path other = project.otherPaths().get(item);
			field.setText(other == null ? "" : display(project, other));
			fields.put(item, field);
			constraints.gridx = 1;
			constraints.weightx = 1;
			constraints.fill = GridBagConstraints.HORIZONTAL;
			add(FieldHints.placeholder(field, item.usualPath()), constraints);
			final var browse = new JButton("Browse\u2026");
			browse.addActionListener(event -> {
				final var chooser = new JFileChooser(project.folder().toFile());
				chooser.setFileSelectionMode(
						item.isFile() ? JFileChooser.FILES_ONLY : JFileChooser.DIRECTORIES_ONLY);
				if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION)
					field.setText(display(project, chooser.getSelectedFile().toPath()));
			});
			constraints.gridx = 2;
			constraints.weightx = 0;
			constraints.fill = GridBagConstraints.NONE;
			add(browse, constraints);
		}
	}

	private static String display(final SqlappProject project, final Path path) {
		return (path.startsWith(project.folder()) ? project.folder().relativize(path) : path).toString();
	}

	/**
	 * @return the paths that were entered
	 * @throws IllegalArgumentException when one is not a path
	 */
	Map<Item, Path> value() {
		final Map<Item, Path> result = new EnumMap<>(Item.class);
		fields.forEach((item, field) -> {
			final String text = field.getText().trim();
			try {
				if (!text.isEmpty())
					result.put(item, Path.of(text));
			} catch (final InvalidPathException e) {
				throw new IllegalArgumentException(item.label() + ": " + e.getMessage(), e);
			}
		});
		return result;
	}
}
