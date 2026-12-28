/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*

import java.time.Duration

import org.gradle.api.Project
import org.junit.jupiter.api.Test

import dev.sqlapp.data.db.command.diagnostics.ReportIndexUsageCommand

class ReportIndexUsageTaskTest extends AbstractTaskTest {

	private ReportIndexUsageTask task() {
		Project project = createProject(testProjectDir)
		project.getPlugins().apply(DbPlugin.class)
		return (ReportIndexUsageTask) project.tasks.reportIndexUsage
	}

	@Test
	void defaultsAreThoseOfTheCommand() {
		ReportIndexUsageCommand command = new ReportIndexUsageCommand()
		task().beforeRun(command)
		ReportIndexUsageCommand defaults = new ReportIndexUsageCommand()
		assertEquals(defaults.schemas, command.schemas)
		assertEquals(defaults.minObservationPeriod, command.minObservationPeriod)
		assertEquals(defaults.statementTimeout, command.statementTimeout)
		assertNull(command.reportFile)
	}

	@Test
	void settingsArePassedOn() {
		ReportIndexUsageTask task = task()
		task.schemas = ["app"]
		task.excludeObjects = ["app.legacy_*"]
		task.minObservationPeriod = "P90D"
		task.statementTimeout = "PT5S"
		task.reportFile = new File(testProjectDir, "index.json")
		task.markdownReportFile = new File(testProjectDir, "index.md")
		ReportIndexUsageCommand command = new ReportIndexUsageCommand()
		task.beforeRun(command)
		assertEquals(["app"], command.schemas)
		assertEquals(["app.legacy_*"], command.excludeObjects)
		assertEquals(Duration.ofDays(90), command.minObservationPeriod)
		assertEquals(Duration.ofSeconds(5), command.statementTimeout)
		assertEquals("index.json", command.reportFile.name)
		assertEquals("index.md", command.markdownReportFile.name)
	}
}
