/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.indexusage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReport.Candidate;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

class IndexUsageAnalysisTest {

	private static final Instant NOW = Instant.parse("2026-12-26T00:00:00Z");

	/** Index on table {@code s.t}; keys are separated by a comma. */
	private static final class Builder {
		private final String name;
		private final List<Key> keys;
		private String table = "t";
		private String method = "btree";
		private List<String> included = List.of();
		private String condition;
		private String enforces;
		private Role role = Role.NONE;
		private boolean usable = true;
		private Long size = 8192L;
		private Long reads = 5L;
		private Instant notBefore;

		private Builder(final String name, final String keys) {
			this.name = name;
			this.keys = Arrays.stream(keys.split(","))
					.map(key -> new Key(key.contains("(") ? null : key.split(" ")[0], key)).toList();
		}

		private IndexInfo build() {
			return new IndexInfo(new DiagnosticTarget(null, "s", "INDEX", table, name), method, true,
					"btree".equals(method), keys, included, condition, enforces, role, usable, size, reads, 1L, null,
					notBefore);
		}
	}

	private static Builder index(final String name, final String keys) {
		return new Builder(name, keys);
	}

	private static Builder unique(final String name, final String keys, final Role role) {
		final Builder builder = index(name, keys);
		builder.enforces = "UNIQUE";
		builder.role = role;
		return builder;
	}

	private static Builder reads(final Builder builder, final Long reads) {
		builder.reads = reads;
		return builder;
	}

	private static IndexUsageReport analyze(final Instant since, final String unavailable,
			final IndexUsageOptions options, final Builder... indexes) {
		return analyze(false, since, unavailable, options, indexes);
	}

	private static IndexUsageReport analyze(final boolean foreignKeysNeedIndex, final Instant since,
			final String unavailable, final IndexUsageOptions options, final Builder... indexes) {
		return IndexUsageAnalysis.analyze(
				new IndexUsageRead(Arrays.stream(indexes).map(Builder::build).toList(),
						List.of(new ForeignKeyInfo("s", "t", "fk", List.of("y", "x"))), foreignKeysNeedIndex, NOW, since, unavailable, false,
						null, List.of(), List.of()),
				options, "db", "1", "d");
	}

	private static List<String> candidates(final IndexUsageReport report) {
		return report.candidates().stream().map(IndexUsageAnalysisTest::text).sorted().toList();
	}

	private static String text(final Candidate candidate) {
		return candidate.index().target().name() + " " + candidate.kinds()
				+ (candidate.coveredBy() == null ? "" : " " + candidate.coveredBy().target().name());
	}

	private static List<String> candidates(final Builder... indexes) {
		return candidates(analyze(NOW.minus(Duration.ofDays(31)), null, IndexUsageOptions.DEFAULT, indexes));
	}

	@Test
	void oneOfSeveralEqualIndexesIsKept() {
		assertEquals(List.of("a [DUPLICATE] b", "c [DUPLICATE] b"),
				candidates(index("a", "x"), reads(index("b", "x"), 9L), index("c", "x")));
		assertEquals(List.of("b [DUPLICATE] a"), candidates(index("b", "x"), index("a", "x")), "the first name");
		assertEquals(List.of("u [DUPLICATE] p"),
				candidates(reads(unique("u", "x", Role.CONSTRAINT), 99L), unique("p", "x", Role.PRIMARY_KEY)));
	}

	@Test
	void differentIndexesAreNotCompared() {
		final Builder hash = index("hash", "x");
		hash.method = "hash";
		final Builder partial = index("partial", "x");
		partial.condition = "x > 0";
		final Builder other = index("other", "x");
		other.table = "t2";
		assertEquals(List.of(), candidates(index("a", "x"), hash, partial, other, index("desc", "x DESC")));
	}

	@Test
	void prefixIsRedundant() {
		assertEquals(List.of("a [REDUNDANT] c", "b [REDUNDANT] c"),
				candidates(index("a", "x"), index("b", "x,y"), index("c", "x,y,z")), "the kept index is named");
		assertEquals(List.of(), candidates(index("a", "y"), index("b", "x,y")), "not leading");
		assertEquals(List.of("a [REDUNDANT] p"), candidates(index("a", "x"), unique("p", "x", Role.PRIMARY_KEY)));
		assertEquals(List.of(), candidates(unique("u", "x", Role.NONE), index("b", "x,y")), "enforces a rule");
		final Builder gin = index("a", "x");
		gin.method = "gin";
		final Builder wide = index("b", "x,y");
		wide.method = "gin";
		assertEquals(List.of(), candidates(gin, wide));
	}

	@Test
	void includedColumnsMustBeStored() {
		final Builder a = index("a", "x");
		a.included = List.of("y");
		assertEquals(List.of(), candidates(a, index("b", "x,z")));
		assertEquals(List.of("a [REDUNDANT] b"), candidates(a, index("b", "x,y")));
		final Builder c = index("c", "x");
		c.included = List.of("z", "y");
		final Builder d = index("d", "x");
		d.included = List.of("y", "z");
		assertEquals(List.of("a [REDUNDANT] c", "d [DUPLICATE] c"), candidates(a, c, d));
	}

	@Test
	void unused() {
		assertEquals(List.of("a [UNUSED]"), candidates(reads(index("a", "x"), 0L), reads(index("n", "z"), null),
				reads(unique("u", "y", Role.NONE), 0L), reads(unique("p", "q", Role.PRIMARY_KEY), 0L)));
	}

