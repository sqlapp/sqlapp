/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.JdbcTreeDataSession.TableOperationMode;
import dev.sqlapp.jdbc.sql.JdbcTreeDataValueVerificationResult.MismatchKind;

/**
 * Tests {@link JdbcTreeDataValueVerifier} and
 * {@link JdbcTreeDataCopySession#createValueVerifier}.
 */
class JdbcTreeDataValueVerifierTest {

	@Test
	void verifiesCopiedTreesWithExplicitSelectSqlMappingsAndGeneratedKeys() throws Exception {
		try (var connection = database()) {
			var model = schema(connection);
			var mapping = JdbcTreeDataColumnMapping.builder().exclude("ID").rename("CUSTOMER_CODE", "CUST_CODE")
					.convert("STATUS", "value == 'A' ? 'ACTIVE' : 'CLOSED'").build();
			var childMapping = JdbcTreeDataColumnMapping.builder().exclude("ID").exclude("ORDER_ID").build();

			var reader = new JdbcTreeDataSession(connection, List.of(model.srcOrder, model.srcItem));
			reader.setTableOperationMode(TableOperationMode.NONE);
			reader.select(model.srcOrder, "SELECT ID, ORDER_NO, CUSTOMER_CODE, STATUS, AMOUNT FROM SRC_ORDERS ORDER BY ID");
			reader.select(model.srcItem, "SELECT ID, ORDER_ID, SKU, QTY, NOTE FROM SRC_ITEMS ORDER BY ID");
			var writer = new JdbcTreeDataSession(connection, List.of(model.tgtOrder, model.tgtItem));
			writer.setTableOperationMode(TableOperationMode.INSERT);
			var copy = new JdbcTreeDataCopySession(reader, writer);
			copy.setProcessedRootHandler(rows -> {
			});
			copy.setColumnMapping(model.srcOrder, model.tgtOrder, mapping);
			copy.setColumnMapping(model.srcItem, model.tgtItem, childMapping);
			copy.execute(active -> {
				while (active.next(model.srcOrder)) {
					var root = active.getRow(model.srcOrder);
					var targetRoot = active.newCopy(root, model.tgtOrder);
					while (active.next(model.srcItem)) {
						var child = active.newCopy(active.getRow(model.srcItem), model.tgtItem);
						child.setParentRow(targetRoot);
					}
				}
			});
			connection.commit();

			var verifySource = new JdbcTreeDataSession(connection, List.of(model.srcOrder, model.srcItem));
			var verifyTarget = new JdbcTreeDataSession(connection, List.of(model.tgtOrder, model.tgtItem));
			try (var verifier = copy.createValueVerifier(verifySource, verifyTarget)) {
				verifier.setRootKeyColumns("ORDER_NO");
				verifier.selectSource(model.srcOrder,
						"SELECT ID, ORDER_NO, CUSTOMER_CODE, STATUS, AMOUNT FROM SRC_ORDERS ORDER BY ID");
				verifier.selectSource(model.srcItem, "SELECT ID, ORDER_ID, SKU, QTY, NOTE FROM SRC_ITEMS ORDER BY ID");
				verifier.selectTarget(model.tgtOrder,
						"SELECT ID, ORDER_NO, CUST_CODE, STATUS, AMOUNT FROM TGT_ORDERS ORDER BY ID");
				verifier.selectTarget(model.tgtItem, "SELECT ID, ORDER_ID, SKU, QTY, NOTE FROM TGT_ITEMS ORDER BY ID");

				var result = verifier.verify();
				assertTrue(result.isMatched(), () -> "Unexpected mismatches: " + result.mismatches());
				assertDoesNotThrow(result::assertMatched);
				assertEquals(2, result.tableResults().size());
				assertEquals(2, result.tableResults().get(0).sourceRows());
				assertEquals(2, result.tableResults().get(0).targetRows());
				assertEquals(3, result.tableResults().get(1).sourceRows());
				assertEquals(3, result.tableResults().get(1).targetRows());
			}
		}
	}

