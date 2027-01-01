/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** SQL Server 2005+ index reorganization; never escalates to a rebuild. */
public class SqlServerOptimizeTableFactory extends AbstractOptimizeTableFactory<SqlServerSqlBuilder> {
	private List<String> indexNames = List.of();
	private Boolean lobCompaction;

	/** Empty selects ALL; names are raw identifiers, not SQL fragments. */
	public List<String> getIndexNames() { return indexNames; }

	/** Copies the selection. Each selected index produces one operation. */
	public void setIndexNames(List<String> names) {
		final var copy = List.copyOf(Objects.requireNonNull(names, "indexNames"));
		if (copy.stream().anyMatch(String::isBlank) || new HashSet<>(copy).size() != copy.size())
			throw new IllegalArgumentException("Index names must be nonblank and distinct.");
		indexNames = copy;
	}

	/** Null omits the option and uses the server default (ON). */
	public Boolean getLobCompaction() { return lobCompaction; }

	public void setLobCompaction(Boolean lobCompaction) { this.lobCompaction = lobCompaction; }

	@Override
	public List<SqlOperation> createSql(Table table) {
		if (indexNames.isEmpty())
			return super.createSql(table);
		final List<SqlOperation> result = new ArrayList<>();
		for (String name : indexNames) {
			final var builder = createSqlBuilder();
			addReorganize(table, builder, name);
			addSql(result, builder, SqlType.OPTIMIZE, table);
		}
		return result;
	}

	@Override
	protected void addTableCommand(Table table, SqlServerSqlBuilder builder) {
		addReorganize(table, builder, null);
	}

	private void addReorganize(Table table, SqlServerSqlBuilder builder, String index) {
		if (table == null || table.getName() == null || table.getName().isBlank())
			throw new IllegalArgumentException("ALTER INDEX REORGANIZE requires a table name.");
		builder.setForceQuoteNames(true);
		builder._add("ALTER INDEX ");
		if (index == null)
			builder._add("ALL");
		else
			builder._add(getDialect().quoteIdentifier(index));
		builder._add(" ON ").name(table, getOptions().isDecorateSchemaName())._add(" REORGANIZE");
		if (lobCompaction != null)
			builder._add(Boolean.TRUE.equals(lobCompaction) ? " WITH (LOB_COMPACTION = ON)" : " WITH (LOB_COMPACTION = OFF)");
	}
}
