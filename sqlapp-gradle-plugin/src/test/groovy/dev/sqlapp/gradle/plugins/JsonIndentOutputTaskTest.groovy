/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertTrue

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

import dev.sqlapp.util.TomlConverter
import dev.sqlapp.util.YamlConverter

class JsonIndentOutputTaskTest extends AbstractTaskTest {

	@ParameterizedTest
	@ValueSource(classes = [ConvertDataTask, GenerateHtmlDocsTask, UpdateDictionariesTask])
	void defaultsToIndentedJsonAndMapsProviderAtExecution(Class<?> taskType) {
		def project = createProject(testProjectDir)
		def task = project.tasks.create('jsonOutput', taskType)
		if (task instanceof AbstractDirectoryTask) {
			task.directory.set(testProjectDir)
		}
		assertTrue(task.jsonIndentOutput.get())
		def command = task.createCommand()
		task.beforeRun(command)
		assertTrue(command.jsonConverter.toJsonString([value: 1]).contains('\n'))

		task.jsonIndentOutput.set(project.providers.provider { false })
		command = task.createCommand()
		task.beforeRun(command)
		assertEquals('{"value":1}', command.jsonConverter.toJsonString([value: 1]))

		task.jsonIndentOutput.set(true)
		command = task.createCommand()
		task.beforeRun(command)
		assertTrue(command.jsonConverter.toJsonString([value: 1]).contains('\n'))
	}

	@Test
	void yamlAndTomlDoNotUseJsonIndentation() {
		for (def converter : [new YamlConverter(), new TomlConverter()]) {
			converter.setIndentOutput(false)
			String compact = converter.toJsonString([nested: [value: 1], values: [1, 2]])
			converter.setIndentOutput(true)
			assertEquals(compact, converter.toJsonString([nested: [value: 1], values: [1, 2]]))
		}
	}
}
