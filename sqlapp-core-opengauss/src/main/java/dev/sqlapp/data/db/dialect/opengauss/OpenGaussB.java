/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss;

import java.sql.Connection;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.TimestampType;
import dev.sqlapp.data.db.dialect.DefaultCase;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.defaultvalue.DefaultExpressionSupport;
import dev.sqlapp.data.db.dialect.opengauss.metadata.DolphinMetadataConnection;
import dev.sqlapp.data.db.dialect.postgres.PostgresDefaultExpressionSupport;

/**
 * openGauss in a MySQL-compatible database ({@code DBCOMPATIBILITY 'B'}) with
 * the {@code dolphin} extension, which openGauss installs in every B database.
 * <ul>
 * <li>Identifiers are quoted with backquotes; {@code "x"} is a string.</li>
 * <li>{@code ||} is a logical OR, {@code CONCAT} returns NULL for a NULL
 * operand, {@code LENGTH} counts bytes and {@code /} does not truncate.</li>
 * <li>MySQL types: signed {@code TINYINT}, unsigned integers,
 * {@code DATETIME}, {@code ENUM}, {@code SET}, {@code BINARY},
 * {@code VARBINARY} and the {@code BLOB} family. A plain {@code TIMESTAMP}
 * creates a {@code timestamp with time zone}, so a timestamp without a time
 * zone is created as {@code DATETIME}.</li>
 * </ul>
 * The catalog queries of the PostgreSQL readers run through
 * {@link DolphinMetadataConnection}.
 */
public class OpenGaussB extends OpenGauss {
	private static final long serialVersionUID = 1L;

	/**
	 * MySQL keywords that dolphin reserves and PostgreSQL does not; names that
	 * equal them are quoted.
	 */
	private static final Set<String> DOLPHIN_KEYWORDS = Set.of("div", "mod", "xor", "regexp", "rlike", "key", "keys",
			"index", "interval", "database", "databases", "describe", "explain", "ignore", "replace", "show", "use",
			"unsigned", "zerofill", "status", "separator", "low_priority", "high_priority", "straight_join",
			"sql_calc_found_rows");

