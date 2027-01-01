/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.common;

import dev.sqlapp.data.db.datatype.util.LengthColumnTypeMatcher;
import dev.sqlapp.data.db.dialect.IdentifierSyntax;
import dev.sqlapp.data.db.dialect.db2.Db2;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.jdbc.sql.count.CountSqlSyntax;

/**
 * Shared basic host support, deliberately independent of the LUW
 * registry/readers.
 */
public abstract class AbstractDb2HostDialect extends Db2 {

	private static final long serialVersionUID = 1L;

	protected AbstractDb2HostDialect() {
		super(null);
	}

	/**
	 * Documentation-verified single-row {@code MERGE INTO ... USING (SELECT CAST(...) FROM SYSIBM.SYSDUMMY1)}
	 * (IBM i 7.4–7.6 and Db2 for z/OS 12 FL500+ / 13). IBM i 7.5 is exercised by
	 * the IBM i external suite; other host targets remain documentation-verified.
	 */
	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}

	/**
	 * Documentation-verified {@code SELECT COUNT_BIG(*) FROM (...) sqlapp_count}
	 * wrapper (IBM i 7.4–7.6 and Db2 for z/OS 12 / 13). IBM i 7.5 is exercised by
	 * the IBM i external suite; other host targets remain documentation-verified.
	 */
	@Override
	public CountSqlSyntax getCountSqlSyntax() {
		return CountSqlSyntax.builder().countExpression("COUNT_BIG(*)").lexicalSettings(getSqlLexicalSettings())
				.build();
	}

	/** Host product family; selects platform-specific catalog and DDL grammar. */
	public enum Platform {
		ZOS, IBM_I
	}

	/**
	 * @return the host product family of this dialect
	 */
	public abstract Platform getPlatform();

	protected long maxCharLength() {
		return 255;
	}

	protected long maxVarcharLength() {
		return 32704;
	}

	protected long maxGraphicLength() {
		return 127;
	}

	protected long maxVargraphicLength() {
		return 16352;
	}

	protected int maxDecimalPrecision() {
		return 31;
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addRowId(type -> type.setOctetSize(40L));
		getDbDataTypes().addChar(maxCharLength());
		getDbDataTypes().addVarchar(maxVarcharLength());
		getDbDataTypes().addNChar("GRAPHIC", maxGraphicLength(), type -> type.setLiteral("G'", "'"));
		getDbDataTypes().addNVarchar("VARGRAPHIC", maxVargraphicLength(), type -> type.setLiteral("G'", "'"));
		getDbDataTypes().addDecimal(type -> type.setDefaultPrecision(19).setDefaultScale(5)
				.setMaxPrecision(maxDecimalPrecision()).setMaxScale(maxDecimalPrecision()));
		getDbDataTypes().addNumeric(type -> type.setDefaultPrecision(19).setDefaultScale(5)
				.setMaxPrecision(maxDecimalPrecision()).setMaxScale(maxDecimalPrecision()));
	}

	/**
	 * Uses the native binary string types instead of the Db2 LUW FOR BIT DATA
	 * types. FOR BIT DATA columns read from the catalog remain CHAR/VARCHAR with
	 * CODEPAGE 0, so their DDL keeps the original spelling.
	 */
	@Override
	protected void registerBinaryStringTypes() {
		getDbDataTypes().addBinary("BINARY", maxCharLength(), type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("CHAR(ACTER)?", "FOR\\s+BIT\\s+DATA"));
			// Db2 uses length 1 when BINARY is declared without a length.
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'00'").setDefaultLength(1);
		});
		getDbDataTypes().addVarBinary("VARBINARY", maxVarcharLength(), type -> {
			type.addColumnTypeMatcher(new LengthColumnTypeMatcher("VARCHAR", "FOR\\s+BIT\\s+DATA"));
			// A missing length uses the maximum so data of unknown size is not truncated.
			type.setLiteral("X'", "'").setDefaultValueLiteral("X'00'").setDefaultLength(maxVarcharLength());
		});
		// Deprecated: resolves to VARBINARY up to the VARBINARY maximum, then BLOB.
		getDbDataTypes().addLongVarBinary("LONG VARCHAR FOR BIT DATA", maxVarcharLength(), type -> {
			type.setDefaultLength(maxVarcharLength()).setCreateFormat("LONG VARCHAR FOR BIT DATA").setLiteral("X'", "'")
					.setDefaultValueLiteral("X'00'")
					.setDeprecated(getDbDataTypes().getDbTypeStrict(dev.sqlapp.data.db.datatype.DataType.VARBINARY));
		});
	}

	/**
	 * Host Db2 names are always quoted.
	 */
	@Override
	protected IdentifierSyntax createIdentifierSyntax() {
		return new IdentifierSyntax() {
			@Override
			public boolean needQuote(final String name) {
				return name != null && !name.isEmpty() && !isQuoted(name);
			}
		};
	}

	@Override
	public boolean supportsIdentity() {
		return true;
	}

	/** z/OS has implicit NO ACTION for updates; IBM i exposes ON UPDATE. */
	public boolean supportsExplicitUpdateRule() {
		return false;
	}

	@Override
	public boolean supportsDropCascade() {
		return false;
	}

	@Override
	public boolean supportsRuleOnDelete(CascadeRule rule) {
		return rule == CascadeRule.None || rule == CascadeRule.Restrict || rule == CascadeRule.Cascade
				|| rule == CascadeRule.SetNull;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		var registry = new SimpleSqlFactoryRegistry(this);
		registry.getOptions().setCreateIfNotExists(false);
		registry.registerSqlFactory(Table.class, SqlType.CREATE, Db2HostCreateTableFactory.class);
		registry.registerSqlFactory(Table.class, SqlType.MERGE,
				dev.sqlapp.data.db.dialect.db2.sql.Db2MergeFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.CREATE,
				dev.sqlapp.data.db.dialect.db2.sql.Db2CreateViewFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Sequence.class, SqlType.CREATE,
				Db2HostCreateSequenceFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, SqlType.CREATE,
				Db2HostCreateSynonymFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, SqlType.DROP,
				Db2HostCreateSynonymFactory.Drop.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, SqlType.CREATE, Db2HostDomainFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, SqlType.DROP,
				Db2HostDomainFactory.Drop.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.CREATE,
				Db2HostCreateIndexFactory.class);
		registerAlterAndDrop(registry);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Constant.class, SqlType.CREATE,
				Db2HostVariables.Create.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Constant.class, SqlType.DROP, Db2HostVariables.Drop.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Constant.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Sequence.class, SqlType.SEQUENCE_NEXT_VALUES,
				Db2HostSequenceNextValuesFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.MaterializedView.class, SqlType.CREATE,
				dev.sqlapp.data.db.dialect.db2.sql.Db2CreateMaterializedViewFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.MaterializedView.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropMaterializedViewFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Mask.class, SqlType.CREATE, Db2HostCreateMaskFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Schema.class, SqlType.CREATE,
				Db2HostCreateSchemaFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Procedure.class, SqlType.CREATE,
				Db2HostDefinitionFactories.ProcedureCreate.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.CREATE,
				Db2HostDefinitionFactories.FunctionCreate.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Trigger.class, SqlType.CREATE,
				Db2HostDefinitionFactories.TriggerCreate.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
				Db2HostPrivilegeFactories.GrantObject.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.CREATE,
				Db2HostPrivilegeFactories.GrantObject.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
				Db2HostPrivilegeFactories.RevokeObject.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT,
				Db2HostPrivilegeFactories.GrantColumn.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE,
				Db2HostPrivilegeFactories.RevokeColumn.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.GRANT,
				Db2HostPrivilegeFactories.GrantRoutine.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.REVOKE,
				Db2HostPrivilegeFactories.RevokeRoutine.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.SchemaPrivilege.class, SqlType.CREATE,
				Db2HostPrivilegeFactories.GrantSchema.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.SchemaPrivilege.class, SqlType.GRANT,
				Db2HostPrivilegeFactories.GrantSchema.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.SchemaPrivilege.class, SqlType.REVOKE,
				Db2HostPrivilegeFactories.RevokeSchema.class);
		return registry;
	}

	/**
	 * Diff support: host-correct ALTER and DROP. Additions and removals reuse the
	 * registered CREATE/DROP factories; unsupported in-place changes fail.
	 */
	private static void registerAlterAndDrop(SimpleSqlFactoryRegistry registry) {
		registry.registerSqlFactory(Table.class, SqlType.ALTER, Db2HostAlterTableFactory.class);
		registry.registerSqlFactory(Table.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropTableFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.ALTER,
				Db2HostAlterFactories.AlterIndex.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropIndexFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Sequence.class, SqlType.ALTER,
				Db2HostAlterFactories.AlterSequence.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Sequence.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropSequenceFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropViewFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.MaterializedView.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Trigger.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Trigger.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.db2.sql.Db2DropTriggerFactory.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, SqlType.ALTER,
				Db2HostAlterFactories.CommentOnly.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Mask.class, SqlType.ALTER,
				Db2HostAlterFactories.AlterMask.class);
		registry.registerSqlFactory(dev.sqlapp.data.schemas.Mask.class, SqlType.DROP,
				Db2HostAlterFactories.DropMask.class);
	}

	@Override
	public Db2HostSqlBuilder createSqlBuilder() {
		return new Db2HostSqlBuilder(this);
	}

}
