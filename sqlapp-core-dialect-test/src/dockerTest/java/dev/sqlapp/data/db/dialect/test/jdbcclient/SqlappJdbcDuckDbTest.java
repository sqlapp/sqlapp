/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbForeignKey;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbNullability;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.EntityMapping;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.TransactionOutcome;
import dev.sqlapp.jdbc.client.TreeWriteResult;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteOptions;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Embedded DuckDB coverage for sqlapp-jdbc (no Docker container required).
 * DuckDB has no identity columns, so explicit primary keys are used.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SqlappJdbcDuckDbTest implements TransactionAndVersionTests, AuditValueTests, StreamingRetrievalTests {

	@DbTable("JC_DEPT")
	public record Dept(@DbId int id, @DbColumn(length = 30, nullable = DbNullability.NOT_NULL) String name) {
	}

	@DbTable("JC_MEMBER")
	@DbForeignKey(name = "FK_JC_MEMBER_DEPT", properties = "deptId", references = Dept.class)
	public static class Member {
		@DbId
		public Long id;
		@DbColumn(length = 20, nullable = DbNullability.NOT_NULL)
		public String code;
		@DbColumn(length = 50)
		public String name;
		public Integer deptId;
		@DbColumn(length = 12, scale = 2)
		public BigDecimal salary;

		public Member() {
		}

		Member(final Long id, final String code, final String name, final Integer deptId) {
			this.id = id;
			this.code = code;
			this.name = name;
			this.deptId = deptId;
			this.salary = new BigDecimal("1234.50");
		}
	}

	private HikariDataSource dataSource;
	private SqlappJdbcClient client;

	@BeforeAll
	void startDatabase() throws Exception {
		final HikariConfig config = new HikariConfig();
		config.setJdbcUrl("jdbc:duckdb:");
		config.setMaximumPoolSize(1);
		dataSource = new HikariDataSource(config);
		final String product;
		final int major;
		final int minor;
		try (Connection connection = dataSource.getConnection()) {
			final DatabaseMetaData metadata = connection.getMetaData();
			product = metadata.getDatabaseProductName();
			major = metadata.getDatabaseMajorVersion();
			minor = metadata.getDatabaseMinorVersion();
		}
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(Dept.class, Member.class)
				.database(product, major, minor).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile()
				.candidate();
		client = SqlappJdbcClient.builder(dataSource).schema(catalog)
				.register(EntityMapping.of(Dept.class).child(Member.class)).register(Member.class).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			for (final Table table : catalog.getSchemas().get(0).getTables()) {
				for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
					statement.execute(operation.getSqlText());
				}
			}
		}
		client.insert(new Dept(1, "Sales"));
	}

	@Override
	public DataSource dataSource() {
		return dataSource;
	}

	@AfterAll
	void stop() {
		if (dataSource != null) {
			dataSource.close();
		}
	}

	private Member find(final String code) {
		return client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" = /*code*/'x'").param("code", code)
				.query(Member.class).optional().orElse(null);
	}

	@Test
	void countKeepsTheWithClause() {
		final List<Dept> depts = List.of(new Dept(31, "w1"), new Dept(32, "w2"), new Dept(33, "w3"));
		client.batchInsert(depts);
		try {
			final String withClause = "WITH d AS (SELECT \"ID\" FROM \"JC_DEPT\" WHERE \"ID\" > /*min*/0)\n";
			final String main = "SELECT \"ID\" FROM d WHERE \"ID\" < /*max*/0 ORDER BY \"ID\"";
			for (final String sql : List.of(withClause + main, withClause + "/*%count*/\n" + main)) {
				final var query = client.sql(sql).param("min", 30).param("max", 33).query();
				assertEquals(2, query.list().size(), sql);
				assertEquals(2L, query.count(), sql);
			}
		} finally {
			client.batchDelete(depts);
		}
	}

	@Test
	void crudBatchStreamCountAndMerge() {
		final Member m = new Member(1L, "C1", "日本語", 1);
		client.insert(m);
		assertEquals("日本語", find("C1").name);
		m.name = "changed";
		client.update(m, WriteOptions.defaults().expectOne());
		assertEquals("changed", find("C1").name);
		client.delete(m, WriteOptions.defaults().expectOne());
		assertNull(find("C1"));

		final List<Member> batch = IntStream.range(10, 35).mapToObj(i -> new Member((long) i, "B" + i, "name" + i, 1))
				.toList();
		client.batchInsert(batch, WriteOptions.defaults().batchSize(10));
		try (var stream = client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" LIKE 'B%' ORDER BY \"ID\"")
				.fetchSize(5).query(Member.class).stream()) {
			assertEquals(25, stream.count());
		}
		assertEquals(25L,
				client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"CODE\" LIKE 'B%'").query(Member.class).count());
		client.batchDelete(batch);

		client.merge(new Dept(7, "first"));
		client.batchMerge(List.of(new Dept(7, "second"), new Dept(8, "new")));
		assertEquals(List.of(new Dept(7, "second"), new Dept(8, "new")), client
				.sql("SELECT * FROM \"JC_DEPT\" WHERE \"ID\" IN (7, 8) ORDER BY \"ID\"").query(Dept.class).list());

		final WriteException e = assertThrows(WriteException.class,
				() -> client.batchInsert(List.of(new Member(90L, "D1", "a", 1), new Member(90L, "D2", "dup", 1))));
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertFalse(
				client.sql("SELECT * FROM \"JC_MEMBER\" WHERE \"ID\" = 90").query(Member.class).optional().isPresent());
	}

	@Test
	void treeTraversalUpdatesInsertsAndDeletesChildren() {
		client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			long memberId = 1000L;
			for (int d = 101; d <= 103; d++) {
				final int deptId = d;
				final Dept dept = session.newEntity(() -> new Dept(deptId, "Dept" + deptId));
				for (final String suffix : new String[] { "A", "B" }) {
					final Member m = session.newEntity(dept, Member::new);
					m.id = memberId++;
					m.code = "T" + deptId + suffix;
					m.name = "init-" + suffix;
					m.salary = new BigDecimal("100.00");
				}
			}
		});
		final List<Integer> visited = new ArrayList<>();
		final TreeWriteResult result = client.execute(Dept.class, WriteOptions.defaults().batchSize(2), session -> {
			session.select(Dept.class, "SELECT * FROM \"JC_DEPT\" WHERE \"ID\" >= 101 ORDER BY \"ID\"", Map.of());
			session.select(Member.class);
			while (session.next(Dept.class)) {
				final Dept dept = session.getEntity(Dept.class);
				visited.add(dept.id());
				while (session.next(Member.class)) {
					final Member m = session.getEntity(Member.class);
					if (dept.id() == 103 && m.code.endsWith("B")) {
						session.delete(m);
					} else {
						m.name = m.name + "-upd";
						session.update(m);
					}
				}
				if (dept.id() == 102) {
					final Member added = session.newEntity(dept, Member::new);
					added.id = 2000L;
					added.code = "T102C";
					added.name = "added";
					added.salary = new BigDecimal("200.00");
				}
				session.update(dept, new Dept(dept.id(), dept.name() + "-done"));
			}
		});
		assertEquals(List.of(101, 102, 103), visited);
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals("init-A-upd", find("T101A").name);
		assertEquals("added", find("T102C").name);
		assertEquals(102, find("T102C").deptId);
		assertNull(find("T103B"));
	}

	@DbTable("JC_SEQ_ITEM")
	@dev.sqlapp.jdbc.client.DbUnique(name = "UK_JC_SEQ_ITEM_CODE", properties = "code")
	public static class SeqItem {
		@DbId
		@dev.sqlapp.jdbc.client.DbGenerated(identity = true)
		public Long id;
		@DbColumn(length = 20, nullable = DbNullability.NOT_NULL)
		public String code;
		@DbColumn(length = 50)
		public String name;

		public SeqItem() {
		}

		SeqItem(final Long id, final String code, final String name) {
			this.id = id;
			this.code = code;
			this.name = name;
		}
	}

	@Test
	void mergeReturnGeneratedValues() throws Exception {
		try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE SEQUENCE IF NOT EXISTS jc_seq_item_id START 1");
			statement.execute(
					"CREATE TABLE IF NOT EXISTS \"JC_SEQ_ITEM\" (\"ID\" BIGINT PRIMARY KEY DEFAULT nextval('jc_seq_item_id'),"
							+ " \"CODE\" VARCHAR(20) NOT NULL UNIQUE, \"NAME\" VARCHAR(50))");
		}
		final Catalog catalog = (Catalog) SchemaDeclaration.builder().declare(SeqItem.class)
				.database("DuckDB", 1, 4).nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		final SqlappJdbcClient seqClient = SqlappJdbcClient.builder(dataSource).schema(catalog).register(SeqItem.class)
				.build();
		final WriteOptions returning = WriteOptions.defaults().matchKey("code").returnGeneratedValues().expectOne();
		final SeqItem inserted = new SeqItem(null, "D1", "first");
		final var insResult = seqClient.merge(inserted, returning);
		org.junit.jupiter.api.Assertions.assertNotNull(inserted.id);
		assertEquals(Map.of("ID", inserted.id), insResult.generatedValuesOf(inserted));

		final SeqItem updated = new SeqItem(null, "D1", "second");
		final var updResult = seqClient.merge(updated, returning);
		assertEquals(inserted.id, updated.id);
		assertEquals(Map.of("ID", inserted.id), updResult.generatedValuesOf(updated));
	}
}
