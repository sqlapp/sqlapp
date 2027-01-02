/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

class OpenGaussMetadataParsingTest {
	@Test
	void preservesBackquotedNativeTypeNamesInBMode() throws Exception {
		var dialect = new dev.sqlapp.data.db.dialect.opengauss.OpenGaussB(7, 0, 0);
		for (String name : new String[] { "`StateType`", "s.`StateType`", "`Other.Schema`.`a``b  c`[]" }) {
			assertEquals(name, dialect.normalizeDataTypeName("  " + name + "  "));
			assertEquals(name, new dev.sqlapp.data.schemas.Column("c").setDialect(dialect)
					.setDataTypeName(name).getDataTypeName());
			assertEquals(name, new dev.sqlapp.data.schemas.NamedArgument().setDialect(dialect)
					.setDataTypeName(name).getDataTypeName());
			var schema = new dev.sqlapp.data.schemas.Schema("app").setDialect(dialect);
			var type = new dev.sqlapp.data.schemas.Type("owner").setDialect(dialect);
			type.getColumns().add(new dev.sqlapp.data.schemas.TypeColumn("field").setDialect(dialect).setDataTypeName(name));
			schema.getTypes().add(type);
			dev.sqlapp.data.schemas.Schema restored = dev.sqlapp.data.schemas.SchemaUtils
					.readXml(new java.io.StringReader(schema.asXml()));
			assertEquals(name, restored.getTypes().getFirst().getColumns().getFirst().getDataTypeName());
		}
		assertEquals("VARCHAR(20)", dialect.normalizeDataTypeName("varchar ( 20 )"));
		assertEquals("ENUM('a`b','it''s`ok')", dialect.normalizeDataTypeName("enum('a`b', 'it''s`ok')"));
		assertNull(dialect.normalizeDataTypeName(null));
	}

	@Test
	void readsDomainsWithAQueryDolphinCanRun() {
		for (var dialect : new dev.sqlapp.data.db.dialect.opengauss.OpenGauss[] {
				new dev.sqlapp.data.db.dialect.opengauss.OpenGaussB(7, 0, 0),
				new dev.sqlapp.data.db.dialect.opengauss.OpenGaussA(7, 0, 0) }) {
			var node = new OpenGaussDomainReader(dialect).getSqlSqlNode(null);
			assertSame(dev.sqlapp.data.db.metadata.SqlNodeCache.getInstance(OpenGaussDomainReader.class)
					.getString("domains.sql"), node);
			assertFalse(node.toString().contains("#1024"), node.toString());
			assertTrue(node.toString().contains("constraint_validated"), node.toString());
		}
	}

	@Test
	void parsesStorageOptionArrays() {
		assertEquals(List.of("orientation=row", "compression=no"),
				OpenGaussTableReader.parseTextArray("{orientation=row,compression=no}"));
		assertEquals(List.of("a=b c", "d=\"e\""), OpenGaussTableReader.parseTextArray("{\"a=b c\",\"d=\\\"e\\\"\"}"));
		assertEquals(List.of(), OpenGaussTableReader.parseTextArray(null));
		assertEquals(List.of(), OpenGaussTableReader.parseTextArray("{}"));
		assertThrows(IllegalArgumentException.class, () -> OpenGaussTableReader.parseTextArray("orientation=row"));
	}

	@Test
	void extractsThePartitionClauseOfTheCreateStatement() {
		String definition = """
				SET search_path = x;
				CREATE TABLE part (
				    id integer,
				    note text DEFAULT 'a;b'
				)
				WITH (orientation=row, compression=no)
				PARTITION BY RANGE (d)
				INTERVAL ('1 day')
				(\s
				    PARTITION p1 VALUES LESS THAN ('2020-01-01'),
				    PARTITION p2 VALUES LESS THAN (MAXVALUE)
				)
				ENABLE ROW MOVEMENT;
				CREATE INDEX ix ON part USING btree (id) LOCAL;
				""";
		String clause = OpenGaussTableReader.partitionClause(definition);
		assertTrue(clause.startsWith("PARTITION BY RANGE (d)\nINTERVAL ('1 day')"), clause);
		assertTrue(clause.endsWith("ENABLE ROW MOVEMENT"), clause);
		assertFalse(clause.contains("CREATE INDEX"), clause);
		assertNull(OpenGaussTableReader.partitionClause("SET search_path = x;\nCREATE TABLE t (\n    id integer\n);"));
		assertNull(OpenGaussTableReader.partitionClause(null));
	}

	@Test
	void extractsLocalIndexClauses() {
		assertEquals("LOCAL(PARTITION p1_id_idx, PARTITION p2_id_idx)", OpenGaussIndexReader.localClause(
				"CREATE INDEX ix ON x.part USING btree (id) LOCAL(PARTITION p1_id_idx, PARTITION p2_id_idx)  TABLESPACE pg_default"));
		assertEquals("LOCAL", OpenGaussIndexReader.localClause("CREATE INDEX ix ON x.part USING btree (id) LOCAL"));
		assertNull(OpenGaussIndexReader.localClause("CREATE INDEX ix ON x.t USING btree ((lower(v))) TABLESPACE pg_default"));
	}

	@Test
	void removesTheGsqlTerminatorOfProcedures() {
		assertEquals("CREATE OR REPLACE PROCEDURE p()\nAS  DECLARE begin null; end;",
				OpenGaussFunctionReader.withoutTerminator("CREATE OR REPLACE PROCEDURE p()\nAS  DECLARE begin null; end;\n/\n"));
		assertEquals("SELECT 1", OpenGaussFunctionReader.withoutTerminator("SELECT 1"));
	}

	@Test
	void columnQueriesNameTheTypeWithoutTheOrOperatorOfDolphin() throws Exception {
		for (final String name : new String[] { "columns.sql", "columnsB.sql" }) {
			try (var input = OpenGaussBColumnReader.class.getResourceAsStream(name)) {
				final String sql = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
						.replaceAll("(?s)/\\*.*?\\*/", "");
				assertTrue(sql.contains("AS type_name"), name);
				assertFalse(sql.contains("||"), name);
			}
		}
	}
}
