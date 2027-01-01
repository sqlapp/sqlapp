package dev.sqlapp.data.db.dialect.sqlserver.sql;

import java.util.Set;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServer2008;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateDomainFactory;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.Domain;

/** Ordinary alias types; CLR and table types have separate representations. */
public class SqlServer2005CreateDomainFactory extends AbstractCreateDomainFactory<SqlServerSqlBuilder> {
	private static final Set<String> NATIVE_BASES = Set.of("BIGINT","INT","SMALLINT","TINYINT","BINARY","VARBINARY",
			"BIT","CHAR","NCHAR","NVARCHAR","VARCHAR","DATE","DATETIME","DATETIME2","DATETIMEOFFSET",
			"SMALLDATETIME","TIME","DECIMAL","NUMERIC","FLOAT","REAL","IMAGE","MONEY","SMALLMONEY",
			"SQL_VARIANT","TEXT","NTEXT","UNIQUEIDENTIFIER");
	private static final Set<DataType> BASE_TYPES = Set.of(DataType.INT, DataType.BIGINT, DataType.SMALLINT,
			DataType.TINYINT, DataType.UTINYINT, DataType.BOOLEAN, DataType.BINARY, DataType.VARBINARY,
			DataType.CHAR, DataType.NCHAR, DataType.VARCHAR, DataType.NVARCHAR, DataType.LONGVARCHAR,
			DataType.LONGNVARCHAR, DataType.BLOB, DataType.LONGVARBINARY, DataType.DECIMAL, DataType.NUMERIC,
			DataType.FLOAT, DataType.DOUBLE, DataType.REAL, DataType.MONEY, DataType.SMALLMONEY,
			DataType.UUID, DataType.ANY_DATA, DataType.DATE, DataType.TIME, DataType.DATETIME,
			DataType.SMALLDATETIME, DataType.TIMESTAMP, DataType.TIMESTAMP_WITH_TIMEZONE);

	static void validateIdentity(Domain domain) {
		if (domain == null || domain.getName() == null || domain.getName().isBlank())
			throw new IllegalArgumentException("SQL Server alias type requires a name.");
		if (domain.getSpecifics().containsKey("assembly_name") || domain.getSpecifics().containsKey("assembly_class")
				|| !domain.getColumns().isEmpty())
			throw new IllegalArgumentException("CLR and table types are outside SQL Server Domain DDL.");
	}

