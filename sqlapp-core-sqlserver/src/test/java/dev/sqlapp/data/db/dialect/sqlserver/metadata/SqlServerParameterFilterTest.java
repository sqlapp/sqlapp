/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.sqlserver.DialectHolder;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.*;
import dev.sqlapp.jdbc.sql.node.SqlNode;

class SqlServerParameterFilterTest {
	@Test
	void statementLimitLeavesRoomForThePreparingProcedure() {
		assertEquals(2097, DialectHolder.defaultDialect2022.getMaxStatementParameterCount());
	}

	@Test
	void xmlSchemaNameFiltersWithItsOwnGuard() {
		final SqlNode node = new SqlServer2005XmlSchemaReader(DialectHolder.defaultDialect2022).getSqlSqlNode(null);
		final ParametersContext context = new ParametersContext();
		assertFalse(node.eval(context).getSql().contains("xsc.name IN"));
		context.put("functionName", "f");
		assertFalse(node.eval(context).getSql().contains("xsc.name IN"));
		context.put("xmlSchemaName", List.of("a", "b"));
		assertTrue(node.eval(context).getSql().contains("xsc.name IN (?,?)"));
	}

	@Test
	void columnCommentsUseOneSchemaAndTableForAFilterWithSeveral() {
		final List<Object> binds = new ArrayList<>();
		final var reader = new SqlServer2000ColumnReader(DialectHolder.defaultDialect2022) {
			@Override
			protected JdbcQueryHandler execute(Connection c, SqlNode n, ParametersContext p, ResultSetNextHandler h) {
				n.eval(p).getBindParameters().forEach(b -> binds.add(b.getBindParameter().getValue()));
				return null;
			}
		};
		final Table table = new Table("t").setSchemaName("a");
		final Column column = new Column("c");
		table.getColumns().add(column);
		final ParametersContext context = new ParametersContext();
		final String[] schemas = { "a", "b" };
		context.put("schemaName", schemas);
		reader.setColumnComments(null, context, List.of(column));
		assertEquals(List.of("a", "t"), binds);
		assertSame(schemas, context.get("schemaName"));
	}
}
