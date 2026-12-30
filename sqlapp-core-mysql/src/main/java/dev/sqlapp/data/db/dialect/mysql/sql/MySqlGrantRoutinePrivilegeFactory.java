/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/**
 * Native routine GRANT with an explicit object kind and complete account
 * identity.
 */
public class MySqlGrantRoutinePrivilegeFactory extends SimpleSqlFactory<RoutinePrivilege, MySqlSqlBuilder> {
	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(RoutinePrivilege obj) {
		String kind = obj.getSpecifics().get("ROUTINE_KIND");
		String privilege = obj.getPrivilege();
		if (!supportsRoutineKind(kind))
			throw new IllegalArgumentException("MySQL routine privilege requires ROUTINE_KIND=FUNCTION or PROCEDURE");
		if (privilege == null
				|| !Set.of("EXECUTE", "ALTER ROUTINE", "GRANT OPTION").contains(privilege.toUpperCase(Locale.ROOT)))
			throw new IllegalArgumentException(
					"MySQL routine privilege requires EXECUTE, ALTER ROUTINE or GRANT OPTION");
		if (obj.getObjectName() == null || obj.getObjectName().isBlank() || obj.getSchemaName() == null
				|| obj.getSchemaName().isBlank())
			throw new IllegalArgumentException("MySQL routine privilege requires its schema and routine name");
		if (obj.getState() != null && obj.getState() != (isGrant() ? PrivilegeState.Grant : PrivilegeState.Revoke))
			throw new IllegalArgumentException("Routine privilege state conflicts with requested GRANT/REVOKE");
		String account = granteeSql(obj);
		MySqlSqlBuilder builder = createSqlBuilder();
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(privilege.toUpperCase(Locale.ROOT));
		builder._add(" ON ")._add(kind.toUpperCase(Locale.ROOT)).space();
		builder._add("`")._add(obj.getSchemaName().replace("`", "``"))._add("`.`")
				._add(obj.getObjectName().replace("`", "``"))._add("`");
		builder._add(isGrant() ? " TO " : " FROM ")._add(account);
		if (isGrant() && obj.isGrantable())
			builder._add(" WITH GRANT OPTION");
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, obj);
		return result;
	}

	/** Derived products may add routine object kinds without duplicating grant validation. */
	protected boolean supportsRoutineKind(String kind) {
		return kind != null && Set.of("FUNCTION", "PROCEDURE").contains(kind.toUpperCase(Locale.ROOT));
	}

	/** Account syntax can differ for a derived product's roles. */
	protected String granteeSql(RoutinePrivilege obj) {
		return MySqlAccount.sql(obj.getGranteeName());
	}
}
