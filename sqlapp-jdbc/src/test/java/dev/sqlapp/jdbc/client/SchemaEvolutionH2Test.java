/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A deployed Java model survives additive DDL and metadata rediscovery. */
class SchemaEvolutionH2Test {
	@DbTable("account")
	public record Account(int id, String name, String note) {
	}

	@DbTable("parent")
	public static class Parent {
		public Long id;
		public String name;
		@DbChildren
		public List<Child> children;
	}

	@DbTable("child")
	public static class Child {
		public Long id;
		public Long parentId;
		public String name;
	}

	private TestDatabase database;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE ACCOUNT (ID INT PRIMARY KEY, NAME VARCHAR(40), NOTE VARCHAR(40))");
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	private SqlappJdbcClient client() {
		return SqlappJdbcClient.builder(database).register(Account.class).build();
	}

	@Test
	void nullableAdditionSurvivesRebuild() throws Exception {
		addition("VARCHAR(40)", null, true);
	}

	@Test
	void defaultedAdditionSurvivesRebuild() throws Exception {
		addition("VARCHAR(40) DEFAULT 'default' NOT NULL", "default", true);
	}

	@Test
	void requiredAdditionAllowsUpdatesButDatabaseRejectsNewRows() throws Exception {
		addition("VARCHAR(40)", null, false);
	}

	private void addition(final String definition, final String expectedDefault, final boolean allowsInsert)
			throws Exception {
		final SqlappJdbcClient deployed = client();
		deployed.insert(new Account(1, "before", "keep"));
		database.execute("ALTER TABLE ACCOUNT ADD EXTRA " + definition);
		if (!allowsInsert) {
			database.execute("UPDATE ACCOUNT SET EXTRA = 'existing'",
					"ALTER TABLE ACCOUNT ALTER COLUMN EXTRA SET NOT NULL");
		}
		deployed.update(new Account(1, "deployed", "keep"));
		final SqlappJdbcClient rebuilt = client();
		rebuilt.update(new Account(1, "rebuilt", "keep"));
		rebuilt.batchUpdate(List.of(new Account(1, "batch", "keep")));
		rebuilt.merge(new Account(1, "merge", "keep"));
		rebuilt.batchMerge(List.of(new Account(1, "batch merge", "keep")));
		for (final boolean generated : List.of(false, true)) {
			database.preparedSql.clear();
			rebuilt.execute(Account.class, session -> {
				if (generated) {
					session.select(Account.class);
				} else {
					session.select(Account.class, "SELECT ID, NAME, NOTE FROM ACCOUNT");
				}
				while (session.next(Account.class)) {
					final Account account = session.getEntity(Account.class);
					session.update(account, new Account(account.id(), "session", account.note()));
				}
			});
			assertEquals("session", rebuilt.find(Account.class, 1).orElseThrow().name());
			assertTrue(database.preparedSql.stream().filter(sql -> sql.startsWith("UPDATE"))
					.noneMatch(sql -> sql.toUpperCase(java.util.Locale.ROOT).contains("EXTRA")));
		}
		assertEquals(allowsInsert ? expectedDefault : "existing",
				rebuilt.sql("SELECT EXTRA FROM ACCOUNT WHERE ID = 1").query(String.class).optional().orElse(null));
		if (allowsInsert) {
			rebuilt.insertTree(new Account(2, "tree", "keep"));
			rebuilt.batchInsertTree(List.of(new Account(3, "batch tree", "keep")));
			rebuilt.batchMerge(List.of(new Account(4, "new", "keep")));
			assertEquals(4L, rebuilt.sql("SELECT COUNT(*) FROM ACCOUNT").query(Long.class).single());
		} else {
			final WriteException merge = assertThrows(WriteException.class,
					() -> rebuilt.merge(new Account(2, "new", "keep")));
			assertTrue(merge.getCause() instanceof SQLException);
			assertThrows(WriteException.class, () -> rebuilt.batchMerge(List.of(new Account(3, "new", "keep"))));
			assertThrows(TreeWriteException.class, () -> rebuilt.insertTree(new Account(4, "new", "keep")));
			assertEquals(1L, rebuilt.sql("SELECT COUNT(*) FROM ACCOUNT").query(Long.class).single());
		}
	}

