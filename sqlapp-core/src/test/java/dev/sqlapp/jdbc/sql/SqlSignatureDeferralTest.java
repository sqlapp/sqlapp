/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** An evaluation analyzes the keys of its table only when they are needed. */
class SqlSignatureDeferralTest {

	private final AtomicInteger reads = new AtomicInteger();

	private Table table() {
		final Table table = new Table("T");
		table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("V").setDataType(DataType.INT));
		table.setPrimaryKey(table.getColumns().get("ID"));
		return table;
	}

	private Row row(final Table table) {
		final Row row = table.newRow();
		row.put("ID", 1);
		row.put("V", (Supplier<Integer>) () -> {
			reads.incrementAndGet();
			return 5;
		});
		return row;
	}

	private static SqlNode insert() {
		return SqlParser.getInstance().parse(null, "INSERT INTO T(ID, V) VALUES (/*ID*/0, /*V*/0)");
	}

	@Test
	void evaluationReadsValuesOnlyToBindThem() {
		final SqlParameterCollection parameters = insert().eval(row(table()));
		final int bound = reads.get();
		assertEquals(2, parameters.getParameterSize());
		assertEquals(5, parameters.getBindParameters().get(1).getBindParameter().getValue());
		// The analysis reads the row again, so it has not happened yet.
		parameters.getSqlSignature();
		assertTrue(reads.get() > bound);
	}

	@Test
	void deferredSignatureDescribesTheRowAndIsCreatedOnce() {
		final Table table = table();
		final Row row = row(table);
		final SqlParameterCollection parameters = insert().eval(row);
		final SqlSignature signature = parameters.getSqlSignature();
		assertSame(table, signature.getTable());
		assertEquals(List.of(row), signature.getRows());
		assertTrue(signature.hasPrimaryKey());
		assertSame(signature, parameters.getSqlSignature());
	}

	@Test
	void suppliedSignatureIsKept() {
		final Table table = table();
		final SqlSignature supplied = new SqlSignature(table, List.of());
		final SqlParameterCollection parameters = insert().eval(row(table), SqlEvaluationOptions.defaults(),
				p -> p.setSqlSignature(supplied));
		assertSame(supplied, parameters.getSqlSignature());
	}

	@Test
	void evaluationWithoutTableHasNoSignature() {
		assertNull(SqlParser.getInstance().parse(null, "SELECT 1").eval(java.util.Map.of()).getSqlSignature());
	}

	@Test
	void sharedSignatureIsTheSameInstance() {
		final SqlParameterCollection source = new SqlParameterCollection(null);
		source.setTable(table());
		source.deferSqlSignature(List.of());
		final SqlParameterCollection target = new SqlParameterCollection(null);
		target.shareSqlSignature(source);
		assertSame(target.getSqlSignature(), source.getSqlSignature());
	}
}
