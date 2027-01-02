/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.User;

/**
 * Users without a password, as metadata gives them, are left out and must
 * already exist.
 */
public class H2CreateCatalogFactory extends CreateCatalogFactory {
	@Override
	protected void addCreateDbObjectCollection(String propertyName, AbstractDbObjectCollection<?> sc,
			List<SqlOperation> sqlList) {
		if (!"users".equals(propertyName)) {
			super.addCreateDbObjectCollection(propertyName, sc, sqlList);
			return;
		}
		for (Object object : sc) {
			if (object instanceof User user && user.getPassword() != null)
				sqlList.addAll(getSqlFactoryRegistry().createSql(user, SqlType.CREATE));
		}
	}
}