	@Test
	void mergeUpdateSelectionPreservesInsertOnlyValuesAndSeparatesCachedPlans() {
		final SqlappJdbcClient jdbc = client();
		jdbc.insert(new Account(1, "before", "keep"));
		final WriteOptions names = WriteOptions.defaults().updateColumns("name").batchSize(1);
		jdbc.merge(new Account(1, "changed", "ignore"), names);
		assertEquals(new Account(1, "changed", "keep"), jdbc.find(Account.class, 1).orElseThrow());
		jdbc.batchMerge(List.of(new Account(1, "batch", "ignore"), new Account(2, "new", "inserted")), names);
		assertEquals(new Account(1, "batch", "keep"), jdbc.find(Account.class, 1).orElseThrow());
		assertEquals(new Account(2, "new", "inserted"), jdbc.find(Account.class, 2).orElseThrow());
		jdbc.merge(new Account(1, "all", "changed"));
		assertEquals(new Account(1, "all", "changed"), jdbc.find(Account.class, 1).orElseThrow());
		jdbc.merge(new Account(1, "ignore", "note only"), WriteOptions.defaults().updateColumns("note"));
		assertEquals(new Account(1, "all", "note only"), jdbc.find(Account.class, 1).orElseThrow());
		for (final String invalid : List.of("id", "unknown")) {
			assertThrows(WriteException.class,
					() -> jdbc.merge(new Account(1, "bad", "bad"), WriteOptions.defaults().updateColumns(invalid)));
		}
		assertThrows(WriteException.class, () -> jdbc.insert(new Account(3, "bad", "bad"), names));
		assertThrows(IllegalArgumentException.class, () -> WriteOptions.defaults().updateColumns());
		assertThrows(IllegalArgumentException.class, () -> WriteOptions.defaults().updateColumns("name", "name"));
	}

	@Test
	void missingMappedColumnsRemainReadOnly() {
		final SqlappJdbcClient jdbc = client();
		jdbc.insert(new Account(1, "before", "keep"));
		assertThrows(TreeWriteException.class, () -> jdbc.execute(Account.class, session -> {
			session.select(Account.class, "SELECT ID, NAME FROM ACCOUNT");
			while (session.next(Account.class)) {
				final Account account = session.getEntity(Account.class);
				session.update(account, new Account(account.id(), "bad", null));
			}
		}));
		assertEquals("keep", jdbc.find(Account.class, 1).orElseThrow().note());
	}

	@Test
	void additiveColumnsInParentAndChildAreOmittedWhileKeysStillPropagate() throws Exception {
		database.execute("CREATE TABLE PARENT (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40))",
				"CREATE TABLE CHILD (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, PARENT_ID BIGINT REFERENCES PARENT(ID), NAME VARCHAR(40))");
		SqlappJdbcClient.builder(database).register(Parent.class, Child.class).build();
		database.execute("ALTER TABLE PARENT ADD AUDIT VARCHAR(40) DEFAULT 'parent default' NOT NULL",
				"ALTER TABLE CHILD ADD AUDIT VARCHAR(40) DEFAULT 'child default' NOT NULL");
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).register(Parent.class, Child.class).build();
		final Parent parent = new Parent();
		parent.name = "parent";
		final Child child = new Child();
		child.name = "child";
		parent.children = List.of(child);
		jdbc.insertTree(parent);
		assertEquals(parent.id, child.parentId);
		for (final boolean generated : List.of(false, true)) {
			database.preparedSql.clear();
			jdbc.execute(Parent.class, session -> {
				if (generated) {
					session.select(Parent.class);
				} else {
					session.select(Parent.class, "SELECT ID, NAME FROM PARENT");
				}
				session.select(Child.class);
				while (session.next(Parent.class)) {
					final Parent selectedParent = session.getEntity(Parent.class);
					selectedParent.name = "updated parent";
					session.update(selectedParent);
					while (session.next(Child.class)) {
						final Child selectedChild = session.getEntity(Child.class);
						selectedChild.name = "updated child";
						session.update(selectedChild);
					}
				}
			});
			assertTrue(database.preparedSql.stream().filter(sql -> sql.startsWith("UPDATE"))
					.noneMatch(sql -> sql.toUpperCase(java.util.Locale.ROOT).contains("AUDIT")));
		}
		assertEquals("updated child", jdbc.find(Child.class, child.id).orElseThrow().name);
		assertEquals("parent default", jdbc.sql("SELECT AUDIT FROM PARENT").query(String.class).single());
		assertEquals("child default", jdbc.sql("SELECT AUDIT FROM CHILD").query(String.class).single());
	}
}
