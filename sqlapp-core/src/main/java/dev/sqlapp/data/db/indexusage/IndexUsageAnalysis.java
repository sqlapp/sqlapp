/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.health.CatalogObjectScope;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReport.Candidate;
import dev.sqlapp.data.db.indexusage.IndexUsageReport.Kind;

/**
 * Finds indexes that may not be needed: exact duplicates, indexes covered by a
 * longer one, and indexes without reads. It reads catalog views and statistics
 * only and changes nothing.
 *
 * <pre>
 * IndexUsageReport report = IndexUsageAnalysis.report(connection, dialect, IndexUsageOptions.DEFAULT);
 * </pre>
 *
 * See {@code docs/development/index-usage-report-design.md}.
 */
public final class IndexUsageAnalysis {

	/** Order in which one of several equal indexes is kept: the greatest. */
	private static final Comparator<IndexInfo> PREFERENCE = Comparator.comparing(IndexInfo::role)
			.thenComparing(index -> index.reads() == null ? 0L : index.reads())
			.thenComparing(index -> index.target().name(), Comparator.reverseOrder());

	private static final Comparator<IndexInfo> LARGEST_FIRST = Comparator
			.comparing((IndexInfo index) -> index.sizeBytes() == null ? -1L : index.sizeBytes()).reversed()
			.thenComparing(index -> index.target().displayName());

	private final IndexUsageRead read;
	private final IndexUsageOptions options;
	private final String undecidedReason;
	private final Set<IndexInfo> unused = new HashSet<>();

	private IndexUsageAnalysis(final IndexUsageRead read, final IndexUsageOptions options) {
		this.read = read;
		this.options = options;
		this.undecidedReason = undecidedReason(read, options);
	}

	/**
	 * Reads and analyzes the connected database.
	 *
	 * @param connection connection; neither committed nor closed
	 * @param dialect    dialect of the connection
	 * @param options    options
	 * @return the report, or {@code null} when the dialect does not support it
	 * @throws SQLException when the catalog cannot be read
	 */
	public static IndexUsageReport report(final Connection connection, final Dialect dialect,
			final IndexUsageOptions options) throws SQLException {
		final IndexUsageReader reader = dialect.createIndexUsageReader();
		if (reader == null) {
			return null;
		}
		final DatabaseMetaData metaData = connection.getMetaData();
		return analyze(reader.read(connection, options.timeoutSeconds()), options, metaData.getDatabaseProductName(),
				metaData.getDatabaseProductVersion(), connection.getCatalog());
	}

	/** Analyzes what was read from a database. */
	public static IndexUsageReport analyze(final IndexUsageRead read, final IndexUsageOptions options,
			final String productName, final String productVersion, final String databaseName) {
		return new IndexUsageAnalysis(read, options).run(productName, productVersion, databaseName);
	}

	private IndexUsageReport run(final String productName, final String productVersion, final String databaseName) {
		final CatalogObjectScope scope = new CatalogObjectScope(options.schemas(), options.excludeObjects());
		final Map<List<String>, List<IndexInfo>> tables = new LinkedHashMap<>();
		final Set<IndexInfo> selected = new HashSet<>();
		final List<IndexInfo> undecided = new ArrayList<>();
		int unusable = 0;
		for (final IndexInfo index : read.indexes()) {
			final boolean inScope = scope.includes(index.target());
			if (!index.usable()) {
				unusable += inScope ? 1 : 0;
				continue;
			}
			// An excluded index still covers another one.
			tables.computeIfAbsent(List.of(index.target().schema(), index.target().parent()),
					key -> new ArrayList<>()).add(index);
			if (inScope) {
				selected.add(index);
			}
			if (hasNoUse(index)) {
				if (isObserved(index)) {
					unused.add(index);
				} else if (inScope) {
					undecided.add(index);
				}
			}
		}
		final List<Candidate> candidates = new ArrayList<>();
		for (final List<IndexInfo> table : tables.values()) {
			for (final IndexInfo index : table) {
				if (selected.contains(index)) {
					final Candidate candidate = candidate(index, table);
					if (candidate != null) {
						candidates.add(candidate);
					}
				}
			}
		}
		candidates.sort(Comparator.comparing(Candidate::index, LARGEST_FIRST));
		undecided.sort(LARGEST_FIRST);
		return new IndexUsageReport(productName, productVersion, databaseName, options, read.readAt(),
				read.countersSince(), undecidedReason, read.writesPerTable(), read.incompleteReason(),
				selected.size(), unusable, candidates, undecided, scope.unmatched(), read.sources(), read.notes());
	}