	@Test
	void aUsedIndexIsNotCoveredByAnUnusedOne() {
		assertEquals(List.of("b [UNUSED]"), candidates(index("a", "x"), reads(index("b", "x,y"), 0L)));
		assertEquals(List.of("a [REDUNDANT, UNUSED] b", "b [UNUSED]"),
				candidates(reads(index("a", "x"), 0L), reads(index("b", "x,y"), 0L)));
		assertEquals(List.of("a [REDUNDANT] c", "b [REDUNDANT, UNUSED] c"),
				candidates(index("a", "x"), reads(index("b", "x,y"), 0L), index("c", "x,y,z")));
	}

	@Test
	void unusedNeedsAnObservedPeriod() {
		final Builder a = reads(index("a", "x"), 0L);
		for (final Instant since : new Instant[] { null, NOW.minus(Duration.ofDays(29)) }) {
			final IndexUsageReport report = analyze(since, null, IndexUsageOptions.DEFAULT, a);
			assertTrue(report.candidates().isEmpty());
			assertEquals(1, report.undecided().size());
			assertNotNull(report.usageUndecided());
		}
		assertNull(analyze(NOW.minus(Duration.ofDays(30)), null, IndexUsageOptions.DEFAULT, a).usageUndecided());
		assertEquals("denied", analyze(NOW.minus(Duration.ofDays(99)), "denied", IndexUsageOptions.DEFAULT,
				reads(index("a", "x"), null)).usageUndecided());
		final IndexUsageOptions now = new IndexUsageOptions(List.of(), List.of(), Duration.ZERO,
				IndexUsageOptions.DEFAULT_STATEMENT_TIMEOUT);
		assertEquals(1, analyze(null, null, now, a).candidates().size());
		final Builder young = reads(index("young", "z"), 0L);
		young.notBefore = NOW.minus(Duration.ofDays(2));
		final IndexUsageReport report = analyze(NOW.minus(Duration.ofDays(99)), null, IndexUsageOptions.DEFAULT, a,
				young);
		assertEquals(List.of("a [UNUSED]"), candidates(report));
		assertEquals("young", report.undecided().getFirst().target().name());
	}

	@Test
	void cautions() {
		final Instant since = NOW.minus(Duration.ofDays(99));
		final IndexUsageReport report = analyze(since, null, IndexUsageOptions.DEFAULT,
				reads(index("supports", "x,y,z"), 0L), reads(index("partly", "x,z"), 0L),
				reads(index("expression", "lower(z)"), 0L));
		for (final Candidate candidate : report.candidates()) {
			final String cautions = String.join(" ", candidate.cautions());
			assertEquals("supports".equals(candidate.index().target().name()), cautions.contains("foreign key fk"));
			assertEquals("expression".equals(candidate.index().target().name()), cautions.contains("expression"));
		}
		final Candidate constraint = analyze(since, null, IndexUsageOptions.DEFAULT,
				unique("u", "x", Role.CONSTRAINT), unique("p", "x", Role.PRIMARY_KEY)).candidates().getFirst();
		assertTrue(constraint.cautions().getFirst().contains("belongs to a constraint"));
	}

	@Test
	void anIndexThatAForeignKeyNeedsIsNotUnused() {
		final IndexUsageReport report = analyze(true, NOW.minus(Duration.ofDays(99)), null, IndexUsageOptions.DEFAULT,
				reads(index("short", "x,y"), 0L), reads(index("long", "x,y,z"), 0L), reads(index("other", "z"), 0L));
		assertEquals(List.of("other [UNUSED]", "short [REDUNDANT] long"), candidates(report));
		assertTrue(analyze(true, NOW, null, IndexUsageOptions.DEFAULT, reads(index("only", "x,y"), 0L)).undecided()
				.isEmpty());
	}

	@Test
	void scopeUnusableAndOrder() {
		final Builder broken = index("broken", "x");
		broken.usable = false;
		final Builder large = reads(index("large", "z"), 0L);
		large.size = 1L << 30;
		final IndexUsageOptions options = new IndexUsageOptions(List.of("s", "typo"), List.of("s.t.b*"),
				Duration.ofDays(30), Duration.ofSeconds(1));
		final IndexUsageReport report = analyze(NOW.minus(Duration.ofDays(99)), null, options, index("a", "x"),
				index("b2", "x,y"), broken, large);
		assertEquals(List.of("large [UNUSED]", "a [REDUNDANT] b2"),
				report.candidates().stream().map(IndexUsageAnalysisTest::text).toList(),
				"an excluded index still covers another one");
		assertEquals(2, report.checkedIndexes());
		assertEquals(0, report.unusableIndexes());
		assertEquals(List.of("typo"), report.unmatchedPatterns());
		assertEquals(1, analyze(NOW, null, IndexUsageOptions.DEFAULT, index("a", "x"), broken).unusableIndexes());
	}

	@Test
	void invalidOptions() {
		assertThrows(DiagnosticConfigurationException.class, () -> new IndexUsageOptions(List.of(" "), List.of(),
				Duration.ZERO, Duration.ofSeconds(1)));
		assertThrows(DiagnosticConfigurationException.class, () -> new IndexUsageOptions(List.of(), List.of(),
				Duration.ofDays(-1), Duration.ofSeconds(1)));
		assertThrows(DiagnosticConfigurationException.class,
				() -> new IndexUsageOptions(List.of(), List.of(), Duration.ZERO, Duration.ZERO));
		assertFalse(IndexUsageOptions.DEFAULT.minObservationPeriod().isZero());
	}
}
