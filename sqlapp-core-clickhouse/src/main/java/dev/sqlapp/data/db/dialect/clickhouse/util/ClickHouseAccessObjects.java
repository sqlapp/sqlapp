/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.util;

import java.util.Set;
import dev.sqlapp.data.schemas.ObjectPrivilege;

/** Native privileges whose ON target is one access object, not database.table. */
public final class ClickHouseAccessObjects {
	private static final Set<String> TYPES = Set.of("TABLE ENGINE", "NAMED COLLECTION", "NAMED COLLECTION ADMIN",
			"CREATE NAMED COLLECTION", "ALTER NAMED COLLECTION", "DROP NAMED COLLECTION",
			"SHOW NAMED COLLECTIONS", "SHOW NAMED COLLECTIONS SECRETS");
	private ClickHouseAccessObjects() { }

	public static boolean supports(String privilege) {
		return privilege != null && TYPES.contains(privilege.toUpperCase(java.util.Locale.ROOT));
	}

	/** Maps a native catalog target; an empty value denotes the all-target scope. */
	public static void setTarget(ObjectPrivilege privilege, String target) {
		if (target != null && target.isEmpty()) target = null;
		privilege.setSchemaName(null).setObjectName(target);
		privilege.getSpecifics().put("clickhouse.database_wildcard", "1");
		privilege.getSpecifics().put("clickhouse.table_wildcard", target == null ? "1" : "0");
		if (target != null)
			privilege.getSpecifics().put("clickhouse.access_object", target);
		else privilege.getSpecifics().remove("clickhouse.access_object");
	}
}
