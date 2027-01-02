/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-testdata.
 *
 * sqlapp-testdata is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-testdata is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-testdata.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.testdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.db.command.dataconfig.ConfigFileType;
import dev.sqlapp.data.db.command.generator.GenerateDataConfigCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataFileCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.generator.GenerateDataTreeJsonlCommand;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.command.generator.factory.TableGeneratorConfigFactory;
import dev.sqlapp.util.CommonUtils;

class TestDataGenerationTest {
	private static final String TABLE = "CREATE TABLE CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(50) NOT NULL,"
			+ " NAME_KANA VARCHAR(50), EMAIL VARCHAR(100) NOT NULL UNIQUE, ZIP_CODE VARCHAR(8), PREF VARCHAR(10),"
			+ " CITY VARCHAR(30), NOTE VARCHAR(20))";

	@TempDir
	Path directory;

	private HikariDataSource dataSource(final String name) throws Exception {
		final HikariDataSource ds = new HikariDataSource();
		ds.setJdbcUrl("jdbc:hsqldb:mem:" + name);
		ds.setUsername("SA");
		ds.setPassword("");
		try (Connection connection = ds.getConnection(); Statement statement = connection.createStatement()) {
			statement.execute("DROP TABLE CUSTOMERS IF EXISTS");
			statement.execute(TABLE);
		}
		return ds;
	}

	/** Each format must carry the generators from the template to the database. */
	@ParameterizedTest
	@EnumSource(value = ConfigFileType.class, names = { "YAML", "JSON", "TOML", "EXCEL" })
	void templatesSuggestGeneratorsAndInsertRelatedValues(final ConfigFileType type) throws Exception {
		final String db = "testdata_" + type;
		final GenerateDataConfigCommand template = new GenerateDataConfigCommand();
		template.setDataSource(dataSource(db));
		template.setOutputDirectory(directory.toFile());
		template.setFileType(type);
		template.setIncludeTables("CUSTOMERS");
		template.setDataLocale("ja-JP");
		template.run();

		final File file = directory.toFile().listFiles()[0];
		final TableGeneratorConfig config = new TableGeneratorConfigFactory().fromFile(file);
		assertEquals("ja-JP", config.getLocale());
		assertEquals("person.fullName", config.getColumns().get("NAME").getGenerator());
		// TOML has no null, so an unset value is read back as an empty text.
		assertTrue(CommonUtils.isEmpty(config.getColumns().get("NAME").getNextValue()));
		assertEquals("internet.email", config.getColumns().get("EMAIL").getGenerator());
		assertEquals("address.region", config.getColumns().get("PREF").getGenerator());
		assertNull(config.getColumns().get("NOTE").getGenerator());
		assertNull(config.getFilter());
		config.setFilter(Map.of("address.region", List.of("東京都", "大阪府")));
		new TableGeneratorConfigFactory().writeFile(directory.toFile(), java.util.Locale.JAPANESE, config);

		final HikariDataSource target = new HikariDataSource();
		target.setJdbcUrl("jdbc:hsqldb:mem:" + db);
		target.setUsername("SA");
		target.setPassword("");
		final GenerateDataInsertCommand insert = new GenerateDataInsertCommand();
		insert.setDataSource(target);
		insert.setDirectory(directory.toFile());
		insert.setIncludeTables("CUSTOMERS");
		insert.setRandomSeed(42L);
		insert.run();

		final List<String[]> addresses = TsvResource.read("ja-JP/addresses.tsv");
		try (Connection connection = DriverManager.getConnection("jdbc:hsqldb:mem:" + db, "SA", "");
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT * FROM CUSTOMERS")) {
			int count = 0;
			while (rs.next()) {
				count++;
				final String zip = rs.getString("ZIP_CODE");
				final String pref = rs.getString("PREF");
				final String city = rs.getString("CITY");
				assertTrue(addresses.stream()
						.anyMatch(a -> a[0].equals(zip) && a[2].equals(pref) && a[3].equals(city)), zip + pref + city);
				assertTrue(rs.getString("EMAIL").contains("@example."));
				assertTrue(pref.equals("東京都") || pref.equals("大阪府"), pref);
			}
			assertEquals(100, count);
		}
	}

	private static TableGeneratorConfig config(final String locale, final String... columns) {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("CUSTOMERS");
		config.setLocale(locale);
		config.setDataSourceExpression("iterator(5)");
		for (final String column : columns) {
			final String[] args = column.split("=");
			final ColumnGeneratorConfig columnConfig = new ColumnGeneratorConfig();
			columnConfig.setName(args[0]);
			columnConfig.setGenerator(args[1]);
			config.addColumn(columnConfig);
		}
		return config;
	}

	private List<String> csv(final String name, final String dataLocale, final Long seed,
			final TableGeneratorConfig config) throws Exception {
		return csv(name, dataLocale, seed, config, null);
	}

