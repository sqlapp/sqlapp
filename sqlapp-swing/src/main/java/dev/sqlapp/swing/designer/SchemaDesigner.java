/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.designer;

import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;

import javax.swing.JFrame;

import dev.sqlapp.swing.ApplicationIcon;

/** The designer window. It is created when it is first opened. */
public final class SchemaDesigner {
	private static final String NAME = "Schema designer";

	private JFrame frame;
	private DesignerPanel panel;

	/** Shows the window; an open diagram stays as it is. */
	public void open() {
		if (frame == null) {
			panel = new DesignerPanel();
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

	private void close() {
		if (!panel.canDiscardChanges())
			return;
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
