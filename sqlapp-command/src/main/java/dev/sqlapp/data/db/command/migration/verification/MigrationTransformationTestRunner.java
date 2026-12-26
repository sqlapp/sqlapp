/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.verification;

import java.sql.Connection;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.migration.MigrationTransformationTestDefinition;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.SqlParser;

/**
 * Runs transformation queries against small inline fixtures without
 * materializing a model.
 */
public final class MigrationTransformationTestRunner {

	private MigrationTransformationTestRunner() {
	}

	public static List<MigrationTransformationTestResult> run(final Connection connection,
			final List<MigrationTransformationTestDefinition> tests) throws SQLException {
		return run(connection, tests, parameters -> {
		});
	}

	/** Runs model fixtures with the executor's native parameter encoding. */
	public static List<MigrationTransformationTestResult> run(final Connection connection,
			final List<MigrationTransformationTestDefinition> tests,
			final java.util.function.Consumer<dev.sqlapp.jdbc.sql.SqlParameterCollection> prepareParameters)
			throws SQLException {
		java.util.Objects.requireNonNull(prepareParameters, "prepareParameters");
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		final List<MigrationTransformationTestResult> results = new ArrayList<>();
		for (final MigrationTransformationTestDefinition test : tests) {
			final ParametersContext context = new ParametersContext();
			context.putAll(test.parameters());
			final List<List<String>> actual = new ArrayList<>();
			new JdbcQueryHandler(SqlParser.getInstance().parse(dialect, test.sql()), new ResultSetNextHandler() {
				@Override
				public void handleResultSetNext(final ExResultSet rs) throws SQLException {
					final ResultSetMetaData metadata = rs.getNativeObject().getMetaData();
					final List<String> row = new ArrayList<>(metadata.getColumnCount());
					for (int i = 1; i <= metadata.getColumnCount(); i++) {
						row.add(canonical(rs.getObject(i)));
					}
					actual.add(Collections.unmodifiableList(row));
				}
			}) {
				@Override
				protected java.sql.PreparedStatement createStatement(Connection target,
						dev.sqlapp.jdbc.sql.SqlParameterCollection parameters, Integer limit) throws SQLException {
					prepareParameters.accept(parameters);
					return super.createStatement(target, parameters, limit);
				}
			}.execute(connection, context);
			final List<List<String>> expected = new ArrayList<>(test.expectedRows());
			if (!test.ordered()) {
				final Comparator<List<String>> comparator = Comparator
						.comparing(MigrationTransformationTestRunner::key);
				expected.sort(comparator);
				actual.sort(comparator);
			}
			results.add(new MigrationTransformationTestResult(test.id(), expected.equals(actual), expected, actual));
		}
		return List.copyOf(results);
	}

	private static String canonical(final Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof TemporalAccessor) {
			return value.toString();
		}
		return String.valueOf(value);
	}

	private static String key(final List<String> row) {
		return row.stream().map(value -> value == null ? "<null>" : value.length() + ":" + value).reduce("",
				(left, right) -> left + "|" + right);
	}
}