	private Candidate candidate(final IndexInfo index, final List<IndexInfo> table) {
		final IndexInfo cover = cover(index, table);
		final Set<Kind> kinds = EnumSet.noneOf(Kind.class);
		final List<String> cautions = new ArrayList<>();
		if (cover != null) {
			kinds.add(isSame(index, cover) ? Kind.DUPLICATE : Kind.REDUNDANT);
			if (index.role() != Role.NONE) {
				cautions.add("The index " + index.role().text() + ", so it cannot be dropped on its own.");
			}
		}
		if (unused.contains(index)) {
			kinds.add(Kind.UNUSED);
			if (cover == null) {
				final List<String> foreignKeys = supportedForeignKeys(index);
				if (!foreignKeys.isEmpty()) {
					cautions.add("Its leading keys are the columns of foreign key " + String.join(", ", foreignKeys)
							+ ". Without it, a delete or key change in the referenced table can scan this table.");
				}
				if (index.keys().stream().anyMatch(key -> key.column() == null)) {
					cautions.add("It has an expression, and the database can use the statistics of that expression "
							+ "without a read of the index.");
				}
			}
		}
		return kinds.isEmpty() ? null : new Candidate(index, kinds, cover, cautions);
	}

	// ------------------------------------------------------------------ unused

	private static String undecidedReason(final IndexUsageRead read, final IndexUsageOptions options) {
		if (read.usageUnavailable() != null) {
			return read.usageUnavailable();
		}
		final Duration required = options.minObservationPeriod();
		if (required.isZero()) {
			return null;
		}
		if (read.countersSince() == null) {
			return "The time from which the counters are complete is not known.";
		}
		final Duration observed = Duration.between(read.countersSince(), read.readAt());
		return observed.compareTo(required) >= 0 ? null
				: "The counters are known to be complete only for " + Math.max(0, observed.toDays())
						+ " day(s), which is less than minObservationPeriod " + required + ".";
	}

	/** No read was counted, and nothing but queries needs the index. */
	private boolean hasNoUse(final IndexInfo index) {
		return index.reads() != null && index.reads() == 0 && index.enforces() == null && index.role() == Role.NONE
				&& !(read.foreignKeysNeedIndex() && !supportedForeignKeys(index).isEmpty());
	}

	private boolean isObserved(final IndexInfo index) {
		if (undecidedReason != null) {
			return false;
		}
		final Instant notBefore = index.notBefore();
		return options.minObservationPeriod().isZero() || notBefore == null
				|| Duration.between(notBefore, read.readAt()).compareTo(options.minObservationPeriod()) >= 0;
	}

	private List<String> supportedForeignKeys(final IndexInfo index) {
		if (!index.prefixSearch() || index.condition() != null) {
			return List.of();
		}
		final List<String> names = new ArrayList<>();
		for (final ForeignKeyInfo foreignKey : read.foreignKeys()) {
			final int size = foreignKey.columns().size();
			if (size <= index.keys().size() && foreignKey.schema().equals(index.target().schema())
					&& foreignKey.table().equals(index.target().parent())) {
				final Set<String> leading = new HashSet<>();
				index.keys().subList(0, size).stream().map(Key::column).forEach(leading::add);
				if (leading.equals(new HashSet<>(foreignKey.columns()))) {
					names.add(foreignKey.name());
				}
			}
		}
		return names;
	}

	// ----------------------------------------------------------------- covered

	/**
	 * The index to keep instead, or {@code null}. It is never one that is covered
	 * itself, so following the report cannot remove both.
	 */
	private IndexInfo cover(final IndexInfo index, final List<IndexInfo> table) {
		return table.stream().filter(other -> replaces(other, index))
				.filter(other -> table.stream().noneMatch(third -> replaces(third, other)))
				.max(PREFERENCE).orElse(null);
	}

	/** Whether {@code other} is kept and {@code index} is not needed beside it. */
	private boolean replaces(final IndexInfo other, final IndexInfo index) {
		if (other == index || !serves(other, index)) {
			return false;
		}
		if (serves(index, other)) {
			return PREFERENCE.compare(other, index) > 0;
		}
		// An index that is read is not covered by an unused one: dropping both would
		// leave the queries without an index.
		return index.role() == Role.NONE && (!unused.contains(other) || unused.contains(index));
	}

	private static boolean isSame(final IndexInfo a, final IndexInfo b) {
		return serves(a, b) && serves(b, a);
	}

	/** Whether {@code a} can do everything that {@code b} does. */
	static boolean serves(final IndexInfo a, final IndexInfo b) {
		if (!a.comparable() || !b.comparable() || !a.method().equals(b.method())
				|| !java.util.Objects.equals(a.condition(), b.condition())) {
			return false;
		}
		final int size = b.keys().size();
		final boolean sameKeys = a.keys().equals(b.keys());
		if (!sameKeys && !(a.prefixSearch() && a.keys().size() > size && a.keys().subList(0, size).equals(b.keys()))) {
			return false;
		}
		if (b.enforces() != null && !(sameKeys && b.enforces().equals(a.enforces()))) {
			return false;
		}
		final Set<String> stored = new HashSet<>(a.included());
		a.keys().stream().map(Key::column).forEach(stored::add);
		return stored.containsAll(b.included());
	}
}
