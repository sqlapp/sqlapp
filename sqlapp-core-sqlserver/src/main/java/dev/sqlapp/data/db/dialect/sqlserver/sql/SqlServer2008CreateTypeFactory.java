/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.Set;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;

/** Basic disk-based table types, or an explicitly supplied complete CREATE DDL. */
public class SqlServer2008CreateTypeFactory extends AbstractCreateNamedObjectFactory<Type, SqlServerSqlBuilder> {
	private static final Set<String> FLAGS = Set.of("has_indexes", "has_checks", "has_computed_columns", "is_memory_optimized");
	private static final Set<DataType> TYPES = Set.of(DataType.INT, DataType.BIGINT, DataType.SMALLINT,
			DataType.TINYINT, DataType.UTINYINT, DataType.BOOLEAN, DataType.BINARY, DataType.VARBINARY,
			DataType.CHAR, DataType.NCHAR, DataType.VARCHAR, DataType.NVARCHAR, DataType.DECIMAL, DataType.NUMERIC,
			DataType.FLOAT, DataType.DOUBLE, DataType.REAL, DataType.MONEY, DataType.SMALLMONEY, DataType.UUID,
			DataType.DATE, DataType.TIME, DataType.DATETIME, DataType.SMALLDATETIME, DataType.TIMESTAMP,
			DataType.TIMESTAMP_WITH_TIMEZONE, DataType.SQLXML);
	private static final Set<String> COLUMN_PROPERTIES = Set.of("dataType", "dataTypeName", "length", "scale",
			"octetLength", "notNull", "identity", "identityStartValue", "identityStep", "collation", "defaultValue", "ordinal");

	@Override
	protected void addCreateObject(Type type, SqlServerSqlBuilder builder) {
		String definition = toString(type.getDefinition());
		if (definition != null && !definition.isBlank()) {
			builder._add(definition);
			return;
		}
		SqlServerPrincipalNames.quote(type.getName(), "table type name");
		if (type.getMetaType() == Type.MetaType.Cursor || type.getColumns().isEmpty()
				|| type.getRemarks() != null || !type.getStatement().isEmpty())
			throw new IllegalArgumentException("SQL Server table type CREATE requires columns; cursor, comments and statement require complete definition DDL");
		boolean metadata = type.getId() != null || !type.getSpecifics().isEmpty()
				|| type.getColumns().stream().anyMatch(c -> !c.getSpecifics().isEmpty());
		if (metadata && !"TABLE_TYPE".equals(type.getSpecifics().get("type")))
			throw new IllegalArgumentException("Reread table type metadata before recreation, or supply complete definition DDL");
		for (String key : type.getSpecifics().keySet())
			if (!"type".equals(key) && !FLAGS.contains(key))
				throw new IllegalArgumentException("Unsupported table type specific: " + key);
		if (type.getSpecifics().containsKey("type") && !"TABLE_TYPE".equals(type.getSpecifics().get("type")))
			throw new IllegalArgumentException("Only TABLE_TYPE is supported by modeled SQL Server Type generation");
		for (String flag : FLAGS) {
			String value = type.getSpecifics().get(flag);
			if (value == null ? metadata : !"false".equalsIgnoreCase(value) && !"0".equals(value))
				throw new IllegalArgumentException("Table type " + flag + " is unsupported or unknown; supply complete definition DDL");
		}
		builder.setForceQuoteNames(true);
		builder._add("CREATE TYPE ").name(type, getOptions().isDecorateSchemaName())._add(" AS TABLE (");
		boolean first = true;
		for (TypeColumn column : type.getColumns()) {
			Column declaration = declaration(column);
			if (!first) builder._add(",");
			builder.lineBreak().name(declaration).space().definition(declaration, false);
			// SQL Server's CREATE builder leaves nullable columns implicit.
			if (!declaration.isNotNull()) builder._add(" NULL");
			first = false;
		}
		builder.lineBreak()._add(")");
	}

	private Column declaration(TypeColumn source) {
		SqlServerPrincipalNames.quote(source.getName(), "type column name");
		if (source.getDataType() == null || !TYPES.contains(source.getDataType()))
			throw new IllegalArgumentException("Table type column requires a supported built-in DataType: " + source.getName());
		for (var entry : source.getSpecifics().entrySet()) {
			if (!Set.of("is_rowguidcol", "is_user_defined").contains(entry.getKey())
					|| !"false".equalsIgnoreCase(entry.getValue()) && !"0".equals(entry.getValue()))
				throw new IllegalArgumentException("Unsupported table type column specific: " + entry.getKey());
		}
		TypeColumn baseline = new TypeColumn(source.getName());
		baseline.setSchemaName(source.getSchemaName()).setCatalogName(source.getCatalogName());
		baseline.getSpecifics().putAll(source.getSpecifics());
		var changed = baseline.diff(source).toDifference().getChangedProperties(getDialect());
		if (!COLUMN_PROPERTIES.containsAll(changed.keySet()))
			throw new IllegalArgumentException("Unsupported table type column properties: " + changed.keySet());
		if (source.getDataTypeName() != null) {
			var nativeType = getDialect().matchDbType(source.getDataTypeName(), source.getLength(), source.getScale());
			if (nativeType.isEmpty() || nativeType.get().getDbDataType().getDataType() != source.getDataType())
				throw new IllegalArgumentException("Table type column native name must agree with its built-in DataType");
		}
		return new Column(source.getName()).setDataType(source.getDataType()).setDataTypeName(source.getDataTypeName())
				.setLength(source.getLength()).setScale(source.getScale()).setNotNull(source.isNotNull())
				.setCollation(source.getCollation()).setDefaultValue(source.getDefaultValue()).setIdentity(source.isIdentity())
				.setIdentityStartValue(source.getIdentityStartValue()).setIdentityStep(source.getIdentityStep());
	}
}
