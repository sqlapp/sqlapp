/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;

/**
 * Completed file and the registered assumptions; eligibility is not a database
 * guarantee.
 */
public record ExportResult(Path path, String catalog, String schema, String table, List<String> columns,
		List<OmittedColumn> omittedColumns, long rows, String formatVersion, Charset charset, boolean includeIdentity,
		List<List<String>> candidateMatchKeys, List<Eligibility> eligibility, StreamingProfile streamingProfile,
		String timeZone, List<String> limitations) {
	public ExportResult {
		columns = List.copyOf(columns);
		omittedColumns = List.copyOf(omittedColumns);
		candidateMatchKeys = candidateMatchKeys.stream().map(List::copyOf).toList();
		eligibility = List.copyOf(eligibility);
		limitations = List.copyOf(limitations);
	}

	public record OmittedColumn(String column, String reason) {
	}

	/**
	 * Blockers found by Import's own column/key validator, without target metadata
	 * or data checks.
	 */
	public record Eligibility(ImportOperation operation, List<String> matchKey, List<String> blockers) {
		public Eligibility {
			matchKey = List.copyOf(matchKey);
			blockers = List.copyOf(blockers);
		}
	}
}
