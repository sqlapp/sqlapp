/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.OptionalLong;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2_200;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.AbstractStagingBulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkInsertMethod;
import dev.sqlapp.jdbc.bulk.BulkInsertResolver;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertOption;
import dev.sqlapp.jdbc.bulk.BulkUpsertPlan;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/**
 * H2 with a bulk upsert through a staging table, to run the phases of an import
 * on a real database. The flags imitate other products.
 */
final class StagingH2 extends H2_200 {

	private static final long serialVersionUID = 1L;

	static final String STAGING = "import_staging";

	boolean direct;
	boolean joins = true;
	/** Runs when the staged rows are about to be applied. */
	transient Runnable beforeApply = () -> {
	};

	StagingH2() {
		super(() -> null);
	}

	/** Another product, so that the bulk providers of H2 leave it alone. */
	@Override
	public String getProductName() {
		return "Staging H2";
	}

	/** Registered as a service for tests only. */
	public static final class Provider implements BulkUpsertProvider {
		@Override
		public boolean supports(final Dialect dialect) {
			return dialect instanceof StagingH2;
		}

		@Override
		public BulkUpsertExecutor create(final Dialect dialect) {
			return new Executor((StagingH2) dialect);
		}
	}

	private static final class Executor extends AbstractStagingBulkUpsertExecutor {
		private final StagingH2 settings;

		private Executor(final StagingH2 dialect) {
			super(dialect);
			this.settings = dialect;
		}

		@Override
		public boolean supportsCallerTransactionAtomicity() {
			return settings.joins;
		}

		@Override
		protected boolean supportsExistingStagingTable() {
			return true;
		}

		@Override
		protected void verifyExistingStaging(final Connection connection, final String target, final String staging)
				throws SQLException {
			if (name(target).equals(name(staging))) {
				throw new SQLException("The staging table is the target");
			}
		}

		@Override
		protected String stagingName(final BulkUpsertOption option) {
			return STAGING;
		}

		@Override
		protected String createStagingSql(final String staging, final String target, final List<Column> columns,
				final BulkUpsertOption option) {
			return "CREATE TABLE " + staging + " AS SELECT " + list(columns, "") + " FROM " + target + " WHERE 1 = 0";
		}

		@Override
		protected BulkOption stagingBulkOption(final BulkOption source) {
			return BulkOption.builder().keepIdentity(true).keepNulls(true).build();
		}

		@Override
		protected OptionalLong loadDirect(final Connection connection, final Table staging, final BulkOption option)
				throws SQLException {
			return settings.direct
					? OptionalLong.of(BulkInsertResolver.resolve(dialect, BulkInsertMethod.AUTO).execute(connection,
							staging, option))
					: OptionalLong.empty();
		}

		@Override
		protected long apply(final Connection connection, final Table table, final String target, final String staging,
				final BulkUpsertPlan plan) throws SQLException {
			settings.beforeApply.run();
			final StringBuilder sql = new StringBuilder("MERGE INTO ").append(target).append(" t USING ")
					.append(staging).append(" s ON (").append(pairs(plan.getKeyColumns(), " AND ")).append(')');
			if (plan.getOption().isUpdateWhenMatched()) {
				sql.append(" WHEN MATCHED THEN UPDATE SET ").append(pairs(plan.getUpdateColumns(), ", "));
			}
			if (plan.getOption().isInsertWhenNotMatched()) {
				sql.append(" WHEN NOT MATCHED THEN INSERT (").append(list(plan.getStagingColumns(), ""))
						.append(") VALUES (").append(list(plan.getStagingColumns(), "s.")).append(')');
			}
			try (var statement = connection.createStatement()) {
				return statement.executeUpdate(sql.toString());
			}
		}

		/** The tests use one schema, so the last identifier is enough. */
		private static String name(final String sql) {
			return sql.substring(sql.lastIndexOf('.') + 1).replace("\"", "");
		}

		private String pairs(final List<Column> columns, final String separator) {
			return columns.stream().map(c -> "t." + dialect.quote(c.getName()) + " = s." + dialect.quote(c.getName()))
					.collect(Collectors.joining(separator));
		}

		private String list(final List<Column> columns, final String prefix) {
			return columns.stream().map(c -> prefix + dialect.quote(c.getName())).collect(Collectors.joining(", "));
		}
	}
}
