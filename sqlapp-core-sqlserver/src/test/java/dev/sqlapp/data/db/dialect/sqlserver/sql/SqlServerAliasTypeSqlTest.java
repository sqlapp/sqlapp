package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

class SqlServerAliasTypeSqlTest {
	private static String sql(Domain domain, int major, SqlType type) {
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		registry.getOptions().setForceQuoteNames(true);
		return registry.createSqlRequired(domain, type).getFirst().getSqlText();
	}
	private static Domain domain(DataType type) { return new Domain("type].名").setSchemaName("schema].名").setDataType(type); }

	@ParameterizedTest
	@ValueSource(ints = {9,10,11,12,13,14,15,16,17})
	void generatesAliasCreateDropWithTypeParameters(int major) {
		var d = domain(DataType.DECIMAL).setLength(21).setScale(4).setNotNull(true);
		assertEquals("CREATE TYPE [schema]].名].[type]].名] FROM DECIMAL(21,4) NOT NULL", sql(d, major, SqlType.CREATE));
		assertEquals("DROP TYPE [schema]].名].[type]].名]", sql(d, major, SqlType.DROP));
		assertEquals("CREATE TYPE [schema]].名].[type]].名] FROM NVARCHAR(21) NULL",
				sql(domain(DataType.NVARCHAR).setLength(21), major, SqlType.CREATE));
		assertTrue(sql(domain(DataType.VARCHAR).setLength((1L<<31)-1),major,SqlType.CREATE).contains("VARCHAR(MAX)"));
		assertTrue(DialectResolver.getInstance().getDialect("Microsoft SQL Server",major,0,0).supportsDomain());
	}

	@Test
	void temporalPrecisionIncludesZeroAndStartsAt2008() {
		for (var type : List.of(DataType.TIME,DataType.TIMESTAMP,DataType.TIMESTAMP_WITH_TIMEZONE)) {
			for(int p : new int[]{0,3,7}) {
				var d = domain(type).setLength(p);
				assertTrue(sql(d,10,SqlType.CREATE).contains("("+p+")"));
				assertThrows(IllegalArgumentException.class,()->sql(d,9,SqlType.CREATE));
			}
		}
	}
	@Test
	void olderDialectUnchangedAndSchemaDecorationOptional() {
		var older = DialectResolver.getInstance().getDialect("Microsoft SQL Server",8,0,0);
		assertFalse(older.supportsDomain());
		assertFalse(older.createSqlFactoryRegistry().getSqlFactory(domain(DataType.INT),SqlType.CREATE) instanceof SqlServer2005CreateDomainFactory);
		var registry = DialectResolver.getInstance().getDialect("Microsoft SQL Server",17,0,0).createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(false);
		assertTrue(registry.createSqlRequired(domain(DataType.INT),SqlType.CREATE).getFirst().getSqlText().startsWith("CREATE TYPE [type]].名] FROM INT"));
	}
	@Test
	void rejectsUnsupportedFeaturesAndInvalidSizes() {
		for(var type:List.of(DataType.OTHER,DataType.SQLXML,DataType.ROWVERSION,DataType.GEOMETRY))
			assertThrows(IllegalArgumentException.class,()->sql(domain(type),17,SqlType.CREATE));
		for(var d:List.of(domain(DataType.INT).setDefaultValue("1"),domain(DataType.INT).setCheck("VALUE>0"),
				domain(DataType.INT).setIdentity(true),domain(DataType.INT).setArrayDimension(1),
				domain(DataType.INT).setDataTypeName("bad; DROP TABLE x"),domain(DataType.DECIMAL).setLength(39),
				domain(DataType.DECIMAL).setLength(10).setScale(11),domain(DataType.NVARCHAR).setLength(4001),
				domain(DataType.TIME).setLength(8),domain(DataType.FLOAT).setLength(54)))
			assertThrows(IllegalArgumentException.class,()->sql(d,17,SqlType.CREATE));
		for(String key:List.of("has_bound_default","has_bound_rule","assembly_name","rule_name","unknown")) {
			var d=domain(DataType.INT);d.getSpecifics().put(key,"present");
			assertThrows(IllegalArgumentException.class,()->sql(d,17,SqlType.CREATE));
		}
	}
	@Test
	void preservesCollationByGuardAndGeneratesColumnDomainReferences() {
		assertTrue(sql(domain(DataType.VARCHAR).setLength(20).setCollation("Latin'quoted"),17,SqlType.CREATE)
				.contains("N'Latin''quoted' BEGIN CREATE TYPE"));
		var dialect=DialectResolver.getInstance().getDialect("Microsoft SQL Server",17,0,0);
		var table=new Table("target").setSchemaName("dbo");
		table.getColumns().add(new Column("value").setDomain(domain(DataType.INT)));
		var result=dialect.createSqlFactoryRegistry().createSqlRequired(table,SqlType.CREATE);
		assertTrue(result.getFirst().getSqlText().contains("[schema]].名].[type]].名]"),result.toString());
		table.getColumns().getFirst().setDomainReferenceSemantics(DomainReferenceSemantics.ASSOCIATION).setDataType(DataType.INT);
		assertThrows(IllegalArgumentException.class,()->dialect.createSqlFactoryRegistry().createSqlRequired(table,SqlType.CREATE));
	}
}