	@Test
	void detectsRootValueAndChildMultisetMismatches() throws Exception {
		try (var connection = database()) {
			var model = schema(connection);
			try (var st = connection.createStatement()) {
				// Target has ORD-1 with wrong AMOUNT, missing one duplicate child row and one extra child row;
				// ORD-2 is missing in target; ORD-3 is extra in target.
				st.execute("INSERT INTO TGT_ORDERS(ORDER_NO, CUST_CODE, STATUS, AMOUNT) VALUES "
						+ "('ORD-1', 'C01  ', 'ACTIVE', 999.99), "
						+ "('ORD-3', 'C99  ', 'CLOSED', 5.00)");
				st.execute("INSERT INTO TGT_ITEMS(ORDER_ID, SKU, QTY, NOTE) "
						+ "SELECT ID, 'ITEM-A', 2, 'ok' FROM TGT_ORDERS WHERE ORDER_NO = 'ORD-1'");
				st.execute("INSERT INTO TGT_ITEMS(ORDER_ID, SKU, QTY, NOTE) "
						+ "SELECT ID, 'ITEM-X', 1, 'extra' FROM TGT_ORDERS WHERE ORDER_NO = 'ORD-1'");
			}
			connection.commit();

			var mapping = JdbcTreeDataColumnMapping.builder().exclude("ID").rename("CUSTOMER_CODE", "CUST_CODE")
					.convert("STATUS", "value == 'A' ? 'ACTIVE' : 'CLOSED'").build();
			var childMapping = JdbcTreeDataColumnMapping.builder().exclude("ID").exclude("ORDER_ID").build();

			var verifySource = new JdbcTreeDataSession(connection, List.of(model.srcOrder, model.srcItem));
			var verifyTarget = new JdbcTreeDataSession(connection, List.of(model.tgtOrder, model.tgtItem));
			try (var verifier = new JdbcTreeDataValueVerifier(verifySource, verifyTarget)) {
				verifier.pair(model.srcOrder, model.tgtOrder).pair(model.srcItem, model.tgtItem)
						.setColumnMapping(model.srcOrder, model.tgtOrder, mapping)
						.setColumnMapping(model.srcItem, model.tgtItem, childMapping)
						.setRootKeyColumns("ORDER_NO");
				// Omitting selectSource/selectTarget exercises default generated SELECTs.
				var result = verifier.verify();
				assertFalse(result.isMatched());
				var kinds = result.mismatches().stream().map(m -> m.kind()).toList();
				assertTrue(kinds.contains(MismatchKind.VALUE_MISMATCH), "kinds=" + kinds);
				assertTrue(kinds.contains(MismatchKind.MISSING_IN_TARGET), "kinds=" + kinds);
				assertTrue(kinds.contains(MismatchKind.EXTRA_IN_TARGET), "kinds=" + kinds);
				assertTrue(kinds.contains(MismatchKind.CHILD_ROW_MISSING_IN_TARGET), "kinds=" + kinds);
				assertTrue(kinds.contains(MismatchKind.CHILD_ROW_EXTRA_IN_TARGET), "kinds=" + kinds);

				var failure = assertThrows(IllegalStateException.class, result::assertMatched);
				assertTrue(failure.getMessage().contains("Tree value verification failed"));
			}
		}
	}

	private record Model(Table srcOrder, Table srcItem, Table tgtOrder, Table tgtItem) {
	}

