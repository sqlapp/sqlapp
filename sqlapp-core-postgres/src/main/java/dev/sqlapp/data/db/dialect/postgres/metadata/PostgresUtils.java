/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.metadata;

import static dev.sqlapp.util.CommonUtils.isEmpty;
import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.ltrim;
import static dev.sqlapp.util.CommonUtils.notEmpty;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ReaderUtils;
import dev.sqlapp.data.db.metadata.SqlNodeCache;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.AbstractColumn;
import dev.sqlapp.data.schemas.IdentityGenerationType;
import dev.sqlapp.data.schemas.NamedArgument;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.JdbcQueryHandler;
import dev.sqlapp.jdbc.sql.ParameterDirection;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.CommonUtils;

public class PostgresUtils extends ReaderUtils {
	/**
	 * カラムのメタデータを設定します
	 * 
	 * @param rs
	 * @param dialect
	 * @param column
	 * @throws SQLException
	 */
	/**
	 * Identity start, increment and next value (PostgreSQL 10+ catalogs). The next
	 * value follows the model contract: the value after the last one written, or
	 * none for an unused generator.
	 */
	private static void setIdentityState(ResultSet rs, AbstractColumn<?> column) throws SQLException {
		if (!column.isIdentity()) {
			return;
		}
		final java.math.BigDecimal increment = optionalDecimal(rs, "identity_increment");
		if (increment == null) {
			return;
		}
		final java.math.BigDecimal start = optionalDecimal(rs, "identity_start");
		if (start != null) {
			column.setIdentityStartValue(start.longValueExact());
		}
		column.setIdentityStep(increment.longValueExact());
		final boolean cycle = Boolean.TRUE.equals(rs.getObject("identity_cycle"));
		final java.math.BigDecimal next = dev.sqlapp.data.db.metadata.SequenceNextValues.after(
				optionalDecimal(rs, "identity_last_value"), increment, optionalDecimal(rs, "identity_minimum"),
				optionalDecimal(rs, "identity_maximum"), cycle);
		if (next != null) {
			column.setIdentityNextValue(next.longValueExact());
		}
	}

	/** A sequence whose catalog view reports no last value. */
	record UnissuedSequence(String relation, java.math.BigDecimal increment, java.math.BigDecimal minimum,
			java.math.BigDecimal maximum, boolean cycle, java.util.function.Consumer<java.math.BigDecimal> next) {
	}

	/**
	 * Reads the next values of sequences that have issued nothing since they were
	 * created or restarted. {@code pg_sequences.last_value} is NULL for them, which
	 * hides the value of {@code RESTART WITH} and {@code setval(..., false)}; only
	 * the sequence relation holds it. One query reads up to 100 sequences.
	 *
	 * @param unissued sequences the user may SELECT from; the relation is a quoted
	 *                 {@code regclass} text
	 */
	static void readUnissuedNextValues(final Connection connection, final List<UnissuedSequence> unissued)
			throws SQLException {
		for (int offset = 0; offset < unissued.size(); offset += 100) {
			final List<UnissuedSequence> batch = unissued.subList(offset, Math.min(offset + 100, unissued.size()));
			final var parts = new java.util.ArrayList<String>();
			for (int i = 0; i < batch.size(); i++) {
				parts.add("SELECT " + i + " AS position, last_value, is_called FROM " + batch.get(i).relation());
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(String.join(" UNION ALL ", parts))) {
				while (rows.next()) {
					final UnissuedSequence sequence = batch.get(rows.getInt("position"));
					final java.math.BigDecimal last = rows.getBigDecimal("last_value");
					// Another session may have taken the first value in the meantime.
					sequence.next()
							.accept(rows.getBoolean("is_called")
									? dev.sqlapp.data.db.metadata.SequenceNextValues.after(last, sequence.increment(),
											sequence.minimum(), sequence.maximum(), sequence.cycle())
									: last);
				}
			}
		}
	}

