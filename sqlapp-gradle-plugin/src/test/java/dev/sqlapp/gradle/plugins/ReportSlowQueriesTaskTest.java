/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.slowquery.ReportSlowQueriesCommand;
import dev.sqlapp.data.db.slowquery.StatementTextMode;

class ReportSlowQueriesTaskTest {

	@Test
	void registersTaskWithConventionsAndMapsProperties() {
		Project project = ProjectBuilder.builder().build();
		project.getPlugins().apply(DbPlugin.class);

		ReportSlowQueriesTask task = (ReportSlowQueriesTask) project.getTasks().getByName("reportSlowQueries");
		assertEquals(DbPlugin.GROUP_SCHEMA, task.getGroup());
		assertEquals(20, task.getLimit().get());
		assertEquals(5000, task.getMaxStatements().get());
		assertEquals("MASKED", task.getStatementText().get());
		assertEquals("PT60S", task.getStatementTimeout().get());
		assertEquals(1.5, task.getRegressionRatio().get());
		assertEquals(10L, task.getRegressionMinExecutions().get());
		assertEquals("PT1S", task.getRegressionMinTotalTime().get());
		assertEquals(false, task.getFailOnRegression().get());

		task.getReportFile().set(project.file("build/slow.json"));
		task.getHtmlReportFile().set(project.file("build/slow.html"));
		task.getBaselineReportFile().set(project.file("build/baseline.json"));
		task.setSchemaFileOption("schema.xml");
		task.getLimit().set(10);
		task.getWindow().set("PT6H");
		task.getMaxStatements().set(1000);
		task.getStatementText().set("NONE");
		task.getStatementTimeout().set("PT30S");
		task.getRegressionRatio().set(2.0);
		task.getRegressionMinExecutions().set(5L);
		task.getRegressionMinTotalTime().set("PT2S");
		task.getFailOnRegression().set(true);

		ReportSlowQueriesCommand command = task.createCommand();
		task.beforeRun(command);

		assertEquals(project.file("build/slow.json"), command.getReportFile());
		assertEquals(project.file("build/slow.html"), command.getHtmlReportFile());
		assertEquals(project.file("build/baseline.json"), command.getBaselineReportFile());
		assertEquals(project.file("schema.xml"), command.getSchemaFile());
		assertEquals(10, command.getLimit());
		assertEquals(Duration.ofHours(6), command.getWindow());
		assertEquals(1000, command.getMaxStatements());
		assertEquals(StatementTextMode.NONE, command.getStatementText());
		assertEquals(Duration.ofSeconds(30), command.getStatementTimeout());
		assertEquals(2.0, command.getRegressionRatio());
		assertEquals(5L, command.getRegressionMinExecutions());
		assertEquals(Duration.ofSeconds(2), command.getRegressionMinTotalTime());
		assertEquals(true, command.isFailOnRegression());
	}

	@Test
	void rejectsUnsupportedStatementTextMode() {
		Project project = ProjectBuilder.builder().build();
		project.getPlugins().apply(DbPlugin.class);
		ReportSlowQueriesTask task = (ReportSlowQueriesTask) project.getTasks().getByName("reportSlowQueries");
		task.getStatementText().set("RAW");

		ReportSlowQueriesCommand command = task.createCommand();
		IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> task.beforeRun(command));
		assertTrue(ex.getMessage().contains("MASKED, NONE"));
		assertNull(command.getWindow());
	}
}
