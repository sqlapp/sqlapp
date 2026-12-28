/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** State round-trip audit. Skipped actions are deliberately NOT execution coverage. */
class ConfigurationCacheAuditTest {

	@TempDir
	File testProjectDir

	private static List<String> taskTypes() {
		File sourceDirectory = new File('src/main/java/dev/sqlapp/gradle/plugins')
		assertTrue(sourceDirectory.isDirectory())
		return sourceDirectory.listFiles().findAll {
			it.name.endsWith('Task.java') && !it.name.startsWith('Abstract')
		}.collect { it.name - '.java' }.sort()
	}

	@ParameterizedTest
	@ValueSource(booleans = [false, true])
	void allTaskTypesStoreAndRestoreDefaultStateWithActionsSkipped(boolean isolatedProjects) {
		List<String> types = taskTypes()
		assertTrue(types.size() >= 81, types.toString())
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-state-audit'\n"
		new File(testProjectDir, 'input').mkdirs()
		String registrations = types.collect { type ->
			"""tasks.register('audit${type}', dev.sqlapp.gradle.plugins.${type}) {
    enabled = false
    if (it instanceof dev.sqlapp.gradle.plugins.AbstractDirectoryTask) { directory = file('input') }
}"""
		}.join('\n')
		String dependencies = types.collect { "'audit${it}'" }.join(', ')
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
${registrations}
tasks.register('auditAll') { dependsOn ${dependencies} }
"""
		List<String> args = ['auditAll', '--configuration-cache', '--offline', '--stacktrace']
		if (isolatedProjects) {
			args.add('-Dorg.gradle.unsafe.isolated-projects=true')
		}
		def runner = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath().withArguments(args)
		def first = runner.build()
		assertTrue(first.output.contains('Configuration cache entry stored'), first.output)
		def second = runner.build()
		assertTrue(second.output.contains('Reusing configuration cache'), second.output)
		for (String type : types) {
			assertEquals(TaskOutcome.SKIPPED, first.task(":audit${type}").outcome, first.output)
			assertEquals(TaskOutcome.SKIPPED, second.task(":audit${type}").outcome, second.output)
		}
		println("Audited ${types.size()} task types; actions skipped; isolatedProjects=${isolatedProjects}: ${types.join(', ')}")
	}

	@ParameterizedTest
	@ValueSource(strings = ['ConvertDataTask', 'ExportDataTask'])
	void skippedActionStillChecksUnsupportedConverterState(String type) {
		new File(testProjectDir, 'settings.gradle').text = "rootProject.name = 'cc-state-control'\n"
		new File(testProjectDir, 'build.gradle').text = """plugins { id 'dev.sqlapp.db' }
tasks.register('auditConverter', dev.sqlapp.gradle.plugins.${type}) {
    enabled = false
    if (it instanceof dev.sqlapp.gradle.plugins.AbstractDirectoryTask) { directory = file('.') }
    converters.put(String, new dev.sqlapp.data.converter.StringConverter())
}
"""
		def result = GradleRunner.create().withProjectDir(testProjectDir).withPluginClasspath()
				.withArguments('auditConverter', '--configuration-cache', '--offline').buildAndFail()
		assertTrue(result.output.contains("error writing value of type 'java.util.Locale'"), result.output)
	}
}
