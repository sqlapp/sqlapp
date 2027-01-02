package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Updates existing table statistics, with optional targets and sampling. */
public class SqlServerAnalyzeTableFactory extends AbstractAnalyzeTableFactory<SqlServerSqlBuilder> {
	private List<String> statisticsNames = List.of();
	private Sampling sampling = Sampling.serverDefault();
	private boolean noRecompute;

	/** Empty means all existing table statistics. Names are raw, not prequoted. */
	public List<String> getStatisticsNames() { return statisticsNames; }

	/** Copies the names; each selected statistic/index produces one operation. */
	public void setStatisticsNames(List<String> names) {
		Objects.requireNonNull(names, "statisticsNames");
		final var copy = List.copyOf(names);
		if (copy.stream().anyMatch(String::isBlank) || new HashSet<>(copy).size() != copy.size()) {
			throw new IllegalArgumentException("Statistics names must be nonblank and distinct.");
		}
		statisticsNames = copy;
	}

	public Sampling getSampling() { return sampling; }

	public void setSampling(Sampling sampling) {
		this.sampling = Objects.requireNonNull(sampling, "sampling");
	}

	public boolean isNoRecompute() { return noRecompute; }

	/**
	 * Adds NORECOMPUTE, which keeps the server from updating the statistics by
	 * itself. An update without it turns automatic updates on again.
	 */
	public void setNoRecompute(boolean noRecompute) { this.noRecompute = noRecompute; }

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (statisticsNames.isEmpty()) {
			return super.createSql(table);
		}
		final List<SqlOperation> result = new ArrayList<>();
		for (String name : statisticsNames) {
			final var builder = createSqlBuilder();
			addAnalyzeTable(table, builder, name);
			addSql(result, builder, SqlType.ANALYZE, table);
		}
		return result;
	}

	@Override
	protected void addAnalyzeTable(Table table, SqlServerSqlBuilder builder) {
		addAnalyzeTable(table, builder, null);
	}

	private void addAnalyzeTable(Table table, SqlServerSqlBuilder builder, String statistic) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("UPDATE STATISTICS requires a table name.");
		}
		builder._add("UPDATE STATISTICS").space();
		builder.name(table, getOptions().isDecorateSchemaName());
		if (statistic != null) {
			builder.space().name(statistic);
		}
		switch (sampling.mode()) {
		case DEFAULT -> { }
		case FULLSCAN -> builder._add(" WITH FULLSCAN");
		case RESAMPLE -> builder._add(" WITH RESAMPLE");
		case SAMPLE_PERCENT -> builder._add(" WITH SAMPLE ")._add(sampling.amount().toString())._add(" PERCENT");
		case SAMPLE_ROWS -> builder._add(" WITH SAMPLE ")._add(sampling.amount().toString())._add(" ROWS");
		}
		if (noRecompute) {
			builder._add(sampling.mode() == SamplingMode.DEFAULT ? " WITH NORECOMPUTE" : ", NORECOMPUTE");
		}
	}

	public enum SamplingMode { DEFAULT, FULLSCAN, SAMPLE_PERCENT, SAMPLE_ROWS, RESAMPLE }

	/** One sampling mode: amount is required only for SAMPLE, otherwise null. */
	public record Sampling(SamplingMode mode, Long amount) {
		public Sampling {
			Objects.requireNonNull(mode, "mode");
			if (mode == SamplingMode.SAMPLE_PERCENT || mode == SamplingMode.SAMPLE_ROWS) {
				if (amount == null || amount < 0) {
					throw new IllegalArgumentException("SAMPLE requires a nonnegative amount.");
				}
				if (mode == SamplingMode.SAMPLE_PERCENT && amount > 100) {
					throw new IllegalArgumentException("SAMPLE PERCENT must be between 0 and 100.");
				}

			} else if (amount != null) {
				throw new IllegalArgumentException("Only SAMPLE accepts an amount.");
			}
		}

		public static Sampling serverDefault() { return new Sampling(SamplingMode.DEFAULT, null); }
		public static Sampling fullScan() { return new Sampling(SamplingMode.FULLSCAN, null); }
		public static Sampling percent(int percent) { return new Sampling(SamplingMode.SAMPLE_PERCENT, (long) percent); }
		public static Sampling rows(long rows) { return new Sampling(SamplingMode.SAMPLE_ROWS, rows); }
		public static Sampling resample() { return new Sampling(SamplingMode.RESAMPLE, null); }
	}
}