	private static java.math.BigDecimal optionalDecimal(ResultSet rs, String label) throws SQLException {
		if (rs instanceof ExResultSet extended) {
			return extended.contains(label) ? rs.getBigDecimal(label) : null;
		}
		final var meta = rs.getMetaData();
		for (int i = 1; i <= meta.getColumnCount(); i++) {
			if (label.equalsIgnoreCase(meta.getColumnLabel(i))) {
				return rs.getBigDecimal(i);
			}
		}
		return null;
	}

	public static void setColumnMetadata(ResultSet rs, Dialect dialect, AbstractColumn<?> column) throws SQLException {
		String ownerSchema = rs.getString("nspname");
		column.setName(rs.getString("attname"));
		column.setSchemaName(ownerSchema);
		String productDataType = rs.getString("typname");
		int attndims = rs.getInt("attndims");
		Integer isArrayFlag = optionalInt(rs, "is_array_type");
		boolean isArray = isArrayFlag != null ? isArrayFlag > 0 : attndims > 0;
		int arrayDimension = isArray ? Math.max(attndims, 1) : 0;
		String intervalTypeName = rs.getString("interval_type_name");
		if (isArray) {
			String elemName = optionalString(rs, "element_type_name");
			productDataType = !isEmpty(elemName) ? elemName : ltrim(productDataType, '_');
		}
		if ("char".equals(productDataType)) {
			// The catalog name of character is bpchar; char is the type "char".
			productDataType = "\"char\"";
		}
		productDataType = notEmpty(intervalTypeName, productDataType);
		Long maxLength = getLong(rs, "max_length");
		Long numericPrecision = getLong(rs, "numeric_precision");
		Integer numericScale = getInteger(rs, "numeric_scale");
		Integer datetimeScale = getInteger(rs, "datetime_scale");
		Integer intervalScale = getInteger(rs, "interval_scale");
		String sequenceName = rs.getString("sequence_name");
		boolean nullable = !rs.getBoolean("attnotnull");
		boolean autoIncrement = !isEmpty(sequenceName);
		String identityType = rs.getString("attidentity");
		String generatedType = rs.getString("attgenerated");
		if (!isEmpty(identityType)) {
			autoIncrement = true;
			column.setIdentityGenerationType(
					"a".equals(identityType) ? IdentityGenerationType.Always : IdentityGenerationType.ByDefault);
		}
		column.setNullable(nullable);
		column.setIdentity(autoIncrement);
		// The shared model stores fractional datetime/interval precision in length,
		// while scale is reserved for numeric types. Keep explicit precision zero.
		Long precision = typePrecision(maxLength, numericPrecision, datetimeScale, intervalScale);
		dialect.setDbType(productDataType, precision, numericScale, column);
		String kind = rs.getString("typtype");
		if ((column.getDataType() == dev.sqlapp.data.db.datatype.DataType.OTHER && rs.getString("atttypid") != null)
				|| "e".equals(kind) || "d".equals(kind) || "c".equals(kind) || "r".equals(kind) || "m".equals(kind)) {
			// The column query names the type, so no query per column is needed.
			String typeName = rs.getString("type_name");
			if (isEmpty(typeName)) {
				throw new IllegalArgumentException("PostgreSQL column type name not found: " + column.getName());
			}
			NamedArgument type = new NamedArgument();
			type.setDialect(dialect);
			type.setDataTypeName(typeName);
			column.setDataType(type.getDataType()).setDataTypeName(type.getDataTypeName());
		}
		if (!isEmpty(sequenceName)) {
			String[] names = sequenceName.split("[.]");
			Sequence sequence = new Sequence(names[names.length - 1]);
			if (names.length > 1) {
				sequence.setSchemaName(names[names.length - 2]);
			}
			column.setSequence(sequence);
		}
		setIdentityState(rs, column);
		column.setArrayDimension(arrayDimension);
		applyNamedTypeReference(rs, column, ownerSchema, kind, isArray, arrayDimension);
		final String collationName = optionalString(rs, "collation_name");
		if (!isEmpty(collationName)) {
			final String collationSchema = optionalString(rs, "collation_schema");
			if (!isEmpty(collationSchema) && !"pg_catalog".equals(collationSchema)) {
				column.setCollation(collationSchema + "." + collationName);
			} else {
				column.setCollation(collationName);
			}
		}
		String expression = rs.getString("adsrc");
		setGeneratedExpression(column, expression, generatedType);
		column.setRemarks(rs.getString("remarks"));
	}

