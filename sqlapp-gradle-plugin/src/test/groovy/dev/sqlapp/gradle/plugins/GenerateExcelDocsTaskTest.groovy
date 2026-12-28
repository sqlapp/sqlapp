/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-gradle-plugin.
 */
package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertNotNull
import static org.junit.jupiter.api.Assertions.assertTrue

import org.gradle.api.Project
import org.junit.jupiter.api.Test

import dev.sqlapp.data.db.datatype.DataType
import dev.sqlapp.data.schemas.Catalog
import dev.sqlapp.data.schemas.Column
import dev.sqlapp.data.schemas.Schema
import dev.sqlapp.data.schemas.Table

class GenerateExcelDocsTaskTest extends AbstractTaskTest {

	@Test
	void testRegisteredAndExecutes() {
		Project project = createProject(testProjectDir)
		project.plugins.apply(DbPlugin)

		GenerateExcelDocsTask task = project.tasks.named("generateExcelDocs", GenerateExcelDocsTask).get()
		assertNotNull(task)
		assertTrue(task.includeViews.get())
		assertTrue(task.includeDocumentationGaps.get())
		assertEquals(100_000, task.maxRowsPerSheet.get())

		File schemaFile = new File(testProjectDir, "schema.xml")
		Catalog catalog = new Catalog("APP")
		Schema schema = new Schema("PUBLIC")
		Table table = new Table("USERS")
		table.getColumns().add(new Column("ID").setDataType(DataType.BIGINT).setNotNull(true))
		schema.getTables().add(table)
		catalog.getSchemas().add(schema)
		catalog.writeXml(schemaFile)

		File outFile = new File(testProjectDir, "out/schema-docs.xlsx")
		task.targetFile.set(schemaFile)
		task.outputFile.set(outFile)
		task.exec()

		assertTrue(outFile.isFile())
	}
}
