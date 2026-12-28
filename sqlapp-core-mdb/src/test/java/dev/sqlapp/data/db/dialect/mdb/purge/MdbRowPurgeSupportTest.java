/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.purge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.mdb.DialectHolder;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Inspection of row purge on a temporary Access file through UCanAccess: the
 * physical indexes, relationships with their delete rules, and the warning of
 * other writers. The batches themselves are run in {@code MdbRowPurgeTest} of
 * sqlapp-core-dialect-test.
 */
class MdbRowPurgeSupportTest {

	@TempDir
	Path directory;

	@Test
	void theDialectProvidesRowPurge() {
		assertInstanceOf(MdbRowPurgeSupport.class, DialectHolder.defaultDialect.createRowPurgeSupport());
		assertInstanceOf(MdbMaintenanceSessionSupport.class,
				DialectHolder.defaultDialect.createMaintenanceSessionSupport());
	}

	@Test
	void inspectsIndexesAndRelationshipsFromTheFile() throws Exception {
		Path file = directory.resolve("purge.accdb");
		try (Connection connection = DriverManager
				.getConnection("jdbc:ucanaccess://" + file.toAbsolutePath() + ";newDatabaseVersion=V2010")) {
			try (Statement statement = connection.createStatement()) {
				statement.execute("CREATE TABLE JOBS (ID LONG PRIMARY KEY, CREATED_AT DATETIME NOT NULL)");
				statement.execute("CREATE INDEX IX_CREATED ON JOBS (CREATED_AT)");
				statement.execute("CREATE TABLE STEPS (ID LONG PRIMARY KEY, JOB_ID LONG)");
				statement.execute("ALTER TABLE STEPS ADD CONSTRAINT FK_STEPS FOREIGN KEY (JOB_ID) REFERENCES JOBS (ID) "
						+ "ON DELETE CASCADE");
				statement.execute("CREATE TABLE NOTES (ID LONG PRIMARY KEY, JOB_ID LONG)");
				statement.execute("ALTER TABLE NOTES ADD CONSTRAINT FK_NOTES FOREIGN KEY (JOB_ID) REFERENCES JOBS (ID)");
			}
			Table jobs = new Table("JOBS");
			jobs.getColumns().add(new Column("ID"));
			jobs.getColumns().add(new Column("CREATED_AT"));
			jobs.getIndexes().add(new Index("IX_CREATED", jobs.getColumns().get("CREATED_AT")));
			// a model index that the file does not have is not a range index
			jobs.getIndexes().add(new Index("IX_MISSING", jobs.getColumns().get("CREATED_AT")));
			Table missing = new Table("NOT_THERE");

			MdbRowPurgeSupport support = new MdbRowPurgeSupport(DialectHolder.defaultDialect);
			var inspections = support.inspect(connection, List.of(jobs, missing));

			assertEquals(1, inspections.size(), "a missing table has no inspection");
			RowPurgeTableMetadata metadata = inspections.getFirst().metadata();
			assertEquals(RowPurgeTableMetadata.Kind.REGULAR, metadata.kind());
			assertEquals(MdbRowPurgeSupport.STRATEGY, metadata.strategy());
			assertEquals(java.util.Set.of("IX_CREATED"), metadata.rangeIndexNames());
			Map<String, CascadeRule> rules = metadata.incomingForeignKeys().stream()
					.collect(Collectors.toMap(ForeignKeyConstraint::getName, ForeignKeyConstraint::getDeleteRule));
			assertEquals(Map.of("FK_STEPS", CascadeRule.Cascade, "FK_NOTES", CascadeRule.Restrict), rules);
			assertTrue(metadata.issues().stream()
					.anyMatch(i -> i.code() == RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED && !i.isError()),
					metadata.issues().toString());
			assertEquals("JOBS", inspections.getFirst().identity().uid());

			MdbMaintenanceSessionSupport session = new MdbMaintenanceSessionSupport();
			assertEquals(file.toAbsolutePath().normalize().toString(), session.identify(connection).databaseId());
			assertEquals("JOBS", session.resolveTable(connection, null, "jobs").uid());
			assertNull(session.resolveTable(connection, null, "NOT_THERE"));
		}
	}
}
