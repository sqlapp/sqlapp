/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.DomainReferenceSemantics;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.data.schemas.TypeStructure;

class Db2NamedTypeReferencesTest {

	@Test
	void typedColumnAndRowAttributeRenderQuotedAndFollowRename() {
		final var dialect = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final Schema schema = new Schema("APP");
		schema.setDialect(dialect);

		final Domain money = new Domain("MONEY_T").setDataType(DataType.INT);
		money.getSpecifics().put("METATYPE", "T");
		schema.getDomains().add(money);

		final Type rowType = new Type("ADDR_ROW").setMetaType(Type.MetaType.Row);
		rowType.getColumns().add(new TypeColumn("AMT").setDataType(DataType.DOMAIN).setDomainName("MONEY_T")
				.setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME));
		schema.getTypes().add(rowType);

		final Table table = new Table("ORDERS");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT));
		// Omit schema on table column to verify effective schema qualification
		table.getColumns().add(new Column("ADDR").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("ADDR_ROW")));
		schema.getTables().add(table);

		money.setName("CURRENCY_T");
		rowType.setName("POSTAL_ROW");

		final String typeSql = dialect.createSqlFactoryRegistry().createSql(rowType, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(typeSql.contains("\"APP\".\"CURRENCY_T\""), typeSql);

		final String tableSql = dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE).getFirst()
				.getSqlText();
		assertTrue(tableSql.contains("\"APP\".\"POSTAL_ROW\""), tableSql);
	}

	@Test
	void mixedSharedReferenceAndDb2SpecificsRowDependenciesOrderCba() {
		final var dialect = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final Schema schema = new Schema("APP");
		schema.setDialect(dialect);

		// A -> B via shared TypeStructure, B -> C via existing Db2 specifics => required order: C, B, A
		final Type a = new Type("A_ROW").setMetaType(Type.MetaType.Row);
		a.getColumns().add(new TypeColumn("F_B").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("B_ROW")));

		final Type b = new Type("B_ROW").setMetaType(Type.MetaType.Row);
		final TypeColumn bField = new TypeColumn("F_C").setDataType(DataType.OTHER);
		bField.getSpecifics().put("DB2_TYPE_SCHEMA", "APP");
		bField.getSpecifics().put("TYPENAME", "C_ROW");
		b.getColumns().add(bField);

		final Type c = new Type("C_ROW").setMetaType(Type.MetaType.Row);
		c.getColumns().add(new TypeColumn("V").setDataType(DataType.INT));

		schema.getTypes().add(a);
		schema.getTypes().add(b);
		schema.getTypes().add(c);

		final List<String> sqls = dialect.createSqlFactoryRegistry().createSql(schema, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList();
		int cIdx = -1, bIdx = -1, aIdx = -1;
		for (int i = 0; i < sqls.size(); i++) {
			final String s = sqls.get(i);
			if (s.startsWith("CREATE TYPE \"APP\".\"C_ROW\"")) cIdx = i;
			if (s.startsWith("CREATE TYPE \"APP\".\"B_ROW\"")) bIdx = i;
			if (s.startsWith("CREATE TYPE \"APP\".\"A_ROW\"")) aIdx = i;
		}
		assertTrue(cIdx >= 0 && bIdx >= 0 && aIdx >= 0, sqls.toString());
		assertTrue(cIdx < bIdx && bIdx < aIdx, "Expected C_ROW < B_ROW < A_ROW: " + sqls);
	}

	@Test
	void directDb2CreateTypeFactoryRejectsConflictingTypeAndDomainOnTypeColumn() {
		final var dialect = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final Schema schema = new Schema("APP");
		schema.setDialect(dialect);
		final Type conflicting = new Type("BAD_ROW").setMetaType(Type.MetaType.Row);
		conflicting.getColumns().add(new TypeColumn("X").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("APP", "T1")).setDomainName("D1"));
		schema.getTypes().add(conflicting);

		final dev.sqlapp.data.db.sql.SqlFactory<Type> factory = dialect.createSqlFactoryRegistry()
				.getSqlFactory(conflicting, SqlType.CREATE);
		assertThrows(IllegalArgumentException.class, () -> factory.createSql(conflicting));
	}

	@Test
	void catalogCreateOrdersCrossSchemaMixedSharedAndDb2SpecificsDependenciesCba() {
		final var dialect = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final Catalog catalog = new Catalog("CAT");
		catalog.setDialect(dialect);
		final Schema sa = new Schema("SA");
		final Schema sb = new Schema("SB");
		final Schema sc = new Schema("SC");
		catalog.getSchemas().add(sa);
		catalog.getSchemas().add(sb);
		catalog.getSchemas().add(sc);

		// SA.A -> SB.B (shared TypeStructure), SB.B -> SC.C (Db2 specifics) => required order: SC.C, SB.B, SA.A
		final Type a = new Type("A").setMetaType(Type.MetaType.Row);
		a.getColumns().add(new TypeColumn("F_B").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("SB", "B")));
		sa.getTypes().add(a);

		final Type b = new Type("B").setMetaType(Type.MetaType.Row);
		final TypeColumn bField = new TypeColumn("F_C").setDataType(DataType.OTHER);
		bField.getSpecifics().put("DB2_TYPE_SCHEMA", "SC");
		bField.getSpecifics().put("TYPENAME", "C");
		b.getColumns().add(bField);
		sb.getTypes().add(b);

		final Type c = new Type("C").setMetaType(Type.MetaType.Row);
		c.getColumns().add(new TypeColumn("V").setDataType(DataType.INT));
		sc.getTypes().add(c);

		final List<String> sqls = dialect.createSqlFactoryRegistry().createSql(catalog, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList();
		int cIdx = -1, bIdx = -1, aIdx = -1;
		for (int i = 0; i < sqls.size(); i++) {
			final String s = sqls.get(i);
			if (s.startsWith("CREATE TYPE \"SC\".\"C\"")) cIdx = i;
			if (s.startsWith("CREATE TYPE \"SB\".\"B\"")) bIdx = i;
			if (s.startsWith("CREATE TYPE \"SA\".\"A\"")) aIdx = i;
		}
		assertTrue(cIdx >= 0 && bIdx >= 0 && aIdx >= 0, sqls.toString());
		assertTrue(cIdx < bIdx && bIdx < aIdx, "Expected SC.C < SB.B < SA.A: " + sqls);
	}

	@Test
	void catalogCreateHandlesAcyclicObjectsAcrossCyclicSchemaDependencies() {
		final var dialect = DialectResolver.getInstance().getDialect("db2", 11, 5);
		final Catalog catalog = new Catalog("CAT");
		catalog.setDialect(dialect);
		final Schema sa = new Schema("SA");
		final Schema sb = new Schema("SB");
		catalog.getSchemas().add(sa);
		catalog.getSchemas().add(sb);

		// SA.BASE_T (Domain) <- SB.MID_ROW (Type) <- SA.TOP_ROW (Type)
		// Schemas SA <-> SB are cyclic, but objects are acyclic: SA.BASE_T, SB.MID_ROW, SA.TOP_ROW
		final Domain base = new Domain("BASE_T").setDataType(DataType.INT);
		base.getSpecifics().put("DB2_OBJECT_TYPE", "DATA_TYPE");
		base.getSpecifics().put("METATYPE", "T");
		base.getSpecifics().put("SOURCENAME", "INTEGER");
		base.getSpecifics().put("TYPERULES", "S");
		sa.getDomains().add(base);

		final Type mid = new Type("MID_ROW").setMetaType(Type.MetaType.Row);
		mid.getColumns().add(new TypeColumn("B").setDataType(DataType.DOMAIN).setDomainSchemaName("SA")
				.setDomainName("BASE_T").setDomainReferenceSemantics(DomainReferenceSemantics.TYPE_NAME));
		sb.getTypes().add(mid);

		final Type top = new Type("TOP_ROW").setMetaType(Type.MetaType.Row);
		top.getColumns().add(new TypeColumn("M").setDataType(DataType.OTHER)
				.setTypeStructure(TypeStructure.namedType("SB", "MID_ROW")));
		sa.getTypes().add(top);

		final List<String> sqls = dialect.createSqlFactoryRegistry().createSql(catalog, SqlType.CREATE).stream()
				.map(SqlOperation::getSqlText).toList();

		int saShell = -1, sbShell = -1, baseIdx = -1, midIdx = -1, topIdx = -1;
		for (int i = 0; i < sqls.size(); i++) {
			final String s = sqls.get(i);
			if (s.startsWith("CREATE SCHEMA") && s.contains("SA")) saShell = i;
			if (s.startsWith("CREATE SCHEMA") && s.contains("SB")) sbShell = i;
			if (s.startsWith("CREATE TYPE \"SA\".\"BASE_T\"")) baseIdx = i;
			if (s.startsWith("CREATE TYPE \"SB\".\"MID_ROW\"")) midIdx = i;
			if (s.startsWith("CREATE TYPE \"SA\".\"TOP_ROW\"")) topIdx = i;
		}
		assertTrue(saShell >= 0 && sbShell >= 0 && baseIdx >= 0 && midIdx >= 0 && topIdx >= 0, sqls.toString());
		assertTrue(Math.max(saShell, sbShell) < baseIdx, "All schema shells must precede objects: " + sqls);
		assertTrue(baseIdx < midIdx && midIdx < topIdx, "Expected BASE_T < MID_ROW < TOP_ROW: " + sqls);
	}
}
