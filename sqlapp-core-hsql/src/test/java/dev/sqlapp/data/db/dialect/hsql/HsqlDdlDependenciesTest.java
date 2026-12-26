/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies.Dependency;
import dev.sqlapp.data.db.dialect.hsql.HsqlDdlDependencies.ObjectId;

class HsqlDdlDependenciesTest {
	@Test
	void rejectsStaleUnknownAndCyclicDependenciesBeforeReturningSql() {
		var schema = new Schema("APP");
		var a = new Table("A").setSchemaName("APP");
		var b = new Table("B").setSchemaName("APP");
		var idA = new ObjectId("RELATION", "APP", "A");
		var idB = new ObjectId("RELATION", "APP", "B");
		HsqlDdlDependencies.set(schema, List.of(new Dependency(idA, idB), new Dependency(idB, idA)));
		var operations = List.of(new SqlOperation("CREATE A", SqlType.CREATE, a),
				new SqlOperation("CREATE B", SqlType.CREATE, b));
		assertThrows(IllegalArgumentException.class, () -> HsqlDdlDependencies.order(operations, List.of(schema)));
		assertThrows(IllegalArgumentException.class, () -> HsqlDdlDependencies.set(schema,
				List.of(new Dependency(idA, new ObjectId("UNKNOWN", "APP", "B")))));
		var renamed = schema.clone().setName("RENAMED");
		assertThrows(IllegalArgumentException.class, () -> HsqlDdlDependencies.get(renamed));
		schema.getSpecifics().put(HsqlDdlDependencies.SPECIFICS_KEY,
				"{\"format\":2,\"schema\":\"APP\",\"dependencies\":[]}");
		assertThrows(IllegalArgumentException.class, () -> HsqlDdlDependencies.get(schema));
	}

	@Test
	void preservesOrderForUnrelatedObjectsAndAcceptsExternalPrerequisites() {
		var schema = new Schema("APP");
		HsqlDdlDependencies.set(schema, List
				.of(new Dependency(new ObjectId("RELATION", "APP", "A"), new ObjectId("RELATION", "EXTERNAL", "T"))));
		var a = new Table("A").setSchemaName("APP");
		var b = new Table("B").setSchemaName("APP");
		var operations = List.of(new SqlOperation("A", SqlType.CREATE, a), new SqlOperation("B", SqlType.CREATE, b));
		assertEquals(operations, HsqlDdlDependencies.order(operations, List.of(schema)));
		var grant = new SqlOperation("GRANT SELECT", SqlType.GRANT, new dev.sqlapp.data.schemas.Catalog("PUBLIC"));
		assertEquals(List.of(operations.get(0), grant),
				HsqlDdlDependencies.order(List.of(grant, operations.get(0)), List.of(schema)));
	}

	@Test
	void ordersAnUnnamedSchemaWithUnqualifiedNames() {
		// An unnamed Schema generates unqualified DDL for the session's current schema.
		var schema = new Schema();
		var child = new Table("CHILD");
		child.getColumns()
				.add(new dev.sqlapp.data.schemas.Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		child.getColumns().add(
				new dev.sqlapp.data.schemas.Column("PARENT_ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		var parent = new Table("PARENT");
		parent.getColumns()
				.add(new dev.sqlapp.data.schemas.Column("ID").setDataType(dev.sqlapp.data.db.datatype.DataType.INT));
		parent.setPrimaryKey("PK_PARENT", parent.getColumns().get("ID"));
		schema.getTables().add(child);
		schema.getTables().add(parent);
		child.getConstraints().addForeignKeyConstraint("FK_CHILD", child.getColumns().get("PARENT_ID"),
				parent.getColumns().get("ID"));
		var registry = dev.sqlapp.data.db.dialect.DialectResolver.getInstance()
				.getDialect("HSQL Database Engine", 2, 7, null).createSqlFactoryRegistry();
		var sql = registry.createSql(schema, SqlType.CREATE).stream().map(SqlOperation::getSqlText).toList();
		int createParent = indexOf(sql, "CREATE TABLE PARENT");
		int createChild = indexOf(sql, "CREATE TABLE CHILD");
		int foreignKey = indexOf(sql, "FK_CHILD");
		assertTrue(createParent >= 0 && createChild >= 0 && foreignKey > createParent && foreignKey > createChild,
				String.join("\n", sql));
		assertTrue(sql.stream().noneMatch(text -> text.contains("null.")), String.join("\n", sql));
	}

	private static int indexOf(List<String> sql, String text) {
		for (int i = 0; i < sql.size(); i++) {
			if (sql.get(i).replace("\"", "").contains(text))
				return i;
		}
		return -1;
	}
}
