/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.*

import java.time.Duration

import org.gradle.api.Project
import org.junit.jupiter.api.Test

import dev.sqlapp.data.db.command.diagnostics.CheckDatabaseHealthCommand

class CheckDatabaseHealthTaskTest extends AbstractTaskTest {

	private CheckDatabaseHealthTask task() {
		Project project = createProject(testProjectDir)
		project.getPlugins().apply(DbPlugin.class)
		return (CheckDatabaseHealthTask) project.tasks.checkDatabaseHealth
	}

	@Test
	void defaultsAreThoseOfTheCommand() {
		CheckDatabaseHealthCommand command = new CheckDatabaseHealthCommand()
		task().beforeRun(command)
		CheckDatabaseHealthCommand defaults = new CheckDatabaseHealthCommand()
		assertEquals(defaults.rules, command.rules)
		assertEquals(defaults.warnAtPercent, command.warnAtPercent)
		assertEquals(defaults.errorAtPercent, command.errorAtPercent)
		assertEquals(defaults.wraparoundWarnAtPercent, command.wraparoundWarnAtPercent)
		assertEquals(defaults.wraparoundErrorAtPercent, command.wraparoundErrorAtPercent)
		assertEquals(defaults.statementTimeout, command.statementTimeout)
		assertNull(command.failOnIndeterminate)
		assertNull(command.reportFile)
	}

	@Test
	void settingsArePassedOn() {
		CheckDatabaseHealthTask task = task()
		task.rules = ["HLT001", "HLT002"]
		task.schemas = ["app"]
		task.excludeObjects = ["app.legacy_*"]
		task.warnAtPercent = 60
		task.errorAtPercent = 82.5
		task.wraparoundWarnAtPercent = 30
		task.wraparoundErrorAtPercent = 45.5
		task.statementTimeout = "PT5S"
		task.failOnSeverity = "WARNING"
		task.failOnIndeterminate = false
		task.reportFile = new File(testProjectDir, "health.json")
		task.markdownReportFile = new File(testProjectDir, "health.md")
		CheckDatabaseHealthCommand command = new CheckDatabaseHealthCommand()
		task.beforeRun(command)
		assertEquals(["HLT001", "HLT002"], command.rules)
		assertEquals(["app"], command.schemas)
		assertEquals(["app.legacy_*"], command.excludeObjects)
		assertEquals(new BigDecimal("60"), command.warnAtPercent)
		assertEquals(new BigDecimal("82.5"), command.errorAtPercent)
		assertEquals(new BigDecimal("30"), command.wraparoundWarnAtPercent)
		assertEquals(new BigDecimal("45.5"), command.wraparoundErrorAtPercent)
		assertEquals(Duration.ofSeconds(5), command.statementTimeout)
		assertEquals("WARNING", command.failOnSeverity)
		assertFalse(command.failOnIndeterminate)
		assertEquals("health.json", command.reportFile.name)
		assertEquals("health.md", command.markdownReportFile.name)
	}
}
