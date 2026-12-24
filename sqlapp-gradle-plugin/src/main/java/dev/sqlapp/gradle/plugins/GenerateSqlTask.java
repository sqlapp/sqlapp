/**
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

package dev.sqlapp.gradle.plugins;

import java.io.File;
import java.util.List;
import java.util.stream.Collectors;

import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.GenerateSimpleSqlCommand;
import dev.sqlapp.data.db.sql.FileSqlExecutor;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.StandardOutSqlExecutor;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaNameFilter;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.TableNameFilter;
import dev.sqlapp.gradle.plugins.properties.SchemaTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.SqlTypeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TableTargetTaskProperty;
import dev.sqlapp.util.CommonUtils;

@DisableCachingByDefault
public abstract class GenerateSqlTask extends AbstractGenerateSqlTask<GenerateSimpleSqlCommand>
		implements SqlTypeTaskProperty, SchemaTargetTaskProperty, TableTargetTaskProperty {

	@Override
	protected GenerateSimpleSqlCommand createCommand() {
		return new GenerateSimpleSqlCommand();
	}

	@Override
	protected void run(GenerateSimpleSqlCommand command) {
		try {
			DbCommonObject<?> xmlObj = SchemaUtils.readXml(getTargetFile().getAsFile().get());
			command.setTarget(xmlObj);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
		File outputDirectory = null;
		if (getOutputDirectory().isPresent()) {
			outputDirectory = getOutputDirectory().get().getAsFile();
		}
		super.run(command);
		List<SqlOperation> sqlOperations = filterOperations(command.getSqlOperations());
		if (outputDirectory == null) {
			final StandardOutSqlExecutor executor = new StandardOutSqlExecutor();
			execute(executor, sqlOperations);
		} else {
			if (this.getDebug().getOrElse(false)) {
				final StandardOutSqlExecutor executor = new StandardOutSqlExecutor();
				execute(executor, sqlOperations);
			}
			long step = getOrElseChangeNumberStep();
			String encoding = getEncoding().getOrElse("UTF-8");
			if (getOutputAsMultiFiles().getOrElse(true)) {
				if (!outputDirectory.exists()) {
					outputDirectory.mkdirs();
				}
				long current = createCurrentNumber();
				String suffix = createFileSuffix();
				for (final SqlOperation operation : sqlOperations) {
					current = current + step;
					String fname = "" + createFilename(current, getOrElseNumberOfDigits(),
							toString(operation.getSqlType()) + "_" + createName(operation), suffix);
					final File file = new File(outputDirectory, fname);
					final FileSqlExecutor executor = new FileSqlExecutor(file, encoding);
					execute(executor, operation);
				}
			} else {
				if (!outputDirectory.exists()) {
					outputDirectory.mkdirs();
				}
				SqlOperation operation = CommonUtils.first(sqlOperations);
				long current = createCurrentNumber();
				current = current + step;
				final String suffix = createFileSuffix();
				final String fname = "" + createFilename(current, getOrElseNumberOfDigits(),
						toString(operation.getSqlType()) + "_" + createName(operation), suffix);
				final File file = new File(outputDirectory, fname);
				final FileSqlExecutor executor = new FileSqlExecutor(file, encoding);
				execute(executor, sqlOperations);
			}
		}
	}

	private List<SqlOperation> filterOperations(List<SqlOperation> operations) {
		SchemaNameFilter schemaNameFilter = new SchemaNameFilter();
		if (getIncludeSchemas().isPresent() && !getIncludeSchemas().get().isEmpty()) {
			schemaNameFilter.setIncludes(getIncludeSchemas().get().toArray(new String[0]));
		}
		if (getExcludeSchemas().isPresent() && !getExcludeSchemas().get().isEmpty()) {
			schemaNameFilter.setExcludes(getExcludeSchemas().get().toArray(new String[0]));
		}
		TableNameFilter tableNameFilter = new TableNameFilter();
		if (getIncludeTables().isPresent() && !getIncludeTables().get().isEmpty()) {
			tableNameFilter.setIncludes(getIncludeTables().get().toArray(new String[0]));
		}
		if (getExcludeTables().isPresent() && !getExcludeTables().get().isEmpty()) {
			tableNameFilter.setExcludes(getExcludeTables().get().toArray(new String[0]));
		}
		return operations.stream().filter(o -> {
			if (o.getOriginal() != null) {
				if ((o.getOriginal() instanceof Schema) || (o.getOriginal() instanceof AbstractSchemaObject)) {
					if (!schemaNameFilter.test(o.getOriginal())) {
						return false;
					}
					if (!tableNameFilter.test(o.getOriginal())) {
						return false;
					}
				}
				return true;
			}
			return true;
		}).collect(Collectors.toList());
	}
}