	private static void applyNamedTypeReference(final ResultSet rs, final AbstractColumn<?> column,
			final String ownerSchema, final String declaredKind, final boolean isArray, final int arrayDimension)
			throws SQLException {
		final String declaredSchema = optionalString(rs, "declared_type_schema");
		final String declaredName = rs.getString("typname");
		// A declared Domain (including a domain-of-array) is bound directly at arrayDimension 0.
		if ("d".equals(declaredKind) && !isEmpty(declaredName) && !isEmpty(declaredSchema)
				&& !"pg_catalog".equals(declaredSchema)) {
			bindDomain(column, ownerSchema, declaredSchema, declaredName, 0);
			return;
		}
		final String effKind = isArray ? optionalString(rs, "element_typtype") : declaredKind;
		final String effSchema = isArray ? optionalString(rs, "element_type_schema") : declaredSchema;
		final String effName = isArray ? optionalString(rs, "element_type_name") : declaredName;
		final String effRelkind = optionalString(rs, "element_relkind");
		if (isEmpty(effName) || isEmpty(effSchema) || "pg_catalog".equals(effSchema)) {
			return;
		}
		if ("d".equals(effKind) || "e".equals(effKind)) {
			bindDomain(column, ownerSchema, effSchema, effName, isArray ? arrayDimension : 0);
		} else if ("c".equals(effKind) && "c".equals(effRelkind)) {
			final String writtenSchema = java.util.Objects.equals(ownerSchema, effSchema) ? null : effSchema;
			column.setTypeStructure(dev.sqlapp.data.schemas.TypeStructure.namedType(writtenSchema, effName));
			column.setDataType(dev.sqlapp.data.db.datatype.DataType.OTHER);
			column.setLength((Long) null).setScale(null);
			column.setArrayDimension(isArray ? arrayDimension : 0);
		}
	}

	private static void bindDomain(final AbstractColumn<?> column, final String ownerSchema, final String targetSchema,
			final String targetName, final int arrayDimension) {
		final String writtenSchema = java.util.Objects.equals(ownerSchema, targetSchema) ? null : targetSchema;
		if (column instanceof dev.sqlapp.data.schemas.Column c) {
			c.setDomainName(targetName).setDomainSchemaName(writtenSchema)
					.setDomainReferenceSemantics(dev.sqlapp.data.schemas.DomainReferenceSemantics.TYPE_NAME);
		} else if (column instanceof dev.sqlapp.data.schemas.TypeColumn tc) {
			tc.setDomainName(targetName).setDomainSchemaName(writtenSchema)
					.setDomainReferenceSemantics(dev.sqlapp.data.schemas.DomainReferenceSemantics.TYPE_NAME);
		} else {
			return;
		}
		column.setDataType(dev.sqlapp.data.db.datatype.DataType.DOMAIN);
		column.setLength((Long) null).setScale(null);
		column.setArrayDimension(arrayDimension);
	}

	private static String optionalString(final ResultSet rs, final String columnName) throws SQLException {
		if (rs instanceof dev.sqlapp.jdbc.ExResultSet ex) {
			return ex.contains(columnName) ? ex.getString(columnName) : null;
		}
		try {
			return rs.getString(columnName);
		} catch (SQLException e) {
			return null;
		}
	}

	private static Integer optionalInt(final ResultSet rs, final String columnName) throws SQLException {
		if (rs instanceof dev.sqlapp.jdbc.ExResultSet ex) {
			if (!ex.contains(columnName)) {
				return null;
			}
			final int v = ex.getInt(columnName);
			return ex.wasNull() ? null : v;
		}
		try {
			final int v = rs.getInt(columnName);
			return rs.wasNull() ? null : v;
		} catch (SQLException e) {
			return null;
		}
	}