	private static Model schema(final Connection connection) throws SQLException {
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		final var schema = new Schema("PUBLIC");

		final var srcOrder = new Table("SRC_ORDERS");
		schema.getTables().add(srcOrder);
		srcOrder.setDialect(dialect);
		srcOrder.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		srcOrder.getColumns().add(new Column("ORDER_NO").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true));
		srcOrder.getColumns().add(new Column("CUSTOMER_CODE").setDataType(DataType.VARCHAR).setLength(10));
		srcOrder.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR).setLength(1));
		srcOrder.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(10).setScale(1));
		srcOrder.setPrimaryKey((String) null, srcOrder.getColumns().get("ID"));

		final var srcItem = new Table("SRC_ITEMS");
		schema.getTables().add(srcItem);
		srcItem.setDialect(dialect);
		srcItem.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		srcItem.getColumns().add(new Column("ORDER_ID").setDataType(DataType.INT).setNotNull(true));
		srcItem.getColumns().add(new Column("SKU").setDataType(DataType.VARCHAR).setLength(20));
		srcItem.getColumns().add(new Column("QTY").setDataType(DataType.INT));
		srcItem.getColumns().add(new Column("NOTE").setDataType(DataType.VARCHAR).setLength(20));
		srcItem.setPrimaryKey((String) null, srcItem.getColumns().get("ID"));
		srcItem.getConstraints().addForeignKeyConstraint("FK_SRC_ITEMS_ORDER", srcItem.getColumns().get("ORDER_ID"),
				srcOrder.getColumns().get("ID"));

		final var tgtOrder = new Table("TGT_ORDERS");
		schema.getTables().add(tgtOrder);
		tgtOrder.setDialect(dialect);
		tgtOrder.getColumns().add(new Column("ID").setDataType(DataType.INT).setIdentity(true));
		tgtOrder.getColumns().add(new Column("ORDER_NO").setDataType(DataType.VARCHAR).setLength(20).setNotNull(true));
		tgtOrder.getColumns().add(new Column("CUST_CODE").setDataType(DataType.CHAR).setLength(5));
		tgtOrder.getColumns().add(new Column("STATUS").setDataType(DataType.VARCHAR).setLength(10));
		tgtOrder.getColumns().add(new Column("AMOUNT").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
		tgtOrder.setPrimaryKey((String) null, tgtOrder.getColumns().get("ID"));

		final var tgtItem = new Table("TGT_ITEMS");
		schema.getTables().add(tgtItem);
		tgtItem.setDialect(dialect);
		tgtItem.getColumns().add(new Column("ID").setDataType(DataType.INT).setIdentity(true));
		tgtItem.getColumns().add(new Column("ORDER_ID").setDataType(DataType.INT).setNotNull(true));
		tgtItem.getColumns().add(new Column("SKU").setDataType(DataType.VARCHAR).setLength(20));
		tgtItem.getColumns().add(new Column("QTY").setDataType(DataType.INT));
		tgtItem.getColumns().add(new Column("NOTE").setDataType(DataType.VARCHAR).setLength(20));
		tgtItem.setPrimaryKey((String) null, tgtItem.getColumns().get("ID"));
		tgtItem.getConstraints().addForeignKeyConstraint("FK_TGT_ITEMS_ORDER", tgtItem.getColumns().get("ORDER_ID"),
				tgtOrder.getColumns().get("ID"));

		return new Model(srcOrder, srcItem, tgtOrder, tgtItem);
	}

	private static Connection database() throws SQLException {
		final var connection = DriverManager.getConnection("jdbc:hsqldb:mem:" + UUID.randomUUID(), "sa", "");
		try (var st = connection.createStatement()) {
			st.execute("CREATE TABLE SRC_ORDERS(ID INT PRIMARY KEY, ORDER_NO VARCHAR(20) NOT NULL,"
					+ " CUSTOMER_CODE VARCHAR(10), STATUS VARCHAR(1), AMOUNT DECIMAL(10,1))");
			st.execute("CREATE TABLE SRC_ITEMS(ID INT PRIMARY KEY, ORDER_ID INT NOT NULL,"
					+ " SKU VARCHAR(20), QTY INT, NOTE VARCHAR(20),"
					+ " FOREIGN KEY (ORDER_ID) REFERENCES SRC_ORDERS(ID))");
			st.execute("CREATE TABLE TGT_ORDERS(ID INT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
					+ " ORDER_NO VARCHAR(20) NOT NULL, CUST_CODE CHAR(5), STATUS VARCHAR(10), AMOUNT DECIMAL(10,2))");
			st.execute("CREATE TABLE TGT_ITEMS(ID INT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
					+ " ORDER_ID INT NOT NULL, SKU VARCHAR(20), QTY INT, NOTE VARCHAR(20),"
					+ " FOREIGN KEY (ORDER_ID) REFERENCES TGT_ORDERS(ID))");
			// Duplicate child rows (ITEM-A, qty=2) verify multiset counting, and C01 vs CHAR(5) / 10.5 vs 10.50 verify normalization.
			st.execute("INSERT INTO SRC_ORDERS VALUES (1, 'ORD-1', 'C01', 'A', 10.5), (2, 'ORD-2', 'C02', 'C', 20.0)");
			st.execute("INSERT INTO SRC_ITEMS VALUES "
					+ "(10, 1, 'ITEM-A', 2, 'ok'), "
					+ "(11, 1, 'ITEM-A', 2, 'ok'), "
					+ "(12, 2, 'ITEM-B', 1, NULL)");
		}
		connection.setAutoCommit(false);
		return connection;
	}
}
