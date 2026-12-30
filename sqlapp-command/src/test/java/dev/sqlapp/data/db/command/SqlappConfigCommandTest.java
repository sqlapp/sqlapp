/**
 * Copyright (C) 2007-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.db.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.converter.HexBinaryConverter;
import dev.sqlapp.data.db.command.export.ConvertDataCommand;
import dev.sqlapp.data.schemas.rowiterator.DataFormat;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlExecutor;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ReleaseConnectionHandler;
import dev.sqlapp.jdbc.function.SQLConsumer;

class SqlappConfigCommandTest {

	@AfterEach
	void tearDown() {
		SqlappConfig.resetDefault();
	}

	private static final class DummyFile2DsCommand extends AbstractFile2DataSourceCommand<Table> {
		@Override
		protected List<Table> getTarget(final List<DbCommonObject<?>> totalObjects, final Connection connection,
				final Dialect dialect) {
			return List.of();
		}

		@Override
		protected void handle(final Table obj, final SqlFactoryRegistry sqlFactoryRegistry, final Connection connection,
				final Dialect dialect) {
		}
	}

	@Test
	void commandsResolveConvertersSqlExecutorAndHandlersLazilyFromSqlappConfig() {
		final DummyFile2DsCommand cmd = new DummyFile2DsCommand();
		assertSame(Converters.standard(), cmd.getConverters());

		final SqlExecutor customExecutor = operations -> {
		};
		final ReleaseConnectionHandler customRelease = (ds, conn) -> {
		};
		final SQLConsumer<Connection> customCommit = conn -> {
		};

		SqlappConfig.setDefault(SqlappConfig.builder()
				.converters(Converters::toIsoDateFormat)
				.sqlExecutor(customExecutor)
				.releaseConnectionHandler(customRelease)
				.commitHandler(customCommit)
				.build());

		assertSame(SqlappConfig.getDefault().getConverters(), cmd.getConverters());
		assertSame(customExecutor, cmd.getSqlExecutor());
		assertSame(customRelease, cmd.getReleaseConnectionHandler());
		assertSame(customCommit, cmd.getCommitHandler());

		final Converters explicitConverters = new Converters();
		cmd.setConverters(explicitConverters);
		assertSame(explicitConverters, cmd.getConverters());
	}

	@Test
	void convertDataCommandCsvFollowsPerColumnPrecedence(@TempDir final Path tempDir) throws Exception {
		final Dialect dialect = DialectResolver.getInstance().getDialect("standard", 1, 0);
		final Table table = new Table("events");
		final Column tsCol = new Column("created_at").setDataType(DataType.TIMESTAMP);
		final Column binCol = new Column("payload").setDataType(DataType.BINARY);
		final Column hexCol = new Column("hex_payload").setDataType(DataType.BINARY);
		hexCol.setFormatter(new HexBinaryConverter());
		table.getColumns().add(tsCol);
		table.getColumns().add(binCol);
		table.getColumns().add(hexCol);
		table.setDialect(dialect);

		final Timestamp ts = Timestamp.valueOf("2026-12-29 10:15:30");
		final byte[] bytes = "ABC".getBytes(StandardCharsets.UTF_8);
		final Row row = table.newRow();
		row.put(tsCol, ts);
		row.put(binCol, bytes);
		row.put(hexCol, bytes);
		table.getRows().add(row);

		final File xmlFile = tempDir.resolve("events.xml").toFile();
		table.writeXml(xmlFile);

		final Path csvOut = tempDir.resolve("events.csv");

		// 1) Built-in default: binary stays Base64
		final ConvertDataCommand cmdDefault = new ConvertDataCommand();
		cmdDefault.setFiles(List.of(xmlFile));
		cmdDefault.setOutputFileType(DataFormat.CSV);
		cmdDefault.run();
		final String defaultCsv = Files.readString(csvOut, StandardCharsets.UTF_8);
		assertTrue(defaultCsv.contains(Base64.getEncoder().encodeToString(bytes)), defaultCsv);
		assertTrue(defaultCsv.contains("2026-12-29 10:15:30"), defaultCsv);
		Files.deleteIfExists(csvOut);

		// 2) SqlappConfig toIsoDateFormat(): timestamp becomes ISO while binary stays Base64
		SqlappConfig.setDefault(SqlappConfig.builder().converters(Converters::toIsoDateFormat).build());
		final ConvertDataCommand cmdIso = new ConvertDataCommand();
		cmdIso.setFiles(List.of(xmlFile));
		cmdIso.setOutputFileType(DataFormat.CSV);
		cmdIso.run();
		final String isoCsv = Files.readString(csvOut, StandardCharsets.UTF_8);
		final String expectedIso = SqlappConfig.getDefault().getConverters().convertString(ts.toLocalDateTime());
		assertTrue(isoCsv.contains(expectedIso), isoCsv);
		assertTrue(isoCsv.contains(Base64.getEncoder().encodeToString(bytes)), isoCsv);
		Files.deleteIfExists(csvOut);

		// 3) Explicit command.setConverters(...) overrides all columns
		final ConvertDataCommand cmdExplicit = new ConvertDataCommand();
		cmdExplicit.setFiles(List.of(xmlFile));
		cmdExplicit.setOutputFileType(DataFormat.CSV);
		cmdExplicit.setConverters(new Converters());
		cmdExplicit.run();
		final String explicitCsv = Files.readString(csvOut, StandardCharsets.UTF_8);
		assertTrue(explicitCsv.contains("2026-12-29 10:15:30"), explicitCsv);
		assertEquals(2, explicitCsv.split(Base64.getEncoder().encodeToString(bytes), -1).length - 1, explicitCsv);
	}
}
