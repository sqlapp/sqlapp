/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.diagnostics.DdlRiskConfigurationFile;
import dev.sqlapp.data.db.command.diagnostics.SchemaDriftConfigurationFile;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.command.migration.verification.MigrationCutoverReport;
import dev.sqlapp.data.db.command.migration.verification.MigrationCutoverReportIO;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceRun;
import dev.sqlapp.data.diagnostics.DiagnosticConfigurationException;

class FormatVersionContractTest {

	@TempDir
	Path tempDir;

	@Test
	void abstractDataSourceCommandDefaultsCloseDataSourceToFalse() {
		AbstractDataSourceCommand command = new AbstractDataSourceCommand() {
			@Override
			protected void doRun() {
			}
		};
		assertFalse(command.isCloseDataSource());
	}

	@Test
	void runJsonWritesVersionOneAndValidatesOnRead() throws Exception {
		MaintenanceRunFiles files = new MaintenanceRunFiles(tempDir.resolve("runs"));
		MaintenanceRun run = new MaintenanceRun("run-1", Instant.parse("2026-12-26T00:00:00Z"),
				Instant.parse("2026-12-26T00:00:00Z"), new DatabaseIdentity("sys-1", "db-1", "app"));
		files.start(run);
		Path runJson = files.getRunDirectory().resolve("run.json");
		assertEquals(1, MaintenanceRunFiles.readRunJson(runJson).get("formatVersion").asInt());

		Path legacy = tempDir.resolve("legacy-run.json");
		Files.writeString(legacy, "{\"runId\":\"r0\",\"status\":\"FINISHED\"}");
		assertEquals("r0", MaintenanceRunFiles.readRunJson(legacy).get("runId").asString());

		Path unknown = tempDir.resolve("unknown-run.json");
		Files.writeString(unknown, "{\"formatVersion\":2,\"runId\":\"r2\"}");
		assertThrows(IOException.class, () -> MaintenanceRunFiles.readRunJson(unknown));

		Path wrongType = tempDir.resolve("wrong-run.json");
		Files.writeString(wrongType, "{\"formatVersion\":\"1\",\"runId\":\"r3\"}");
		assertThrows(IOException.class, () -> MaintenanceRunFiles.readRunJson(wrongType));
	}

	@Test
	void migrationCutoverReportWritesVersionOneAndValidatesOnRead() throws Exception {
		MigrationCutoverReportIO io = new MigrationCutoverReportIO();
		Path reportFile = tempDir.resolve("cutover.json");
		MigrationCutoverReport report = new MigrationCutoverReport(Instant.parse("2026-12-26T00:00:00Z"),
				MigrationCutoverReport.Status.READY, Duration.ofSeconds(10), List.of());
		io.write(reportFile, report);
		assertTrue(Files.readString(reportFile).contains("\"formatVersion\" : 1"));
		assertEquals(1, io.read(reportFile).formatVersion());

		Path legacy = tempDir.resolve("cutover-legacy.json");
		Files.writeString(legacy,
				"{\"assessedAt\":\"2026-12-26T00:00:00Z\",\"status\":\"READY\",\"verificationAge\":\"PT10S\",\"freshness\":[]}");
		assertEquals(1, io.read(legacy).formatVersion());

		Path unknown = tempDir.resolve("cutover-v2.json");
		Files.writeString(unknown,
				"{\"formatVersion\":2,\"assessedAt\":\"2026-12-26T00:00:00Z\",\"status\":\"READY\",\"verificationAge\":\"PT10S\",\"freshness\":[]}");
		assertThrows(CommandException.class, () -> io.read(unknown));

		Path wrongType = tempDir.resolve("cutover-str.json");
		Files.writeString(wrongType,
				"{\"formatVersion\":\"1\",\"assessedAt\":\"2026-12-26T00:00:00Z\",\"status\":\"READY\",\"verificationAge\":\"PT10S\",\"freshness\":[]}");
		assertThrows(CommandException.class, () -> io.read(wrongType));
	}

	@Test
	void yamlConfigurationFilesAcceptVersionOneOrMissingAndRejectInvalidVersion() throws Exception {
		String validPolicy = """
				formatVersion: 1
				partitions:
				  - id: events-monthly
				    table: public.events
				    interval: MONTH
				    timeZone: Asia/Tokyo
				    ahead: 2
				""";
		assertEquals(1, MaintenancePolicyFile.read(validPolicy).partitions().size());
		assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("formatVersion: 2\n" + validPolicy.substring(17)));
		assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("formatVersion: \"1\"\n" + validPolicy.substring(17)));
		assertThrows(CommandException.class, () -> MaintenancePolicyFile.read("formatVersion: 1\n"));

		Path ddlValid = tempDir.resolve("ddl-v1.yaml");
		Files.writeString(ddlValid, "formatVersion: 1\nbeforeSchemaFile: before.xml\nafterSchemaFile: after.xml\n");
		assertEquals(tempDir.resolve("before.xml").toFile(), DdlRiskConfigurationFile.read(ddlValid.toFile()).beforeSchemaFile());

		Path ddlBadVersion = tempDir.resolve("ddl-v2.yaml");
		Files.writeString(ddlBadVersion, "formatVersion: 2\nbeforeSchemaFile: before.xml\nafterSchemaFile: after.xml\n");
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskConfigurationFile.read(ddlBadVersion.toFile()));

		Path ddlBadType = tempDir.resolve("ddl-str.yaml");
		Files.writeString(ddlBadType, "formatVersion: \"1\"\nbeforeSchemaFile: before.xml\nafterSchemaFile: after.xml\n");
		assertThrows(DiagnosticConfigurationException.class, () -> DdlRiskConfigurationFile.read(ddlBadType.toFile()));

		Path driftValid = tempDir.resolve("drift-v1.yaml");
		Files.writeString(driftValid, "formatVersion: 1\nexpectedSchemaFile: expected.xml\n");
		assertEquals(tempDir.resolve("expected.xml").toFile(), SchemaDriftConfigurationFile.read(driftValid.toFile()).expectedSchemaFile());

		Path driftBad = tempDir.resolve("drift-v2.yaml");
		Files.writeString(driftBad, "formatVersion: 2\nexpectedSchemaFile: expected.xml\n");
		assertThrows(DiagnosticConfigurationException.class, () -> SchemaDriftConfigurationFile.read(driftBad.toFile()));
	}
}
