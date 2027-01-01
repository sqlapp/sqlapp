/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Locale;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.datatype.DataType;

class GeneratorWorkbookGeneratorColumnTest {
	private static final java.util.Map<String, List<String>> FILTER = java.util.Map.of("address.region",
			List.of("東京都", "大阪府"), "person.gender", List.of("FEMALE"));

	private static Workbook write(final Locale locale) {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		config.setLocale("ja-JP");
		config.setFilter(FILTER);
		final ColumnGeneratorConfig name = new ColumnGeneratorConfig();
		name.setName("NAME");
		name.setDataType(DataType.VARCHAR);
		name.setGenerator("person.fullName");
		config.addColumn(name);
		final ColumnGeneratorConfig status = new ColumnGeneratorConfig();
		status.setName("STATUS");
		status.setDataType(DataType.VARCHAR);
		config.addColumn(status);
		final Workbook workbook = new XSSFWorkbook();
		for (final GeneratorConfigWorkbook sheet : GeneratorConfigWorkbook.values()) {
			sheet.writeSheet(config, locale, workbook);
		}
		// Candidate values as a user enters them, one in each cell.
		final Row row = workbook.getSheet("Column").getRow(2);
		row.getCell(8).setCellValue("A");
		row.getCell(9).setCellValue("B");
		return workbook;
	}

	@ParameterizedTest
	@ValueSource(strings = { "en", "ja", "fr" })
	void keepsLocaleGeneratorAndValues(final String language) throws Exception {
		try (Workbook workbook = write(Locale.forLanguageTag(language))) {
			final TableGeneratorConfig config = GeneratorConfigWorkbook.readWorkbook(workbook);
			assertEquals("ja-JP", config.getLocale());
			assertEquals(FILTER, config.getFilter());
			assertEquals("person.fullName", config.getColumns().get("NAME").getGenerator());
			assertNull(config.getColumns().get("STATUS").getGenerator());
			assertEquals(List.of("A", "B"), config.getColumns().get("STATUS").getValues());
		}
	}

	@Test
	void readsWorkbooksWithoutTheGeneratorColumn() throws Exception {
		try (Workbook workbook = write(Locale.ENGLISH)) {
			final Sheet sheet = workbook.getSheet("Column");
			for (final Row row : sheet) {
				row.shiftCellsLeft(8, row.getLastCellNum() - 1, 1);
			}
			final TableGeneratorConfig config = GeneratorConfigWorkbook.readWorkbook(workbook);
			assertNull(config.getColumns().get("STATUS").getGenerator());
			assertEquals(List.of("A", "B"), config.getColumns().get("STATUS").getValues());
		}
	}
}
