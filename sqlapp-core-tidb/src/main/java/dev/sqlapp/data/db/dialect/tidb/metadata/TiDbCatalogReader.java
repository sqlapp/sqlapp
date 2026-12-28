/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlCatalog800Reader;
import dev.sqlapp.data.db.metadata.RoutinePrivilegeReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.SettingReader;

/**
 * MySQL 8.0 catalog reader adjusted for TiDB.
 * <p>
 * TiDB has no {@code performance_schema.global_variables}, so settings are read
 * from {@code information_schema.VARIABLES_INFO}, and no stored routines, so
 * no routine privileges are read.
 */
public class TiDbCatalogReader extends MySqlCatalog800Reader {
	@Override
	protected void setMetadataDetail(java.sql.Connection connection, dev.sqlapp.data.schemas.Catalog catalog)
			throws java.sql.SQLException {
		super.setMetadataDetail(connection, catalog);
		if (!((dev.sqlapp.data.db.dialect.tidb.TiDb75) getDialect()).isReadExtendedTableOptions()) return;
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT * FROM information_schema.PLACEMENT_POLICIES")) {
			java.util.Set<String> available = new java.util.HashSet<>();
			for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++)
				available.add(rows.getMetaData().getColumnLabel(i).toUpperCase(java.util.Locale.ROOT));
			while (rows.next()) {
				String name = rows.getString("POLICY_NAME");
				java.util.List<String> options = new java.util.ArrayList<>();
				for (String key : java.util.List.of("PRIMARY_REGION", "REGIONS", "FOLLOWERS", "VOTERS", "LEARNERS",
						"SCHEDULE", "CONSTRAINTS", "LEADER_CONSTRAINTS", "FOLLOWER_CONSTRAINTS", "VOTER_CONSTRAINTS",
						"LEARNER_CONSTRAINTS", "SURVIVAL_PREFERENCES")) {
					if (!available.contains(key)) continue;
					String value = rows.getString(key);
					if (value == null || value.isEmpty() || "0".equals(value)) continue;
					String literal = java.util.Set.of("FOLLOWERS", "VOTERS", "LEARNERS").contains(key)
							? new java.math.BigInteger(value).toString() : getDialect().createSqlBuilder().sqlChar(value).toString();
					options.add(key + "=" + literal);
				}
				if (options.isEmpty()) throw new java.sql.SQLException("Cannot reconstruct TiDB placement policy " + name);
				catalog.getSpecifics().put(dev.sqlapp.data.db.dialect.tidb.TiDB.PLACEMENT_POLICY_PREFIX + name,
						String.join(" ", options));
			}
		}
	}
	/**
	 * Creates the reader.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbCatalogReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new TiDbSchemaReader(getDialect());
	}

	@Override
	protected SettingReader newSettingReader() {
		return new TiDbSettingReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.UserReader newUserReader() {
		return new TiDbUserReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.ObjectPrivilegeReader newObjectPrivilegeReader() {
		return new TiDbObjectPrivilegeReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.ColumnPrivilegeReader newColumnPrivilegeReader() {
		return getDialect() instanceof dev.sqlapp.data.db.dialect.tidb.TiDb856
				? new TiDbColumnPrivilegeReader(getDialect()) : null;
	}

	@Override
	protected dev.sqlapp.data.db.metadata.UserPrivilegeReader newUserPrivilegeReader() {
		return new TiDbUserPrivilegeReader(getDialect());
	}

	@Override
	protected RoutinePrivilegeReader newRoutinePrivilegeReader() {
		return null;
	}
}
