/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Indexes that may not be needed. A candidate is a hint for a person, never a
 * decision: see {@link #notes()} and {@link Candidate#cautions()}.
 *
 * @param productName       database product
 * @param productVersion    version of the product
 * @param databaseName      name of the database, or {@code null}
 * @param options           options of the run
 * @param readAt            time of the read by the clock of the database
 * @param countersSince     time from which the counters are complete, or
 *                          {@code null} when not known
 * @param usageUndecided    why no index could be called unused, or {@code null}
 *                          when the counters cover the required period
 * @param writesPerTable    whether writes count the changed rows of the table
 * @param incompleteReason  why indexes can be missing without notice, or
 *                          {@code null}
 * @param checkedIndexes    number of analyzed indexes in scope
 * @param unusableIndexes   number of indexes in scope left out because the
 *                          database does not use them
 * @param candidates        candidates, the largest first
 * @param undecided         indexes without a read that were not observed long
 *                          enough, the largest first
 * @param unmatchedPatterns entries of the options that matched nothing
 * @param sources           catalog views read
 * @param notes             limits of the statistics of this database
 */
public record IndexUsageReport(String productName, String productVersion, String databaseName,
		IndexUsageOptions options, Instant readAt, Instant countersSince, String usageUndecided,
		boolean writesPerTable, String incompleteReason, int checkedIndexes, int unusableIndexes,
		List<Candidate> candidates, List<IndexInfo> undecided, List<String> unmatchedPatterns, List<String> sources,
		List<String> notes) {

	/** Why an index may not be needed. */
	public enum Kind {
		/** Another index has the same definition. Certain from the catalog. */
		DUPLICATE,
		/** Another index starts with the same keys and stores at least as much. */
		REDUNDANT,
		/** No read was counted in the observed period. */
		UNUSED
	}

	/**
	 * An index that may not be needed.
	 *
	 * @param index     the index
	 * @param kinds     why it is a candidate, in the order of {@link Kind}
	 * @param coveredBy the index that serves the same searches, or {@code null} for
	 *                  an index that is only unused
	 * @param cautions  what to check for this index before dropping it
	 */
	public record Candidate(IndexInfo index, Set<Kind> kinds, IndexInfo coveredBy, List<String> cautions) {
		public Candidate {
			Objects.requireNonNull(index, "index");
			kinds = java.util.Collections.unmodifiableSet(java.util.EnumSet.copyOf(kinds));
			cautions = List.copyOf(cautions);
		}
	}

	public IndexUsageReport {
		candidates = List.copyOf(candidates);
		undecided = List.copyOf(undecided);
		unmatchedPatterns = List.copyOf(unmatchedPatterns);
		sources = List.copyOf(sources);
		notes = List.copyOf(notes);
	}

	/** Number of candidates of a kind. */
	public long count(final Kind kind) {
		return candidates.stream().filter(candidate -> candidate.kinds().contains(kind)).count();
	}
}