	private List<String> csv(final String name, final String dataLocale, final Long seed,
			final TableGeneratorConfig config, final Map<String, List<String>> filter) throws Exception {
		final GenerateDataFileCommand command = new GenerateDataFileCommand();
		command.setDataSource(dataSource("testdata_files"));
		command.setIncludeTables("CUSTOMERS");
		command.setOutputDirectory(directory.resolve(name).toFile());
		command.setTableConfigs(Map.of("CUSTOMERS", List.of(config)));
		command.setDataLocale(dataLocale);
		command.setDataFilter(filter);
		command.setRandomSeed(seed);
		command.run();
		return Files.readAllLines(command.getWrittenFiles().get("CUSTOMERS").toPath());
	}

	@Test
	void theConfigurationLocaleWinsOverTheCommandLocale() throws Exception {
		assertTrue(csv("a", "en-US", 1L, config("ja-JP", "ZIP_CODE=address.postalCode")).get(1)
				.matches(".*\\d{3}-\\d{4}.*"));
		assertTrue(csv("zh", "zh", 1L, config(null, "ZIP_CODE=address.postalCode", "PREF=address.countryCode"))
				.get(1).contains("CN"));
		assertTrue(csv("b", "en-US", 1L, config(null, "ZIP_CODE=address.postalCode")).get(1)
				.matches(".*(?<![\\d-])\\d{5}(?![\\d-]).*"));
	}

	@Test
	void aSeedRepeatsValuesAndAnotherColumnDoesNotChangeThem() throws Exception {
		final List<String> first = csv("a", "ja", 7L, config(null, "NAME=person.fullName"));
		assertEquals(first, csv("b", "ja", 7L, config(null, "NAME=person.fullName")));
		final List<String> both = csv("c", "ja", 7L,
				config(null, "NAME=person.fullName", "CITY=address.city", "EMAIL=internet.email"));
		for (int i = 1; i < first.size(); i++) {
			final String name = first.get(i).replace(",", "");
			assertTrue(both.get(i).contains(name), both.get(i) + " / " + name);
		}
	}

	@Test
	void formatExpressionAndNullRateApplyToGenerators() throws Exception {
		final TableGeneratorConfig config = config("ja-JP", "NAME=person.fullName", "CITY=address.city");
		config.getColumns().get("NAME").setFormatExpression("_value.replace(' ', '') + '様'");
		config.getColumns().get("CITY").setNullRate(1.0);
		for (final String line : csv("a", null, 1L, config).subList(1, 6)) {
			assertTrue(line.contains("様") && !line.contains(" ") && !line.contains("市"), line);
		}
	}

	@Test
	void groupsGiveASecondAddress() throws Exception {
		final List<String> lines = csv("a", null, 1L,
				config("ja-JP", "NAME=address.region@shipping", "NOTE=address.region@shipping", "PREF=address.region"));
		int different = 0;
		for (final String line : lines.subList(1, 6)) {
			final List<String> values = java.util.Arrays.stream(line.split(",")).filter(v -> !v.isEmpty()).toList();
			assertEquals(3, values.size(), line);
			assertEquals(values.get(0), values.get(2), line);
			different += values.get(0).equals(values.get(1)) ? 0 : 1;
		}
		assertTrue(different > 0);
	}

	@Test
	void theFilterOfTheConfigurationReplacesTheOneOfTheCommand() throws Exception {
		final Map<String, List<String>> command = Map.of("address.region", List.of("沖縄県"));
		final TableGeneratorConfig config = config("ja-JP", "PREF=address.region", "NOTE=address.region@shipping");
		assertRegions(csv("a", null, 1L, config, command), "沖縄県", "沖縄県");
		config.setFilter(Map.of("address.region", List.of("東京都"), "address.region@shipping", List.of("大阪府")));
		assertRegions(csv("b", null, 1L, config, command), "東京都", "大阪府");
		config.setFilter(Map.of("address.region@shiping", List.of("大阪府")));
		assertTrue(assertThrows(RuntimeException.class, () -> csv("c", null, 1L, config, command)).toString()
				.contains("has no effect"));
		config.setFilter(Map.of("address.full", List.of("大阪府")));
		final String message = assertThrows(RuntimeException.class, () -> csv("d", null, 1L, config, command))
				.toString();
		assertTrue(message.contains("Cannot filter by address.full") && message.contains("address.region,"), message);
		config.setFilter(Map.of());
		assertTrue(csv("e", null, 1L, config, command).stream().anyMatch(l -> !l.contains("沖縄県") && l.contains("県")));
	}

	private static void assertRegions(final List<String> lines, final String pref, final String note) {
		for (final String line : lines.subList(1, 6)) {
			assertEquals(List.of(pref, note),
					java.util.Arrays.stream(line.split(",")).filter(v -> !v.isEmpty()).toList());
		}
	}

	@Test
	void theBaseTimeDecidesTheCardExpiry() throws Exception {
		final TableGeneratorConfig config = config("ja-JP", "NOTE=payment.cardExpiry");
		config.setBaseTime(java.time.LocalDateTime.of(2040, 1, 1, 0, 0));
		final List<String> lines = csv("expiry", null, 1L, config);
		assertTrue(lines.subList(1, 6).stream().allMatch(l -> l.matches(".*\\d\\d/4[0-5].*")), lines::toString);
	}

