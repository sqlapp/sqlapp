/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaFunctionKind;
import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.PrivilegeState;
import dev.sqlapp.data.schemas.RoutinePrivilege;

/**
 * Vertica grants on tables, views, sequences, schemas, resource pools and routines.
 * Vertica records the connected user as the grantor and has no clause to name another.
 */
public final class VerticaPrivilegeFactories {
	private static final Set<String> RELATION = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "REFERENCES", "TRUNCATE",
			"ALTER", "DROP");
	private static final Set<String> SEQUENCE = Set.of("SELECT", "ALTER", "DROP");
	private static final Set<String> SCHEMA = Set.of("USAGE", "CREATE", "SELECT", "INSERT", "UPDATE", "DELETE",
			"REFERENCES", "TRUNCATE", "ALTER", "DROP", "EXECUTE");
	private static final Pattern ARGUMENTS = Pattern
			.compile("(?:\"(?:[^\"]|\"\")*\"|[\\p{L}\\p{N}_$ ,]|\\( *\\d+ *(?:, *\\d+ *)?\\))*");

	private VerticaPrivilegeFactories() {
	}

	private static String name(final String value, final String label) {
		if (value == null || value.isBlank() || value.indexOf('\0') >= 0) {
			throw new IllegalArgumentException("Vertica privilege requires the " + label);
		}
		return "\"" + value.replace("\"", "\"\"") + "\"";
	}

	private static String qualified(final String schema, final String object) {
		return (schema == null ? "" : name(schema, "schema name") + ".") + name(object, "object name");
	}

	private static String target(final ObjectPrivilege value, final String privilege) {
		final String type = value.getSpecifics().get("object_type");
		final Set<String> allowed;
		final String target;
		switch (type == null ? "TABLE" : type.toUpperCase(Locale.ROOT)) {
		case "TABLE", "VIEW" -> {
			allowed = RELATION;
			target = qualified(value.getSchemaName(), value.getObjectName());
		}
		case "SEQUENCE" -> {
			allowed = SEQUENCE;
			target = "SEQUENCE " + qualified(value.getSchemaName(), value.getObjectName());
		}
		case "SCHEMA" -> {
			allowed = SCHEMA;
			target = "SCHEMA " + name(value.getObjectName(), "schema name");
		}
		case "RESOURCEPOOL" -> {
			allowed = Set.of("USAGE");
			target = "RESOURCE POOL " + name(value.getObjectName(), "resource pool name");
		}
		default -> throw new IllegalArgumentException("Vertica privileges on " + type + " are not generated");
		}
		if (!allowed.contains(privilege)) {
			throw new IllegalArgumentException("Unsupported Vertica privilege: " + privilege + " on " + target);
		}
		return target;
	}

	/** The specific name is the signature, for example {@code f(INT, VARCHAR)}. */
	private static String target(final RoutinePrivilege value, final String privilege) {
		if (!"EXECUTE".equals(privilege)) {
			throw new IllegalArgumentException("Unsupported Vertica routine privilege: " + privilege);
		}
		final String object = name(value.getObjectName(), "routine name");
		final String signature = value.getSpecificName();
		final String start = value.getObjectName() + "(";
		if (signature == null || !signature.startsWith(start) || !signature.endsWith(")")) {
			throw new IllegalArgumentException("Vertica identifies a routine by its argument types. Set specificName to "
					+ start + "types), but it is " + signature);
		}
		String arguments = signature.substring(start.length(), signature.length() - 1).trim();
		if (!ARGUMENTS.matcher(arguments).matches()) {
			throw new IllegalArgumentException("Invalid Vertica routine signature: " + signature);
		}
		if ("Any".equalsIgnoreCase(arguments)) {
			arguments = "";
		}
		final String type = value.getSpecifics().get("PROCEDURE_TYPE");
		final String keyword;
		if (type != null && type.toUpperCase(Locale.ROOT).endsWith("PROCEDURE")) {
			keyword = "PROCEDURE";
		} else {
			final var function = new Function(value.getObjectName());
			if (type != null) {
				function.getSpecifics().put("PROCEDURE_TYPE", type);
			}
			keyword = VerticaFunctionKind.of(function).dropKeyword();
		}
		return keyword + " " + (value.getSchemaName() == null ? "" : name(value.getSchemaName(), "schema name") + ".")
				+ object + "(" + arguments + ")";
	}

	private static String keyword(final String privilege) {
		return privilege == null ? "" : privilege.trim().toUpperCase(Locale.ROOT);
	}

	private static List<SqlOperation> operation(final DbObject<?> source, final String privilege, final String target,
			final String grantee, final PrivilegeState state, final boolean grantable, final boolean grant) {
		if (state != null && state != PrivilegeState.Grant) {
			throw new IllegalArgumentException("Vertica has only granted privileges, not " + state);
		}
		final boolean toPublic = "public".equalsIgnoreCase(grantee);
		if (grant && grantable && toPublic) {
			throw new IllegalArgumentException("Vertica does not accept WITH GRANT OPTION for PUBLIC");
		}
		final String sql = (grant ? "GRANT " : "REVOKE ") + privilege + " ON " + target + (grant ? " TO " : " FROM ")
				+ (toPublic ? "PUBLIC" : name(grantee, "grantee name"))
				+ (grant && grantable ? " WITH GRANT OPTION" : "");
		return List.of(new SqlOperation(sql, grant ? SqlType.GRANT : SqlType.REVOKE, source));
	}

	private static List<SqlOperation> operation(final ObjectPrivilege value, final boolean grant) {
		final String privilege = keyword(value.getPrivilege());
		return operation(value, privilege, target(value, privilege), value.getGranteeName(), value.getState(),
				value.isGrantable(), grant);
	}

	private static List<SqlOperation> operation(final RoutinePrivilege value, final boolean grant) {
		final String privilege = keyword(value.getPrivilege());
		return operation(value, privilege, target(value, privilege), value.getGranteeName(), value.getState(),
				value.isGrantable(), grant);
	}

	public static class GrantObject extends SimpleSqlFactory<ObjectPrivilege, VerticaSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ObjectPrivilege value) {
			return operation(value, true);
		}
	}

	public static class RevokeObject extends SimpleSqlFactory<ObjectPrivilege, VerticaSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final ObjectPrivilege value) {
			return operation(value, false);
		}
	}

	public static class GrantRoutine extends SimpleSqlFactory<RoutinePrivilege, VerticaSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final RoutinePrivilege value) {
			return operation(value, true);
		}
	}

	public static class RevokeRoutine extends SimpleSqlFactory<RoutinePrivilege, VerticaSqlBuilder> {
		@Override
		public List<SqlOperation> createSql(final RoutinePrivilege value) {
			return operation(value, false);
		}
	}
}
