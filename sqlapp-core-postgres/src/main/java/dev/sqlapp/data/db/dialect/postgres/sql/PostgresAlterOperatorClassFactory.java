/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.MEMBER_TYPES;
import static dev.sqlapp.data.db.dialect.postgres.metadata.Postgres83OperatorClassReader.STORAGE_TYPE;
import static dev.sqlapp.util.CommonUtils.list;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.FunctionFamily;
import dev.sqlapp.data.schemas.OperatorClass;
import dev.sqlapp.data.schemas.OperatorFamily;

/**
 * Changes an operator class. ALTER OPERATOR CLASS cannot change the members, so new
 * members are added to the operator family, which keeps the indexes, and any other
 * change drops the class and creates it again. The server refuses that while an
 * index uses the class.
 */
public class PostgresAlterOperatorClassFactory extends PostgresCreateOperatorClassFactory {

	@Override
	public List<SqlOperation> createSql(OperatorClass obj) {
		throw new UnsupportedOperationException("Operator class ALTER requires original.diff(target)");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		OperatorClass original = (OperatorClass) difference.getOriginal();
		OperatorClass target = (OperatorClass) difference.getTarget();
		List<String> before = members(original);
		List<String> after = members(target);
		List<SqlOperation> result = list();
		if (!header(original).equals(header(target)) || !after.containsAll(before)) {
			replace(original, target, result);
		} else if (after.size() > before.size()) {
			List<String> added = list();
			boolean ownTypes = true;
			String types = inputTypes(target);
			for (OperatorFamily member : target.getOperatorFamilies()) {
				if (!before.contains(operator(target, member, member.getSpecifics().get(MEMBER_TYPES)))) {
					ownTypes &= member.getSpecifics().get(MEMBER_TYPES) == null;
					added.add(operator(target, member, types));
				}
			}
			for (FunctionFamily member : target.getFunctionFamilies()) {
				if (!before.contains(function(target, member, member.getSpecifics().get(MEMBER_TYPES)))) {
					ownTypes &= member.getSpecifics().get(MEMBER_TYPES) == null;
					added.add(function(target, member, types));
				}
			}
			if (ownTypes) {
				PostgresSqlBuilder builder = createSqlBuilder();
				builder._add(alterFamily(target))._add(" ADD ")._add(String.join(", ", added));
				addSql(result, builder, SqlType.ALTER, target);
			} else {
				// In a family with other classes, a member of other types would not belong to this class.
				replace(original, target, result);
			}
		}
		return result;
	}

	private void replace(OperatorClass original, OperatorClass target, List<SqlOperation> result) {
		result.addAll(getSqlFactoryRegistry().createSql(original, SqlType.DROP));
		if (!original.getOperatorFamilies().isEmpty() || !original.getFunctionFamilies().isEmpty()) {
			PostgresSqlBuilder builder = createSqlBuilder();
			builder._add(dropRemainingMembers(original));
			addSql(result, builder, SqlType.DROP, original);
		}
		result.addAll(getSqlFactoryRegistry().createSql(target, SqlType.CREATE));
	}

	private String header(OperatorClass obj) {
		PostgresSqlBuilder builder = createSqlBuilder();
		addHeader(obj, builder);
		return builder + " STORAGE " + Objects.toString(obj.getSpecifics().get(STORAGE_TYPE), "");
	}

	private String alterFamily(OperatorClass obj) {
		PostgresSqlBuilder builder = createSqlBuilder();
		builder._add("ALTER OPERATOR FAMILY ");
		addFamilyName(obj, builder);
		builder._add(" USING ")._add(indexMethod(obj));
		return builder.toString();
	}

	private String inputTypes(OperatorClass obj) {
		PostgresSqlBuilder builder = createSqlBuilder();
		PostgresCreateOperatorFactory.addType(obj, builder);
		String type = builder.toString().strip();
		return type + ", " + type;
	}

	/**
	 * The server can bind a member to the family and not to the class. Such a member
	 * outlives the class and would make the CREATE fail. The model does not tell them
	 * apart, because that depends on the server version, so the server decides.
	 */
	private String dropRemainingMembers(OperatorClass obj) {
		String inputTypes = inputTypes(obj);
		List<String> members = list();
		for (OperatorFamily member : obj.getOperatorFamilies()) {
			members.add(memberRow("OPERATOR", member.getStrategyNumber(),
					Objects.requireNonNullElse(member.getSpecifics().get(MEMBER_TYPES), inputTypes)));
		}
		for (FunctionFamily member : obj.getFunctionFamilies()) {
			members.add(memberRow("FUNCTION", member.getSupportNumber(),
					Objects.requireNonNullElse(member.getSpecifics().get(MEMBER_TYPES), inputTypes)));
		}
		PostgresSqlBuilder family = createSqlBuilder();
		addFamilyName(obj, family);
		// An unqualified name is the one that the search path finds.
		var name = new PostgresObjectSql(family.toString()).split(".");
		String familyName = PostgresObjectSql.identifier(name.getLast());
		String schema = name.size() == 1 ? "pg_catalog.pg_opfamily_is_visible(f.oid)"
				: "n.nspname = " + literal(PostgresObjectSql.identifier(name.getFirst()));
		String body = """
				DECLARE item text;
				BEGIN
				  FOR item IN
				    SELECT m.kind || ' ' || m.number || ' (' || m.types || ')'
				    FROM (VALUES %s) AS m(kind, number, types, left_type, right_type)
				    CROSS JOIN pg_catalog.pg_opfamily f
				    INNER JOIN pg_catalog.pg_namespace n ON n.oid = f.opfnamespace
				    INNER JOIN pg_catalog.pg_am am ON am.oid = f.opfmethod
				    WHERE f.opfname = %s AND %s AND am.amname = %s
				      AND (m.kind = 'OPERATOR' AND EXISTS (SELECT 1 FROM pg_catalog.pg_amop a
				          WHERE a.amopfamily = f.oid AND a.amopstrategy = m.number
				            AND a.amoplefttype = m.left_type AND a.amoprighttype = m.right_type)
				        OR m.kind = 'FUNCTION' AND EXISTS (SELECT 1 FROM pg_catalog.pg_amproc a
				          WHERE a.amprocfamily = f.oid AND a.amprocnum = m.number
				            AND a.amproclefttype = m.left_type AND a.amprocrighttype = m.right_type))
				  LOOP
				    EXECUTE %s || item;
				  END LOOP;
				END""".formatted(String.join(", ", members), literal(familyName), schema,
				literal(indexMethod(obj).toLowerCase(Locale.ROOT)), literal(alterFamily(obj) + " DROP "));
		return "DO " + literal(body);
	}

	private static String memberRow(String kind, int number, String types) {
		var each = new PostgresObjectSql(types).split(",");
		return "('" + kind + "', " + number + ", " + literal(types) + ", CAST(" + literal(each.getFirst())
				+ " AS regtype), CAST(" + literal(each.getLast()) + " AS regtype))";
	}

	private static String literal(String value) {
		return "'" + value.replace("'", "''") + "'";
	}
}
