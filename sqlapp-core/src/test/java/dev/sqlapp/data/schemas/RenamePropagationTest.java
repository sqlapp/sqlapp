/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import dev.sqlapp.data.db.datatype.DataType;

/**
 * Renaming a column, table or schema keeps the keys, indexes and other objects
 * that refer to it referring to it: on a model built in code, read from XML and
 * cloned.
 */
class RenamePropagationTest {

	static Stream<Arguments> models() {
		return Stream.of(Arguments.of("built", (UnaryOperator<Catalog>) c -> c),
				Arguments.of("xml", (UnaryOperator<Catalog>) RenamePropagationTest::xml),
				Arguments.of("clone", (UnaryOperator<Catalog>) Catalog::clone));
	}

	private static Catalog xml(Catalog catalog) {
		try {
			StringWriter writer = new StringWriter();
			catalog.writeXml(writer);
			Catalog restored = new Catalog();
			restored.loadXml(new StringReader(writer.toString()));
			return restored;
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static Catalog build() {
		Catalog catalog = new Catalog("CAT");
		Schema app = new Schema("APP");
		Schema other = new Schema("OTHER");
		catalog.getSchemas().add(app);
		catalog.getSchemas().add(other);
		Table parent = new Table("P");
		app.getTables().add(parent);
		Column id = new Column("ID").setDataType(DataType.INT);
		Column code = new Column("CODE").setDataType(DataType.VARCHAR).setLength(10);
		parent.getColumns().add(id);
		parent.getColumns().add(code);
		parent.setPrimaryKey("PK_P", id);
		parent.getConstraints().addUniqueConstraint("UK_P", code);
		parent.getConstraints().addNotNullConstraint("NN_P", code);
		parent.getIndexes().add("IX_P", code).getIncludedColumns().add(new ReferenceColumn(id));
		parent.toPartitioning(p -> p.setPartitioningType(PartitioningType.Range).getPartitioningColumns().add(id));

		Table child = new Table("C");
		app.getTables().add(child);
		Column cid = new Column("CID").setDataType(DataType.INT);
		Column pid = new Column("PID").setDataType(DataType.INT);
		child.getColumns().add(cid);
		child.getColumns().add(pid);
		child.setPrimaryKey("PK_C", cid);
		child.getConstraints().addForeignKeyConstraint("FK_C", pid, id);
		child.getIndexes().add("IX_C", pid);

		Table remote = new Table("R");
		other.getTables().add(remote);
		Column rpid = new Column("RPID").setDataType(DataType.INT);
		remote.getColumns().add(rpid);
		remote.getConstraints().addForeignKeyConstraint("FK_R", rpid, id);

		Trigger trigger = new Trigger("TR_P");
		trigger.setTableName("P");
		app.getTriggers().add(trigger);
		MaterializedViewLog log = new MaterializedViewLog("ML_P");
		app.getMaterializedViewLogs().add(log);
		log.setMasterTableName("P");
		log.getColumns().add("CODE");

		Table partition = new Table("P_1");
		app.getTables().add(partition);
		partition.getColumns().add(new Column("ID").setDataType(DataType.INT));
		PartitionParent partitionParent = new PartitionParent();
		partitionParent.setTableName("P");
		partition.setPartitionParent(partitionParent);

		Table inheritor = new Table("INH");
		app.getTables().add(inheritor);
		inheritor.getInherits().add(new Table("P"));
		return catalog;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("models")
	void columnTableAndSchemaRenamesPropagate(String mode, UnaryOperator<Catalog> copy) {
		Catalog catalog = copy.apply(build());
		Schema app = catalog.getSchemas().get("APP");
		Table parent = app.getTables().get("P");
		Table child = app.getTables().get("C");
		Table remote = catalog.getSchemas().get("OTHER").getTables().get("R");
		ForeignKeyConstraint fk = child.getConstraints().getForeignKeyConstraints().get(0);
		ForeignKeyConstraint remoteFk = remote.getConstraints().getForeignKeyConstraints().get(0);
		Index index = parent.getIndexes().get("IX_P");
		MaterializedViewLog log = app.getMaterializedViewLogs().get("ML_P");

		parent.getColumns().get("ID").setName("ID2");
		parent.getColumns().get("CODE").setName("CODE2");
		child.getColumns().get("PID").setName("PID2");
		assertAll(() -> assertEquals("ID2", parent.getPrimaryKeyConstraint().getColumns().get(0).getName()),
				() -> assertEquals("CODE2",
						parent.getConstraints().getUniqueConstraints(u -> !u.isPrimaryKey()).get(0).getColumns().get(0)
								.getName()),
				() -> assertEquals("CODE2", parent.getConstraints().getNotNullConstraints().get(0).getColumnName()),
				() -> assertEquals("CODE2", index.getColumns().get(0).getName()),
				() -> assertEquals("ID2", index.getIncludedColumns().get(0).getName()),
				() -> assertEquals("ID2", parent.getPartitioning().getPartitioningColumns().get(0).getName()),
				() -> assertEquals("PID2", fk.getColumns().getFirst().getName()),
				() -> assertEquals("ID2", fk.getRelatedColumns().get(0).getName()),
				() -> assertEquals("PID2", child.getIndexes().get("IX_C").getColumns().get(0).getName()),
				() -> assertEquals("ID2", remoteFk.getRelatedColumns().get(0).getName()),
				// a column rename must not detach a key from its target schema
				() -> assertEquals("APP", remoteFk.getRelatedTableSchemaName()),
				() -> assertSame(parent, remoteFk.getRelatedTable()),
				() -> assertEquals("CODE2", log.getColumns().get(0).getName()),
				() -> assertSame(index.getColumns().get("CODE2"), index.getColumns().get(0)));

		parent.getColumns().get("ID2").setName("ID3");
		assertAll(() -> assertEquals("ID3", fk.getRelatedColumns().get(0).getName()),
				() -> assertEquals("ID3", remoteFk.getRelatedColumns().get(0).getName()),
				() -> assertEquals("ID3", parent.getPrimaryKeyConstraint().getColumns().get(0).getName()));

		parent.setName("P2");
		assertAll(() -> assertEquals("P2", fk.getRelatedTableName()), () -> assertSame(parent, fk.getRelatedTable()),
				() -> assertEquals("P2", remoteFk.getRelatedTableName()),
				() -> assertSame(parent, remoteFk.getRelatedTable()),
				() -> assertEquals("P2", parent.getPrimaryKeyConstraint().getTableName()),
				() -> assertEquals("P2", index.getTableName()),
				() -> assertEquals("P2", app.getTriggers().get("TR_P").getTableName()),
				() -> assertEquals("P2", log.getMasterTableName()),
				() -> assertEquals("P2", app.getTables().get("P_1").getPartitionParent().getTableName()),
				() -> assertEquals("P2", app.getTables().get("INH").getInherits().get(0).getName()),
				() -> assertSame(parent, app.getTables().get("P2")));

		app.setName("APP2");
		assertAll(() -> assertEquals("APP2", remoteFk.getRelatedTableSchemaName()),
				() -> assertSame(parent, remoteFk.getRelatedTable()),
				() -> assertSame(app, catalog.getSchemas().get("APP2")));
	}

	private static Catalog buildWithGrants() {
		Catalog catalog = build();
		Schema app = catalog.getSchemas().get("APP");
		catalog.getObjectPrivileges().add(new ObjectPrivilege().setSchemaName("APP").setObjectName("P")
				.setPrivilege("SELECT").setGranteeName("U"));
		catalog.getObjectPrivileges().add(new ObjectPrivilege().setSchemaName("OTHER").setObjectName("P")
				.setPrivilege("SELECT").setGranteeName("U"));
		catalog.getColumnPrivileges().add(new ColumnPrivilege().setSchemaName("APP").setTableName("P")
				.setColumnName("CODE").setPrivilege("UPDATE").setGranteeName("U"));
		catalog.getSchemaPrivileges()
				.add(new SchemaPrivilege().setSchemaName("APP").setPrivilege("USAGE").setGranteeName("U"));
		Projection projection = new Projection("PRJ_P").setTableName("P");
		projection.getColumns().add("CODE");
		projection.getSortColumns().add("ID");
		app.getProjections().add(projection);
		return catalog;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("models")
	void privilegesAndProjectionsFollowRenames(String mode, UnaryOperator<Catalog> copy) {
		Catalog catalog = copy.apply(buildWithGrants());
		Schema app = catalog.getSchemas().get("APP");
		Table parent = app.getTables().get("P");
		ObjectPrivilege tableGrant = catalog.getObjectPrivileges().get(0);
		ObjectPrivilege otherSchemaGrant = catalog.getObjectPrivileges().get(1);
		ColumnPrivilege columnGrant = catalog.getColumnPrivileges().get(0);
		Projection projection = app.getProjections().get("PRJ_P");

		parent.getColumns().get("CODE").setName("CODE2");
		parent.getColumns().get("ID").setName("ID2");
		assertAll(() -> assertEquals("CODE2", columnGrant.getColumnName()),
				() -> assertEquals("CODE2", projection.getColumns().get(0).getName()),
				() -> assertEquals("ID2", projection.getSortColumns().get(0).getName()));

		parent.setName("P2");
		assertAll(() -> assertEquals("P2", tableGrant.getObjectName()),
				() -> assertEquals("P", otherSchemaGrant.getObjectName()),
				() -> assertEquals("P2", columnGrant.getTableName()),
				() -> assertSame(columnGrant, catalog.getColumnPrivileges().find(columnGrant)),
				() -> assertEquals("P2", projection.getTableName()),
				() -> assertSame(parent, projection.resolveSourceTable()));

		app.setName("APP2");
		assertAll(() -> assertEquals("APP2", tableGrant.getSchemaName()),
				() -> assertEquals("OTHER", otherSchemaGrant.getSchemaName()),
				() -> assertEquals("APP2", columnGrant.getSchemaName()),
				() -> assertEquals("APP2", catalog.getSchemaPrivileges().get(0).getSchemaName()),
				() -> assertSame(parent, projection.resolveSourceTable()));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("models")
	void changingMaterializedViewLogMasterTableNameDoesNotRenameTable(String mode, UnaryOperator<Catalog> copy) {
		Catalog catalog = copy.apply(build());
		Schema app = catalog.getSchemas().get("APP");
		Table parent = app.getTables().get("P");
		MaterializedViewLog log = app.getMaterializedViewLogs().get("ML_P");
		assertSame(parent, log.getMasterTable());

		log.setMasterTableName("C");
		assertEquals("P", parent.getName());
		assertSame(parent, app.getTables().get("P"));
		assertSame(app.getTables().get("C"), log.getMasterTable());
	}
}