	static Long typePrecision(Long maxLength, Long numericPrecision, Integer datetimePrecision,
			Integer intervalPrecision) {
		if (maxLength != null)
			return maxLength;
		if (numericPrecision != null)
			return numericPrecision;
		if (datetimePrecision != null)
			return datetimePrecision.longValue();
		return intervalPrecision == null ? null : intervalPrecision.longValue();
	}

	static void setGeneratedExpression(AbstractColumn<?> column, String expression, String generatedType) {
		if (!isEmpty(generatedType)) {
			column.setFormula(expression);
			column.setFormulaPersisted("s".equals(generatedType));
		} else {
			column.setDefaultValue(expression);
		}
	}

	/**
	 * IDから型情報を取得します
	 * 
	 * @param connection
	 * @param dialect
	 * @param typeId
	 * @return 型情報
	 */
	public static NamedArgument getTypeInfoById(Connection connection, final Dialect dialect, final String typeId) {
		return getTypeInfoById(connection, dialect, new String[] { typeId }).getFirst();
	}

	static long typeOid(String typeId) {
		long oid = Long.parseLong(typeId);
		if (oid < 0 || oid > 0xffffffffL) {
			throw new IllegalArgumentException("PostgreSQL type OID must be an unsigned 32-bit value: " + typeId);
		}
		return oid;
	}

	static NamedArgument requireType(Map<Long, NamedArgument> types, long oid) {
		NamedArgument type = types.get(oid);
		if (type == null)
			throw new IllegalArgumentException("PostgreSQL type OID not found: " + oid);
		return type;
	}

