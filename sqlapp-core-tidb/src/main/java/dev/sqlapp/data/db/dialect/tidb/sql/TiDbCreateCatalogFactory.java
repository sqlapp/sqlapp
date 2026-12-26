/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;

/** Creates global placement policies before schemas and their table references. */
public final class TiDbCreateCatalogFactory extends CreateCatalogFactory {
	@Override
	public List<SqlOperation> createSql(Catalog catalog) {
		List<SqlOperation> result = new ArrayList<>();
		for (var entry : catalog.getSpecifics().entrySet()) {
			if (!entry.getKey().startsWith(TiDB.PLACEMENT_POLICY_PREFIX)) continue;
			String name = entry.getKey().substring(TiDB.PLACEMENT_POLICY_PREFIX.length());
			if (name.isBlank() || entry.getValue() == null || entry.getValue().isBlank())
				throw new IllegalArgumentException("A TiDB placement policy requires a name and options");
			result.add(new SqlOperation("CREATE PLACEMENT POLICY " + getDialect().quoteIdentifier(name) + " "
					+ entry.getValue(), SqlType.CREATE, catalog));
		}
		result.addAll(super.createSql(catalog));
		return result;
	}
}
