/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * File-independent column and execution settings shared by both input adapters.
 */
abstract class InputSettings {
	/** The removed characters of one column; false leaves that side unchanged. */
	record Trim(boolean left, boolean right) {
	}

	/** Normalization of one column. */
	static final class ColumnRule {
		Trim trim;
		String trimCharacters = " ";
		boolean emptyToNull;
		boolean blankToNull;
		final Set<String> nullValues = new LinkedHashSet<>();
		final Map<String, String> replacements = new LinkedHashMap<>();
		String dateFormat;
		String numberFormat;
	}

	abstract Map<String, ColumnRule> rules();

	abstract Map<String, String> headers();

	abstract Set<String> ignored();

	abstract List<String> matchKey();

	abstract List<String> updateColumns();

	abstract boolean isKeepIdentity();

	abstract StagingMode staging();

	abstract String stagingTable();

	abstract Integer stagingCommitRows();
}
