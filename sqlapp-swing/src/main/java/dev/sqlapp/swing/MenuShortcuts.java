/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.util.List;

import javax.swing.KeyStroke;

/** Shortcuts that work with Ctrl and, for macOS, with Cmd. */
public final class MenuShortcuts {
	private MenuShortcuts() {
	}

	/**
	 * @param keys key with optional further modifiers, such as {@code "shift Z"}
	 * @return the key strokes with Ctrl and with Cmd
	 */
	public static List<KeyStroke> of(final String keys) {
		return List.of(KeyStroke.getKeyStroke("control " + keys), KeyStroke.getKeyStroke("meta " + keys));
	}
}