	@Test
	void aSingleFilterValueNeedsNoList() throws Exception {
		final Path file = directory.resolve("single.yaml");
		Files.writeString(file, "name: CUSTOMERS\nfilter:\n  address.regionCode: 13\n");
		assertEquals(Map.of("address.regionCode", List.of("13")),
				new TableGeneratorConfigFactory().fromFile(file.toFile()).getFilter());
	}

	/** A birth date must fit date, timestamp and text columns, and an age a number. */
	@Test
	void birthDatesAndCoordinatesSuitTheTypeOfTheColumn() throws Exception {
		try (HikariDataSource ds = dataSource("testdata_birth");
				Connection connection = ds.getConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("DROP TABLE PEOPLE IF EXISTS");
			statement.execute("CREATE TABLE PEOPLE (ID INTEGER PRIMARY KEY, BIRTH_DATE DATE, BIRTHDAY TIMESTAMP,"
					+ " DATE_OF_BIRTH VARCHAR(10), AGE INTEGER, LATITUDE DECIMAL(9,6), LONGITUDE DOUBLE)");
			final GenerateDataConfigCommand template = new GenerateDataConfigCommand();
			template.setDataSource(ds);
			template.setOutputDirectory(directory.toFile());
			template.setFileType(ConfigFileType.YAML);
			template.setIncludeTables("PEOPLE");
			template.setDataLocale("ja-JP");
			template.run();
		}
		final TableGeneratorConfig config = new TableGeneratorConfigFactory()
				.fromFile(directory.toFile().listFiles()[0]);
		for (final String name : List.of("BIRTH_DATE", "BIRTHDAY", "DATE_OF_BIRTH")) {
			assertEquals("person.birthDate", config.getColumns().get(name).getGenerator());
		}
		assertEquals("address.latitude", config.getColumns().get("LATITUDE").getGenerator());
		assertEquals("address.longitude", config.getColumns().get("LONGITUDE").getGenerator());
		config.getColumns().get("AGE").setGenerator("person.age");
		config.setFilter(Map.of("person.age", List.of("30-39")));
		config.setBaseTime(java.time.LocalDateTime.of(2027, 1, 2, 0, 0));
		config.setDataSourceExpression("iterator(20)");
		final HikariDataSource ds = new HikariDataSource();
		ds.setJdbcUrl("jdbc:hsqldb:mem:testdata_birth");
		ds.setUsername("SA");
		ds.setPassword("");
		final dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand insert = new dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand();
		insert.setDataSource(ds);
		insert.setTableConfigs(Map.of("PEOPLE", List.of(config)));
		insert.run();
		try (HikariDataSource check = new HikariDataSource()) {
			check.setJdbcUrl("jdbc:hsqldb:mem:testdata_birth");
			check.setUsername("SA");
			check.setPassword("");
			try (Connection connection = check.getConnection();
					Statement statement = connection.createStatement();
					ResultSet rs = statement.executeQuery("SELECT * FROM PEOPLE")) {
				int count = 0;
				while (rs.next()) {
					count++;
					assertTrue(rs.getDouble("LATITUDE") > 20 && rs.getDouble("LONGITUDE") > 120);
					final String date = rs.getDate("BIRTH_DATE").toString();
					assertEquals(date, rs.getString("DATE_OF_BIRTH"));
					assertEquals(date + " 00:00:00", rs.getString("BIRTHDAY").substring(0, 19));
					assertEquals(rs.getInt("AGE"), java.time.Period
							.between(java.time.LocalDate.parse(date), java.time.LocalDate.of(2027, 1, 2)).getYears());
				}
				assertEquals(20, count);
			}
		}
	}

	@Test
	void treeJsonlUsesGenerators() throws Exception {
		final GenerateDataTreeJsonlCommand command = new GenerateDataTreeJsonlCommand();
		command.setDataSource(dataSource("testdata_tree"));
		command.setIncludeTables("CUSTOMERS");
		command.setOutputFile(directory.resolve("tree.jsonl").toFile());
		command.setTableConfigs(Map.of("CUSTOMERS", List.of(config(null, "EMAIL=internet.email", "NOTE=person.birthDate"))));
		command.setDataLocale("en-US");
		command.run();
		final List<String> lines = Files.readAllLines(directory.resolve("tree.jsonl"));
		assertEquals(5, lines.size());
		assertTrue(lines.get(0).contains("@example."));
		assertTrue(lines.get(0).matches(".*\"\\d{4}-\\d{2}-\\d{2}\".*"), lines.get(0));
	}

	@Test
	void unknownNamesAndLocalesAreReportedWithTheChoices() {
		final String name = assertThrows(RuntimeException.class,
				() -> csv("a", null, null, config("en-US", "NAME=person.fullNameKana"))).toString();
		assertTrue(name.contains("person.fullNameKana") && name.contains("person.fullName,"), name);
		final String locale = assertThrows(RuntimeException.class,
				() -> csv("a", null, null, config("en-GB", "NAME=person.fullName"))).toString();
		assertTrue(locale.contains("en-GB") && locale.contains("en-US, ja-JP, zh-CN"), locale);
		assertFalse(Files.exists(directory.resolve("a/CUSTOMERS.csv")));
	}
}
