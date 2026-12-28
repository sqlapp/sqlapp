/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc-spring.
 *
 * sqlapp-jdbc-spring is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc-spring is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc-spring.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbCreatedBy;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.DbUpdatedAt;
import dev.sqlapp.jdbc.client.DbUpdatedBy;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.TransactionOutcome;
import dev.sqlapp.jdbc.client.TreeWriteException;
import dev.sqlapp.jdbc.client.WriteException;
import dev.sqlapp.jdbc.client.WriteResult;

/** Audit values with Spring-managed transactions. */
class SpringAuditTest {

	@DbTable("note")
	public static class Note {
		public Integer id;
		public String body;
		@DbUpdatedAt
		public LocalDateTime updatedAt;
		@DbCreatedBy
		public String createdBy;
		@DbUpdatedBy
		public String updatedBy;

		public Note() {
		}

		Note(final int id) {
			this.id = id;
			this.body = "b" + id;
		}
	}

	/** The current user of the calling thread, as a security context holds it. */
	private static final ThreadLocal<String> USER = new ThreadLocal<>();

	private DriverManagerDataSource dataSource;
	private JdbcTemplate template;
	private TransactionTemplate transaction;
	private SqlappJdbcClient jdbc;
	private final AtomicInteger providerCalls = new AtomicInteger();
	private final List<Thread> providerThreads = new ArrayList<>();

	private static Table note() {
		final Table table = new Table("note");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("body").setDataType(DataType.VARCHAR).setLength(20));
		table.getColumns().add(new Column("updated_at").setDataType(DataType.TIMESTAMP).setLength(3));
		table.getColumns().add(new Column("created_by").setDataType(DataType.VARCHAR).setLength(20));
		table.getColumns().add(new Column("updated_by").setDataType(DataType.VARCHAR).setLength(20));
		table.setPrimaryKey("pk_note", table.getColumns().get("id"));
		return table;
	}

	@BeforeEach
	void setUp() {
		dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "SA", "");
		template = new JdbcTemplate(dataSource);
		template.execute("CREATE TABLE \"note\" (\"id\" INT PRIMARY KEY, \"body\" VARCHAR(20),"
				+ " \"updated_at\" TIMESTAMP(3), \"created_by\" VARCHAR(20), \"updated_by\" VARCHAR(20))");
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		jdbc = SqlappJdbcSpring.builder(dataSource).schema(note())
				.auditClock(Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC))
				.auditActorProvider(() -> {
					providerCalls.incrementAndGet();
					providerThreads.add(Thread.currentThread());
					return USER.get();
				}).register(Note.class).build();
	}

	private List<String> creators() {
		return template.queryForList("SELECT \"created_by\" FROM \"note\" ORDER BY \"id\"", String.class);
	}

	@Test
	void theProviderRunsOnTheTransactionThreadAndSpringCommits() {
		USER.set("alice");
		try {
			final Note note = new Note(1);
			final WriteResult<Note> result = transaction.execute(status -> jdbc.insert(note));
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			assertEquals(List.of(Thread.currentThread()), providerThreads);
			assertEquals("alice", note.updatedBy);
			assertEquals(LocalDateTime.parse("2026-12-25T00:00:00"), note.updatedAt);
			assertEquals(List.of("alice"), creators());
		} finally {
			USER.remove();
		}
	}

	@Test
	void aSpringRollbackKeepsTheValuesInMemoryOnly() {
		USER.set("alice");
		try {
			final Note note = new Note(1);
			transaction.executeWithoutResult(status -> {
				jdbc.insert(note);
				status.setRollbackOnly();
			});
			assertEquals("alice", note.createdBy, "read the row again after a rollback");
			assertEquals(List.of(), creators());
		} finally {
			USER.remove();
		}
	}

	@Test
	void aMissingActorFailsAndSpringRollsBack() {
		final WriteException e = assertThrows(WriteException.class, () -> transaction.executeWithoutResult(status -> {
			USER.set("alice");
			try {
				jdbc.insert(new Note(1));
			} finally {
				USER.remove();
			}
			jdbc.insert(new Note(2));
		}));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason(), e.getMessage());
		assertEquals(TransactionOutcome.PENDING, e.getResult().getTransactionOutcome());
		assertEquals(List.of(), creators(), "Spring rolled back the first insert");
	}

	@Test
	void withoutATransactionTheProviderIsNotCalled() {
		USER.set("alice");
		try {
			final Note note = new Note(1);
			final WriteException e = assertThrows(WriteException.class, () -> jdbc.insert(note));
			assertEquals(WriteException.Reason.TRANSACTION_REQUIRED, e.getReason());
			assertEquals(0, providerCalls.get());
			assertNull(note.updatedBy);
		} finally {
			USER.remove();
		}
	}

	@Test
	void treeBatchesCallTheProviderInsideTheTransaction() {
		final TreeWriteException missing = assertThrows(TreeWriteException.class,
				() -> transaction.executeWithoutResult(status -> jdbc.insertTree(new Note(1))));
		assertEquals(WriteException.Reason.INVALID_INPUT, missing.getReason(), missing.getMessage());
		USER.set("bob");
		try {
			transaction.executeWithoutResult(status -> jdbc.insertTree(new Note(2)));
		} finally {
			USER.remove();
		}
		assertEquals(List.of("bob"), creators());
	}
}
