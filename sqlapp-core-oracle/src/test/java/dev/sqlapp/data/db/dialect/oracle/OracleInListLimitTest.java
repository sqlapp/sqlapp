/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import dev.sqlapp.jdbc.sql.SqlParser;

class OracleInListLimitTest {
	@Test
	void versionsBefore23aiDivideListsOver1000() {
		assertEquals(1000, DialectHolder.defaultDialect.getMaxInListSize());
		assertEquals(65535, DialectHolder.oracle26aiDialect.getMaxInListSize());
		final List<Integer> ids = IntStream.range(0, 1001).boxed().toList();
		final var node = SqlParser.getInstance().parse(DialectHolder.defaultDialect, "id NOT IN /*ids*/(0)");
		assertEquals(2, node.eval(Map.of("ids", ids)).getSql().split("NOT IN", -1).length - 1);
		assertEquals(1, node.eval(Map.of("ids", ids),
				dev.sqlapp.jdbc.sql.SqlEvaluationOptions.of(DialectHolder.oracle26aiDialect)).getSql().split("NOT IN", -1).length - 1);
	}
}