	@Override
	protected void addCreateObject(Domain domain, SqlServerSqlBuilder builder) {
		validateIdentity(domain);
		if (!domain.getDefinition().isEmpty() || domain.getDefaultValue() != null || domain.getCheck() != null
				|| !domain.getChecks().isEmpty() || domain.getOnUpdate() != null || domain.isIdentity()
				|| domain.getFormula() != null || domain.getArrayDimension() != 0 || !domain.getValues().isEmpty()
				|| domain.getCharacterSet() != null || domain.getCharacterSemantics() != null || domain.getRemarks() != null
				|| domain.getDeferrability() != null && domain.getDeferrability() != Deferrability.NotDeferrable)
			throw new IllegalArgumentException("Alias types support only a native base type, size and nullability; defaults/checks require separate DDL.");
		for (String key : domain.getSpecifics().keySet()) {
			if (key.equals("base_type_name")) continue;
			if (!Set.of("rule_name", "default_name", "has_bound_rule", "has_bound_default").contains(key))
				throw new IllegalArgumentException("Unsupported alias-type specific: " + key);
			if (key.equals("rule_name") || key.equals("default_name")
					|| !"false".equalsIgnoreCase(domain.getSpecifics().get(key)) && !"0".equals(domain.getSpecifics().get(key)))
				throw new IllegalArgumentException("Bound DEFAULT/RULE requires explicit separate recreation: " + domain.getName());
		}
		final DataType type = domain.getDataType();
		if (type == null || !BASE_TYPES.contains(type))
			throw new IllegalArgumentException("SQL Server alias type requires a supported native base DataType.");
		if ((type == DataType.DATE || type == DataType.TIME || type == DataType.TIMESTAMP || type == DataType.TIMESTAMP_WITH_TIMEZONE)
				&& !(getDialect() instanceof SqlServer2008))
			throw new IllegalArgumentException("This temporal base type requires SQL Server 2008 or later.");
		if (domain.getDataTypeName() != null) {
			final var match = getDialect().matchDbType(domain.getDataTypeName(), domain.getLength(), domain.getScale());
			if (match.isEmpty() || match.get().getDbDataType() == null || match.get().getDbDataType().getDataType() != type)
				throw new IllegalArgumentException("dataTypeName must agree with the native base DataType.");
		}
		validateSize(domain);
		Long renderLength = domain.getLength();
		if (Long.valueOf(-1).equals(renderLength))
			renderLength = type == DataType.NVARCHAR ? (1L<<30)-1 : (1L<<31)-1;
		final var nativeType = getDialect().getDbDataTypes().getDbType(type, renderLength);
		if (nativeType == null || !NATIVE_BASES.contains(nativeType.getTypeName().toUpperCase(java.util.Locale.ROOT).split("\\(",2)[0]))
			throw new IllegalArgumentException("The selected DataType has no supported SQL Server native alias base.");
		final String nativeBase = domain.getSpecifics().get("base_type_name");
		if (nativeBase != null) {
			final var match = getDialect().matchDbType(nativeBase, domain.getLength(), domain.getScale());
			if (match.isEmpty() || match.get().getDbDataType() == null || match.get().getDbDataType().getDataType() != type)
				throw new IllegalArgumentException("Native base_type_name must agree with the modeled base type.");
		}
		if (domain.getCollation() != null) {
			if (!Set.of(DataType.CHAR,DataType.NCHAR,DataType.VARCHAR,DataType.NVARCHAR,DataType.LONGVARCHAR,DataType.LONGNVARCHAR).contains(type))
				throw new IllegalArgumentException("Alias collation requires a character base type.");
			// CREATE TYPE FROM has no COLLATE clause. Do not silently change a read collation.
			builder._add("IF CONVERT(nvarchar(128), DATABASEPROPERTYEX(DB_NAME(), 'Collation')) = ");
			builder._add("N'")._add(domain.getCollation().replace("'", "''"))._add("' BEGIN ");
		}
		builder._add("CREATE TYPE ").name(domain, getOptions().isDecorateSchemaName())._add(" FROM ");
		// Legacy LOB aliases share model types with MAX, but their native bases differ.
		if (nativeBase != null && Set.of("text", "ntext", "image").contains(nativeBase.toLowerCase(java.util.Locale.ROOT)))
			builder._add(nativeBase.toUpperCase(java.util.Locale.ROOT));
		else
			builder.typeDefinition(type, null, renderLength, domain.getScale());
		builder._add(domain.isNotNull() ? " NOT NULL" : " NULL");
		if (domain.getCollation() != null)
			builder._add("; END ELSE BEGIN RAISERROR ('Alias type collation differs from the current database.', 16, 1); END");
	}

	private static void validateSize(Domain domain) {
		final Long length = domain.getLength();
		final Integer scale = domain.getScale();
		final DataType type = domain.getDataType();
		if (type == DataType.DECIMAL || type == DataType.NUMERIC) {
			long precision = length == null ? 18 : length;
			if (precision < 1 || precision > 38 || scale != null && (scale < 0 || scale > precision))
				throw new IllegalArgumentException("Alias numeric precision must be 1..38 and scale 0..precision.");
		} else if (type == DataType.DATE || type == DataType.TIME || type == DataType.TIMESTAMP || type == DataType.TIMESTAMP_WITH_TIMEZONE) {
			if (type != DataType.DATE && length != null && (length < 0 || length > 7))
				throw new IllegalArgumentException("Alias temporal precision must be 0..7.");
		} else if ((type == DataType.FLOAT || type == DataType.DOUBLE) && length != null && (length < 1 || length > 53)) {
			throw new IllegalArgumentException("Alias float precision must be 1..53.");
		} else if (Set.of(DataType.CHAR, DataType.NCHAR, DataType.VARCHAR, DataType.NVARCHAR, DataType.BINARY, DataType.VARBINARY).contains(type)
				&& length != null) {
			long limit = type == DataType.NCHAR || type == DataType.NVARCHAR ? 4000 : 8000;
			boolean max = type == DataType.VARCHAR || type == DataType.NVARCHAR || type == DataType.VARBINARY;
			long maxLength = type == DataType.NVARCHAR ? (1L << 30) - 1 : (1L << 31) - 1;
			if (!(length >= 1 && length <= limit) && !(max && (length == -1 || length == maxLength)))
				throw new IllegalArgumentException("Alias character/binary length is outside the native range.");
		}
	}
}
