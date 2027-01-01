/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing.project;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Keeps tests away from the preferences of the user. */
public final class MemoryProjectStore implements ProjectStore {
	private final Map<String, String> values = new HashMap<>();
	private List<Path> recent = List.of();

	@Override
	public String get(final Path project, final String key) {
		return values.get(project + "|" + key);
	}

	@Override
	public void put(final Path project, final String key, final String value) {
		if (value == null)
			values.remove(project + "|" + key);
		else
			values.put(project + "|" + key, value);
	}

	@Override
	public List<Path> recent() {
		return recent;
	}

	@Override
	public void setRecent(final List<Path> projects) {
		recent = List.copyOf(projects);
	}
}
