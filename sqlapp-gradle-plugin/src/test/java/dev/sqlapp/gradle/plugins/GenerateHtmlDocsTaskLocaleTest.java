/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.IllformedLocaleException;
import java.util.Locale;

import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.html.GenerateHtmlDocsCommand;

class GenerateHtmlDocsTaskLocaleTest {

	@Test
	void localeConventionAndStrictLanguageTagValidation() {
		final Project project = ProjectBuilder.builder().build();
		final GenerateHtmlDocsTask task = project.getTasks().create("htmlDocsTest", GenerateHtmlDocsTask.class);

		assertEquals(Locale.getDefault().toLanguageTag(), task.getLocale().get());

		task.getLocale().set("ja-JP");
		final GenerateHtmlDocsCommand validCmd = task.createCommand();
		task.beforeRun(validCmd);
		assertEquals(Locale.JAPAN, validCmd.getLocale());

		task.getLocale().set("not_a_valid_tag!!!");
		final GenerateHtmlDocsCommand invalidCmd = task.createCommand();
		assertThrows(IllformedLocaleException.class, () -> task.beforeRun(invalidCmd));
	}
}
