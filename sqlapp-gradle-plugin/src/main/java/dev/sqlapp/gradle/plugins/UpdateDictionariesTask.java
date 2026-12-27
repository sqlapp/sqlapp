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

import java.util.function.Predicate;

import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.html.UpdateDictionariesCommand;
import dev.sqlapp.gradle.plugins.properties.CsvEncodingTaskProperty;
import dev.sqlapp.gradle.plugins.properties.DataSourceTaskProperty;
import dev.sqlapp.gradle.plugins.properties.DirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.FileTypeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.JsonIndentOutputTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OutputDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.RemoveOriginalFileTaskProperty;
import dev.sqlapp.gradle.plugins.properties.TargetFileTaskProperty;

@DisableCachingByDefault
public abstract class UpdateDictionariesTask extends AbstractDirectoryTask<UpdateDictionariesCommand>
		implements DataSourceTaskProperty, DirectoryTaskProperty, OutputDirectoryTaskProperty, FileTypeTaskProperty,
		TargetFileTaskProperty, CsvEncodingTaskProperty, JsonIndentOutputTaskProperty,
		RemoveOriginalFileTaskProperty {

	@Override
	protected UpdateDictionariesCommand createCommand() {
		return new UpdateDictionariesCommand();
	}

	private Predicate<String> withSchema;

	@Internal
	public Predicate<String> getWithSchema() {
		return withSchema;
	}

	public void setWithSchema(Predicate<String> withSchema) {
		this.withSchema = withSchema;
	}

	public void withSchema(Predicate<String> withSchema) {
		this.withSchema = withSchema;
	}

	@Input
	@Optional
	public abstract Property<Boolean> getOutputRemarksAsDisplayName();

	@Override
	protected void beforeRun(UpdateDictionariesCommand command) {
		super.beforeRun(command);
		command.getJsonConverter().setIndentOutput(getJsonIndentOutput().get());
		if (getWithSchema() != null) {
			command.setWithSchema(getWithSchema());
		}
		if (getOutputRemarksAsDisplayName().isPresent()) {
			command.setOutputRemarksAsDisplayName(getOutputRemarksAsDisplayName().get());
		}
	}

}
