/*
 * Copyright (C) 2007-2025 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-gradle-plugin.
 *
 * sqlapp-gradle-plugin is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-gradle-plugin is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-gradle-plugin.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.gradle.plugins

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.sql.DataSource

import org.gradle.api.Project;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir

import dev.sqlapp.data.db.datatype.DataType
import dev.sqlapp.data.db.dialect.DialectResolver
import dev.sqlapp.data.schemas.Catalog
import dev.sqlapp.data.schemas.Column
import dev.sqlapp.data.schemas.Schema
import dev.sqlapp.data.schemas.Table

class GenerateDataConfigTaskTest extends AbstractTaskTest{

	@TempDir
	protected File testOutputDir;
	@Test
	public void canAddTaskToProject() {
		copyDirectory(new File("./src/test/resources/generator"), new File(testProjectDir, "generator"));
		Project project = createProject(testProjectDir);
		SqlExecuteTask task =project.tasks.register('sqlExecute', SqlExecuteTask).get();
		task {
			directory=new File(testProjectDir, "generator")
			includes.add("**.sql")
			dataSource {
				driverClassName="org.hsqldb.jdbc.JDBCDriver"
				jdbcUrl="jdbc:hsqldb:mem:test"
				username="root"
				password="password"
			}
		}

		DataSource dataSourceObj=getDataSource(task.dataSource);
		dropTables(dataSourceObj, "TAB1", "TAB2");
		task.exec()
		GenerateDataConfigTask targetTask =project.tasks.register('generateSetting', GenerateDataConfigTask).get();
		targetTask {
			outputDirectory=testOutputDir
			includeSchemas.add("PUBLIC")
			foreignKeyDefinitionDirectory=new File(testProjectDir, "generator/foreignkey")
			dataSource {
				driverClassName="org.hsqldb.jdbc.JDBCDriver"
				jdbcUrl="jdbc:hsqldb:mem:test"
				username="root"
				password="password"
			}
		}
		targetTask.exec();
		assertNotNull(targetTask.internalCommand().foreignKeyDefinitionDirectory)
		dropTables(dataSourceObj, "TAB1");
	}

	@Test
	public void canGenerateYamlFromSchemaXmlWithFactoryOptions() {
		Catalog catalog = new Catalog();
		catalog.setDialect(DialectResolver.getInstance().getDialect("postgres", 16, 0));
		Schema schema = new Schema("app");
		Table table = new Table("orders");
		Column id = new Column("id").setDataType(DataType.INT).setNotNull(true);
		Column status = new Column("status").setDataType(DataType.VARCHAR).setLength(16);
		table.getColumns().add(id);
		table.getColumns().add(status);
		table.setPrimaryKey(id);
		schema.getTables().add(table);
		catalog.getSchemas().add(schema);
		File schemaXml = new File(testProjectDir, "schema.xml");
		catalog.writeXml(schemaXml);

		Project project = createProject(testProjectDir);
		GenerateDataConfigTask targetTask = project.tasks.register('generateYamlFromXml', GenerateDataConfigTask).get();
		targetTask {
			targetFile = schemaXml
			outputDirectory = testOutputDir
			fileType = 'YAML'
			generatorConfigFactory {
				withSchemaName = true
				rowAmplificationFactor = { t -> 5 }
			}
		}
		targetTask.exec();

		File yamlFile = new File(testOutputDir, "orders.yaml");
		assertTrue(yamlFile.isFile());
		String content = yamlFile.getText("UTF-8");
		assertTrue(content.contains("iterator(5)"), content);
		assertTrue(content.contains('\\"app\\".\\"orders\\"') || content.contains("app.orders"), content);
	}
}
