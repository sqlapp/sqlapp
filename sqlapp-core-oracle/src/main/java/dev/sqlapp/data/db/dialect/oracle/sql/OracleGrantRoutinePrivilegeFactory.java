package dev.sqlapp.data.db.dialect.oracle.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/** Oracle grants address a standalone routine or a whole package, without a signature. */
public class OracleGrantRoutinePrivilegeFactory extends SimpleSqlFactory<RoutinePrivilege, OracleSqlBuilder> {

	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(RoutinePrivilege privilege) {
		String action = privilege.getPrivilege() == null ? "EXECUTE"
				: privilege.getPrivilege().toUpperCase(Locale.ROOT);
		if (!List.of("EXECUTE", "DEBUG").contains(action))
			throw new IllegalArgumentException("Oracle routine privilege must be EXECUTE or DEBUG");
		if (privilege.getState() != null
				&& privilege.getState() != (isGrant() ? PrivilegeState.Grant : PrivilegeState.Revoke))
			throw new IllegalArgumentException("Routine privilege state conflicts with requested GRANT/REVOKE");
		String name = privilege.getObjectName();
		String grantee = privilege.getGranteeName();
		if (name == null || name.isBlank() || grantee == null || grantee.isBlank())
			throw new IllegalArgumentException("Oracle routine privilege requires objectName and granteeName");
		if (privilege.getSpecificName() != null && !privilege.getSpecificName().equals(name))
			throw new IllegalArgumentException("Oracle routine privileges address a whole object, without a signature");
		OracleSqlBuilder builder = createSqlBuilder();
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(action)._add(" ON ");
		if (getOptions().isDecorateSchemaName() && privilege.getSchemaName() != null)
			builder._add(quote(privilege.getSchemaName()))._add(".");
		builder._add(quote(name))._add(isGrant() ? " TO " : " FROM ");
		builder._add("PUBLIC".equals(grantee) ? "PUBLIC" : quote(grantee));
		if (isGrant() && privilege.isGrantable())
			builder._add(" WITH GRANT OPTION");
		List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, privilege);
		return result;
	}

	private static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}
}
