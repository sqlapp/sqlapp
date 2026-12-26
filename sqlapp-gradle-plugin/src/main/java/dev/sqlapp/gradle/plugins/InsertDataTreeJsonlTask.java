/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.generator.InsertDataTreeJsonlCommand;
import dev.sqlapp.gradle.plugins.properties.ForeignKeyDefinitionDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentCatalogTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OnlyCurrentSchemaTaskProperty;
import dev.sqlapp.gradle.plugins.properties.SchemaTargetTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TableTargetTaskProperty;

@DisableCachingByDefault
public abstract class InsertDataTreeJsonlTask extends AbstractDbTask<InsertDataTreeJsonlCommand>
		implements SchemaTargetTaskProperty, TableTargetTaskProperty, OnlyCurrentCatalogTaskProperty,
		OnlyCurrentSchemaTaskProperty, ForeignKeyDefinitionDirectoryTaskProperty {

	@InputFile
	@PathSensitive(PathSensitivity.RELATIVE)
	public abstract RegularFileProperty getInputFile();

	@Input
	public abstract Property<String> getRootTableName();

	@Input
	public abstract Property<Integer> getRootBatchSize();

	@Input
	public abstract Property<Long> getCommitEveryRootBatches();

	public InsertDataTreeJsonlTask() {
		getRootBatchSize().convention(500);
		getCommitEveryRootBatches().convention(Long.MAX_VALUE);
	}

	@Override
	protected void beforeRun(InsertDataTreeJsonlCommand command) {
		if (getInputFile().isPresent()) {
			command.setInputFile(getInputFile().get().getAsFile());
		}
		if (getRootTableName().isPresent()) {
			command.setRootTableName(getRootTableName().get());
		}
		command.setRootBatchSize(getRootBatchSize().get());
		command.setCommitEveryRootBatches(getCommitEveryRootBatches().get());
	}

	@Override
	protected InsertDataTreeJsonlCommand createCommand() {
		return new InsertDataTreeJsonlCommand();
	}
}
