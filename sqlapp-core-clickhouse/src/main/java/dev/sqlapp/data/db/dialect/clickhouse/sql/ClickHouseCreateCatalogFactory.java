/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.clickhouse.ClickHouseDefaultRoles;
import dev.sqlapp.data.db.sql.CreateCatalogFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.data.schemas.User;

/** Restores memberships before selecting defaults, once for each modeled user. */
public class ClickHouseCreateCatalogFactory extends CreateCatalogFactory {
	@Override
	public List<SqlOperation> createSql(Catalog catalog) {
		List<SqlOperation> result = super.createSql(catalog);
		for (User user : catalog.getUsers()) {
			var selection = ClickHouseDefaultRoles.get(user).orElseGet(() -> new ClickHouseDefaultRoles(false,
					catalog.getRoleMembers().stream().filter(m -> user.getName().equals(m.getGranteeName()) && m.isDefault())
							.map(RoleMember::getMemberRoleName).toList()));
			result.add(new SqlOperation(ClickHouseDefaultRoleSql.sql(getDialect(), user, selection), SqlType.ALTER, user));
		}
		return result;
	}

	@Override
	protected void addCreateDbObjectCollection(String propertyName, AbstractDbObjectCollection<?> objects, List<SqlOperation> result) {
		if (SchemaObjectProperties.ROLE_MEMBERS.getLabel().equals(propertyName)) {
			for (var object : objects) {
				RoleMember member = (RoleMember) object;
				if (member.isDefault() && objects.getAncestor(Catalog.class).getUsers().get(member.getGranteeName()) == null)
					throw new IllegalArgumentException("Default-role membership requires the complete grantee User in the Catalog");
				result.addAll(getSqlFactoryRegistry().createSql(member.clone().setDefault(false), SqlType.GRANT));
			}
		} else if (SchemaObjectProperties.USERS.getLabel().equals(propertyName)) {
			for (var object : objects) {
				User user = ((User) object).clone();
				user.getSpecifics().remove(ClickHouseDefaultRoles.SPECIFICS_KEY);
				result.addAll(getSqlFactoryRegistry().createSql(user, SqlType.CREATE));
			}
		} else
			super.addCreateDbObjectCollection(propertyName, objects, result);
	}
}
