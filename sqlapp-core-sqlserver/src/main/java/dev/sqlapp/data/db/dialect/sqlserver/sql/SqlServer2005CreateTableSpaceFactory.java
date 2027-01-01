/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerPrincipalNames.quote;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;

/** Lifecycle of empty ordinary filegroups; never creates or removes data files. */
public class SqlServer2005CreateTableSpaceFactory extends SimpleSqlFactory<TableSpace, SqlServerSqlBuilder> {
	protected boolean isCreate() { return true; }

	@Override
	public List<SqlOperation> createSql(TableSpace space) {
		final String database = quote(space.getCatalogName(), "filegroup database name");
		final String name = quote(space.getName(), "filegroup name");
		if ("PRIMARY".equalsIgnoreCase(space.getName()))
			throw new IllegalArgumentException("The PRIMARY filegroup cannot be created or removed separately");
		String type = space.getSpecifics().get("type");
		if (type != null && !"ROWS_FILEGROUP".equals(type) && !"FG".equals(type))
			throw new IllegalArgumentException("Only ordinary SQL Server ROWS_FILEGROUP filegroups are supported");
		if (space.getId() != null && type == null)
			throw new IllegalArgumentException("Unclassified filegroup metadata requires specifics.type=ROWS_FILEGROUP");
		String hasFiles = space.getSpecifics().get("has_files");
		if (type != null && hasFiles == null)
			throw new IllegalArgumentException("File presence is unknown; reread SQL Server filegroup metadata or explicitly confirm specifics.has_files=false");
		if (hasFiles != null && !"false".equalsIgnoreCase(hasFiles) && !"0".equals(hasFiles)
				|| !space.getTableSpaceFiles().isEmpty())
			throw new IllegalArgumentException("Data files must be managed explicitly; only empty SQL Server filegroups are supported");
		if (space.isDefault() || Boolean.TRUE.equals(space.getReadOnly()))
			throw new IllegalArgumentException("Default or read-only filegroups require separate state changes before empty-filegroup lifecycle operations");
		if (space.getOwnerName() != null || space.getLocation() != null || space.getRemarks() != null
				|| !Set.of("type", "has_files").containsAll(space.getSpecifics().keySet()))
			throw new IllegalArgumentException("SQL Server empty-filegroup lifecycle does not support owner, location, comments or additional options");
		var builder = createSqlBuilder()._add("ALTER DATABASE ")._add(database)
				._add(isCreate() ? " ADD FILEGROUP " : " REMOVE FILEGROUP ")._add(name);
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, space);
		return result;
	}
}
