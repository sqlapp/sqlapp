/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.sql;

import dev.sqlapp.data.db.sql.CreateIndexFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/** Writes the fill factor of an SAP ASE index. */
public class SybaseCreateIndexFactory extends CreateIndexFactory {
	@Override
	public void addObjectDetail(final Index index, final Table table, final AbstractSqlBuilder<?> builder) {
		super.addObjectDetail(index, table, builder);
		if (index.getFillFactor() != null)
			builder.with().space()._add("FILLFACTOR = ")._add(index.getFillFactor());
	}
}
