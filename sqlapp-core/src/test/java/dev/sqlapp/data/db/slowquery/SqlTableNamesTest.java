/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SqlTableNamesTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '\u0001', textBlock = """
			SELECT * FROM orders o WHERE o.id = ?|orders
			SELECT o.* FROM app.orders AS o, items i, customers WHERE ? = ?|app.orders customers items
			SELECT * FROM a JOIN b ON a.id = b.id LEFT JOIN c USING (id), d|a b c d
			SELECT * FROM (a CROSS JOIN b) JOIN (SELECT id FROM c ORDER BY id, n) x ON ? = ?|a b c
			SELECT (SELECT MAX(id) FROM b), n FROM a WHERE EXISTS (SELECT ? FROM c)|a b c
			SELECT id FROM a UNION ALL SELECT id FROM b ORDER BY id, n|a b
			SELECT EXTRACT(YEAR FROM created), TRIM(BOTH ? FROM name), SUBSTRING(n FROM ? FOR ?) FROM a|a
			SELECT * FROM a WHERE x IS DISTINCT FROM y AND x IS NOT DISTINCT FROM z|a
			SELECT * FROM generate_series(?, ?) g, LATERAL (SELECT * FROM b) l, unnest($1) u|b
			SELECT * FROM a FOR UPDATE OF a SKIP LOCKED|a
			WITH x AS (SELECT * FROM a), y (id) AS (SELECT id FROM x) SELECT * FROM y JOIN b ON ? = ?|a b
			WITH RECURSIVE t AS (SELECT id FROM a UNION ALL SELECT a.id FROM a JOIN t ON ? = ?) SELECT * FROM t|a
			WITH orders AS (SELECT * FROM orders WHERE id = ?) SELECT * FROM orders|orders
			WITH d AS MATERIALIZED (DELETE FROM a RETURNING id) INSERT INTO b SELECT id FROM d|a b
			INSERT INTO a (id, n) VALUES (?, ?), (?, ?)|a
			INSERT INTO a SELECT * FROM b, c ON CONFLICT (id) DO UPDATE SET n = excluded.n|a b c
			INSERT INTO a (id) VALUES (?) ON DUPLICATE KEY UPDATE n = VALUES (n)|a
			UPDATE a SET n = ?, m = (SELECT MAX(m) FROM b) WHERE id = ?|a b
			UPDATE o SET n = ? FROM app.orders o JOIN b ON o.id = b.id|app.orders b
			UPDATE TOP (?) a SET n = ? OUTPUT inserted.id INTO @t WHERE id = ?|a
			DELETE FROM a USING b WHERE a.id = b.id|a b
			DELETE o FROM orders o WHERE id = ?|orders
			DELETE a, b FROM a INNER JOIN b INNER JOIN c|a b c
			MERGE INTO a t USING (SELECT * FROM b) s ON (t.id = s.id) WHEN MATCHED THEN UPDATE SET n = s.n WHEN NOT MATCHED THEN INSERT (id) VALUES (s.id)|a b
			MERGE app.a AS t USING b AS s ON t.id = s.id WHEN NOT MATCHED THEN INSERT VALUES (s.id) WHEN MATCHED THEN DELETE;|app.a b
			(@P1 int,@P2 nvarchar(?))SELECT * FROM [dbo].[Order Items] WITH (NOLOCK, INDEX(?)) WHERE id = @P1|dbo.Order Items
			SELECT * FROM shop..orders CROSS APPLY dbo.f(orders.id) x CROSS APPLY (SELECT * FROM b) y|b shop..orders
			SELECT id INTO #tmp FROM a|a
			SELECT * FROM #tmp JOIN @rows r ON ? = ?|#tmp
			SELECT * FROM "My ""Table""\" , `t` . `x`|My "Table" t.x
			SELECT STRAIGHT_JOIN * FROM a USE INDEX (i1, i2) STRAIGHT_JOIN b|a b
			SELECT a[?], ARRAY[x, y] FROM t|t
			SELECT * FROM orders@remote.example.com o, dual, v$session s|v$session
			SELECT * FROM TABLE(f(CURSOR(SELECT * FROM a)))|a
			SELECT * FROM CONTAINERS(app.a) k, b|app.a b
			SELECT * FROM a LEFT OUTER JOIN b PARTITION BY (x) ON ? = ?|a b
			SELECT * FROM sales PARTITION (p1) s, a WHERE a.id(+) = s.id|a sales
			SELECT x.from, "update" FROM a x WINDOW w AS (PARTITION BY x, y)|a
			BEGIN UPDATE a SET n = ?; DELETE b WHERE id = :1; SELECT n INTO v FROM c; END;|a b c
			TRUNCATE TABLE app.a|app.a
			FETCH NEXT FROM c1 INTO @x|
			SHOW COLUMNS FROM a|
			SELECT ?|
			""")
	void findsTables(String sql, String expected) {
		String found = SqlTableNames.find(sql).stream().map(name -> String.join(".", name)).sorted()
				.collect(Collectors.joining(" "));
		assertEquals(expected == null ? "" : expected, found, sql);
	}
}