	static Map<Long, NamedArgument> readTypeInfo(Connection connection, Dialect dialect, List<Long> typeIds) {
		Map<Long, NamedArgument> result = new java.util.LinkedHashMap<>();
		if (typeIds != null && typeIds.isEmpty())
			return result;
		SqlNode node = getSqlNodeCache().getString(typeIds == null ? "routineTypeCatalog.sql" : "typeById.sql");
		final ParametersContext context = new ParametersContext();
		context.put("typeId", typeIds);
		dialect.withMetadataConnection(connection, c -> execute(c, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				NamedArgument obj = new NamedArgument();
				String typeName = rs.getString("type_name");
				obj.setDialect(dialect);
				obj.setDataTypeName(typeName);
				obj.setArrayDimension(rs.getInt("array_dimension"));
				result.put(typeOid(rs.getString("oid")), obj);
			}
		}));
		return result;
	}

	static String typeName(NamedArgument argument) {
		String name = isEmpty(argument.getDataTypeName()) ? argument.getDataType().getTypeName()
				: argument.getDataTypeName();
		return name + "[]".repeat(argument.getArrayDimension());
	}

	public static List<NamedArgument> getTypeInfoById(Connection connection, final Dialect dialect,
			final String... typeIds) {
		List<Long> oids = java.util.Arrays.stream(typeIds).map(PostgresUtils::typeOid).distinct().toList();
		Map<Long, NamedArgument> types = readTypeInfo(connection, dialect, oids);
		List<NamedArgument> result = list();
		for (String typeId : typeIds) {
			NamedArgument routineArgument = requireType(types, typeOid(typeId)).clone();
			result.add(routineArgument);
		}
		return result;
	}

	public static List<NamedArgument> getTypeInfoById(Connection connection, final Dialect dialect,
			final String[] typeIds, String[] argNames, String[] argModes) {
		return setArgumentProperties(getTypeInfoById(connection, dialect, typeIds), argNames, argModes, null, true);
	}

	static List<NamedArgument> setArgumentProperties(List<NamedArgument> result, String[] argNames,
			String[] argModes, String[] argDefaults, boolean unwrapNames) {
		for (int i = 0; i < result.size(); i++) {
			NamedArgument routineArgument = result.get(i);
			if (!isEmpty(argModes) && argModes.length > i) {
				String mode = argModes[i];
				if ("o".equalsIgnoreCase(mode)) {
					routineArgument.setDirection(ParameterDirection.Output);
				} else if ("io".equalsIgnoreCase(mode)) {
					routineArgument.setDirection(ParameterDirection.Inout);
				}
			}
			if (!isEmpty(argNames) && argNames.length > i) {
				String name = unwrapNames ? CommonUtils.unwrap(argNames[i], "\"") : argNames[i];
				routineArgument.setName(name);
			}
			if (!isEmpty(argDefaults) && argDefaults.length > i)
				routineArgument.setDefaultValue(argDefaults[i]);
		}
		return result;
	}

	public static List<NamedArgument> getTypeInfoById(Connection connection, final Dialect dialect,
			final String[] typeIds, String[] argNames, String[] argModes, String[] argDefaults) {
		return setArgumentProperties(getTypeInfoById(connection, dialect, typeIds), argNames, argModes, argDefaults, false);
	}

	protected static JdbcQueryHandler execute(final Connection connection, SqlNode node,
			final ParametersContext context, ResultSetNextHandler handler) {
		JdbcQueryHandler jdbcQueryHandler = new JdbcQueryHandler(node, handler);
		return jdbcQueryHandler.execute(connection, context);
	}

	protected static SqlNodeCache getSqlNodeCache() {
		return SqlNodeCache.getInstance(PostgresUtils.class);
	}

	private static final Pattern RELOPTION_PATTERN = Pattern.compile("\\s*\\{(.*)\\}\\s*", Pattern.DOTALL);

	/**
	 * Parses {@code pg_class.reloptions} as the driver returns it, a text array
	 * literal such as <code>{fillfactor=70,autovacuum_enabled=false}</code>.
	 * Quoted elements are unquoted. The value is everything after the first
	 * {@code =}.
	 *
	 * @param value the array literal, or {@code null}
	 * @return the options in catalog order; empty for {@code null}, an empty
	 *         string or an empty array
	 * @throws IllegalArgumentException when the value is not an array literal of
	 *                                  {@code name=value} elements
	 */
	public static Map<String, String> parseRelOption(String value) {
		if (value == null || value.isBlank()) {
			return Collections.emptyMap();
		}
		Matcher matcher = RELOPTION_PATTERN.matcher(value);
		if (!matcher.matches()) {
			throw new IllegalArgumentException("reloptions is not an array literal: " + value);
		}
		Map<String, String> map = new java.util.LinkedHashMap<>();
		for (String element : splitArrayLiteral(matcher.group(1), value)) {
			int separator = element.indexOf('=');
			if (separator <= 0) {
				throw new IllegalArgumentException("reloptions element is not name=value: " + value);
			}
			map.put(element.substring(0, separator), element.substring(separator + 1));
		}
		return map;
	}

	private static List<String> splitArrayLiteral(String body, String value) {
		List<String> elements = list();
		if (body.isEmpty()) {
			return elements;
		}
		StringBuilder element = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (c == '\\' && i + 1 < body.length()) {
				element.append(body.charAt(++i));
			} else if (c == '"') {
				quoted = !quoted;
			} else if (c == ',' && !quoted) {
				elements.add(element.toString());
				element.setLength(0);
			} else {
				element.append(c);
			}
		}
		if (quoted) {
			throw new IllegalArgumentException("reloptions has an unterminated quote: " + value);
		}
		elements.add(element.toString());
		return elements;
	}

	/**
	 * Reads a run-time parameter that the server reported when the session
	 * started (a ParameterStatus message), without a query.
	 *
	 * @param connection the connection
	 * @param name       the parameter name
	 * @return the value; an empty Optional when the server did not report the
	 *         parameter; {@code null} when the connection does not come from the
	 *         PostgreSQL JDBC driver, so the reported parameters are unknown
	 * @throws SQLException when the driver fails
	 */
	public static java.util.Optional<String> getReportedParameter(Connection connection, String name)
			throws SQLException {
		if (!connection.isWrapperFor(org.postgresql.PGConnection.class)) {
			return null;
		}
		return java.util.Optional
				.ofNullable(connection.unwrap(org.postgresql.PGConnection.class).getParameterStatus(name));
	}
}
