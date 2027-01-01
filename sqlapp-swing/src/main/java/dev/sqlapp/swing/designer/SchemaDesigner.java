/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;

import javax.swing.JFrame;

import dev.sqlapp.swing.ApplicationIcon;
import dev.sqlapp.swing.project.SqlappProject;

/** The designer window. It is created when it is first opened. */
public final class SchemaDesigner {
	private static final String NAME = "Schema designer";

	/** Shows the comparison screen with these files. */
	@FunctionalInterface
	public interface Comparison {
		/**
		 * @param before  baseline, or {@code null} to let the user choose
		 * @param after   the design
		 * @param renames rename declarations, or {@code null}
		 * @return false when the screen is busy
		 */
		boolean open(Path before, Path after, Path renames);
	}

	private final Comparison comparison;
	private final Runnable projectChooser;
	private SqlappProject project;
	private JFrame frame;
	private DesignerPanel panel;

	/**
	 * @param comparison     opens the comparison screen
	 * @param projectChooser lets the user open a project for the whole application
	 */
	public SchemaDesigner(final Comparison comparison, final Runnable projectChooser) {
		this.comparison = comparison;
		this.projectChooser = projectChooser;
	}

	/** Shows the window; an open diagram stays as it is. */
	public void open() {
		if (frame == null) {
			panel = new DesignerPanel();
			panel.comparison = comparison;
			panel.projectChooser = projectChooser;
			panel.setProject(project);
			frame = new JFrame(NAME);
			ApplicationIcon.install(frame);
			panel.title = text -> frame.setTitle(text == null ? NAME : text + " - " + NAME);
			frame.setContentPane(panel);
			frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
			frame.addWindowListener(new WindowAdapter() {
				@Override
				public void windowClosing(final WindowEvent event) {
					close();
				}
			});
			frame.setSize(1340, 860);
			frame.setLocationByPlatform(true);
		}
		frame.setVisible(true);
		frame.setExtendedState(frame.getExtendedState() & ~JFrame.ICONIFIED);
		frame.toFront();
	}

	/** Shows the window and opens a Schema XML file. */
	public void open(final Path file) {
		open();
		panel.open(file);
	}

	/**
	 * Uses another project from now on. An open window shows the old one, so it is
	 * closed; ask {@link #canDiscardChanges()} first.
	 *
	 * @param project {@code null} for none
	 */
	public void setProject(final SqlappProject project) {
		this.project = project;
		if (panel != null)
			dispose();
	}

	/** Shows the window with the Schema of the project; an open design stays. */
	public void openProject(final String level) {
		open();
		if (project != null && !panel.showsDesign(project, level))
			panel.openProject(project, level);
	}

	/** Tells an open design that its baseline was replaced. */
	public void baselineChanged() {
		if (panel != null)
			panel.baselineChanged();
	}

	private void close() {
		if (panel.canDiscardChanges())
			dispose();
	}

	private void dispose() {
		panel.cancelTask();
		frame.dispose();
		frame = null;
		panel = null;
	}

	/** @return whether the application may close without losing positions */
	public boolean canDiscardChanges() {
		return panel == null || panel.canDiscardChanges();
	}
}