	/**
	 * @param releaseMajor    the openGauss major release
	 * @param releaseMinor    the openGauss minor release
	 * @param releaseRevision the openGauss revision, or null when unknown
	 */
	public OpenGaussB(final int releaseMajor, final int releaseMinor, final Integer releaseRevision) {
		super(releaseMajor, releaseMinor, releaseRevision, OpenGaussSqlCompatibility.B);
	}

	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		final IdentifierSyntax postgres = super.createIdentifierSyntax();
		return new IdentifierSyntax('`', '`', DefaultCase.LowerCase, false) {
			@Override
			public boolean needQuote(final String target) {
				if (target == null || target.isEmpty() || isQuoted(target)) {
					return false;
				}
				return postgres.needQuote(target) || DOLPHIN_KEYWORDS.contains(target.toLowerCase(Locale.ROOT));
			}
		};
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		// int1 is signed in a B database.
		getDbDataTypes().addTinyInt("TINYINT", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("TINYINT");
			type.addColumnTypeMatcher("INT1");
		});
		getDbDataTypes().addUTinyInt("TINYINT UNSIGNED", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("UINT1");
			type.addColumnTypeMatcher("TINYINT UNSIGNED");
		});
		getDbDataTypes().addUSmallInt("SMALLINT UNSIGNED", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("UINT2");
			type.addColumnTypeMatcher("SMALLINT UNSIGNED");
		});
		getDbDataTypes().addUInt("INT UNSIGNED", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("UINT4");
			type.addColumnTypeMatcher("INT UNSIGNED");
		});
		getDbDataTypes().addUBigInt("BIGINT UNSIGNED", type -> {
			type.clearColumnTypeMatchers();
			type.addColumnTypeMatcher("UINT8");
			type.addColumnTypeMatcher("BIGINT UNSIGNED");
		});
		// A plain TIMESTAMP is a timestamp with time zone here.
		((TimestampType) getDbDataTypes().getDbType(DataType.TIMESTAMP)).setCreateFormat("DATETIME(", ")");
		getDbDataTypes().addBinary("BINARY", 255, type -> {
			type.setCreateFormat("BINARY(", ")");
		});
		getDbDataTypes().addVarBinary("VARBINARY", 65535, type -> {
			type.setCreateFormat("VARBINARY(", ")");
		});
		getDbDataTypes().addBlob("BLOB", 65535, type -> {
			type.setCreateFormat("BLOB");
			type.addColumnTypeMatcher("TINYBLOB");
			type.addColumnTypeMatcher("MEDIUMBLOB");
			type.addColumnTypeMatcher("LONGBLOB");
		});
		getDbDataTypes().addLongVarBinary("LONGBLOB", Integer.MAX_VALUE, type -> {
			type.clearColumnTypeMatchers();
			type.setCreateFormat("LONGBLOB");
		});
		// dolphin sends booleans as 1 and 0.
		getDbDataTypes().getDbType(DataType.BOOLEAN).setJdbcTypeHandler(new DolphinBooleanJdbcTypeHandler());
		// The driver decodes the hexadecimal text of bytea only.
		for (final DataType binary : new DataType[] { DataType.BINARY, DataType.VARBINARY, DataType.BLOB,
				DataType.LONGVARBINARY }) {
			getDbDataTypes().getDbType(binary).setJdbcTypeHandler(new DolphinBinaryJdbcTypeHandler(binary));
		}
		getDbDataTypes().addEnum();
		getDbDataTypes().addSet();
	}

	/**
	 * dolphin writes the names of constraints and indexes in lower case, even
	 * backquoted ones. A name with an upper-case letter was therefore made by
	 * the server, for example {@code Order_pkey} for a table {@code Order}; DDL
	 * leaves it out so that the server makes the same name again.
	 *
	 * @param name a constraint or index name
	 * @return whether the server made the name
	 */
	public static boolean isServerGeneratedName(final String name) {
		return name != null && !name.equals(name.toLowerCase(Locale.ROOT));
	}

	@Override
	public OpenGaussBSqlBuilder createSqlBuilder() {
		return new OpenGaussBSqlBuilder(this);
	}

	@Override
	public DefaultExpressionSupport getDefaultExpressionSupport() {
		return new MySqlModeDefaultExpressionSupport(this);
	}

	@Override
	public <T> T withMetadataConnection(final Connection connection, final Function<Connection, T> query) {
		return DolphinMetadataConnection.run(connection, query);
	}

	/**
	 * The driver's metadata queries run with the session settings they need; see
	 * {@link DolphinMetadataConnection#metaData(Connection)}.
	 */
	@Override
	public java.sql.DatabaseMetaData getJdbcMetaData(final Connection connection) throws java.sql.SQLException {
		return DolphinMetadataConnection.metaData(connection);
	}

	@Override
	public String getCharacterLengthFunction() {
		return "CHAR_LENGTH";
	}

	/** The MySQL semantics of dolphin, as measured on openGauss 7.0.0-RC3. */
	private static final class MySqlModeDefaultExpressionSupport extends PostgresDefaultExpressionSupport {
		MySqlModeDefaultExpressionSupport(final Dialect dialect) {
			super(dialect);
		}

		@Override
		public boolean pipesConcatenate() {
			return false;
		}

		@Override
		public boolean concatFunctionIgnoresNull() {
			return false;
		}

		@Override
		public String characterLengthFunction() {
			return "CHAR_LENGTH";
		}

		@Override
		public boolean lengthCountsBytes() {
			return true;
		}

		@Override
		public boolean integerDivisionTruncates() {
			return false;
		}

		@Override
		public boolean subtractsDatesToDays() {
			return false;
		}

		@Override
		public boolean numberAddsDays() {
			return false;
		}
	}
}
