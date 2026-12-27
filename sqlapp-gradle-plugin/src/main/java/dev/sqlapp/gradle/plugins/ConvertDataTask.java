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

import org.gradle.api.Action;
import org.gradle.work.DisableCachingByDefault;

import dev.sqlapp.data.db.command.export.ConvertDataCommand;
import dev.sqlapp.gradle.plugins.properties.ConvertersTaskProperty;
import dev.sqlapp.gradle.plugins.properties.CsvEncodingTaskProperty;
import dev.sqlapp.gradle.plugins.properties.JsonIndentOutputTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OutputDirectoryTaskProperty;
import dev.sqlapp.gradle.plugins.properties.OutputFileTypeTaskProperty;
import dev.sqlapp.gradle.plugins.properties.RecursiveTaskProperty;
import dev.sqlapp.gradle.plugins.properties.RemoveOriginalFileTaskProperty;
import dev.sqlapp.gradle.plugins.properties.SheetNameTaskProperty;

@DisableCachingByDefault
public abstract class ConvertDataTask extends AbstractDirectoryTask<ConvertDataCommand>
		implements OutputDirectoryTaskProperty, OutputFileTypeTaskProperty, SheetNameTaskProperty,
		CsvEncodingTaskProperty, ConvertersTaskProperty, JsonIndentOutputTaskProperty,
		RecursiveTaskProperty, RemoveOriginalFileTaskProperty {

	public void call(Action<ConvertDataTask> cons) {
		cons.execute(this);
	}

	@Override
	protected void beforeRun(ConvertDataCommand command) {
		super.beforeRun(command);
		command.getJsonConverter().setIndentOutput(getJsonIndentOutput().get());
	}

	@Override
	protected ConvertDataCommand createCommand() {
		return new ConvertDataCommand();
	}
}