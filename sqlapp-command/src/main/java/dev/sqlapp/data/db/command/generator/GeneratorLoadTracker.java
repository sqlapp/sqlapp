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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Entry;
import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Status;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.schemas.Table;

/** Records the state of a load. Another thread can read the result. */
final class GeneratorLoadTracker {
	private final List<Entry> entries = new ArrayList<>();
	private final Map<TableGeneratorConfig, Integer> positions = new IdentityHashMap<>();
	private boolean databaseTransactional;
	private boolean transactional;
	/** Rows of the running table; null when unknown. */
	private Long committed;

	synchronized void clear() {
		entries.clear();
		positions.clear();
	}

	synchronized void start(final List<Table> tables, final Map<Table, List<TableGeneratorConfig>> configs,
			final boolean transactional) {
		clear();
		databaseTransactional = transactional;
		for (final Table table : tables) {
			for (final TableGeneratorConfig config : configs.getOrDefault(table, List.of())) {
				positions.put(config, entries.size());
				entries.add(new Entry(table.getSchemaName(), table.getName(),
						config.getFile() == null ? null : config.getFile().getPath(), Status.NOT_STARTED, null, null,
						null));
			}
		}
	}

	synchronized void planned(final TableGeneratorConfig config, final long rows) {
		if (!positions.containsKey(config)) {
			// A subclass loads one configuration directly.
			return;
		}
		final Entry entry = entry(config);
		set(config, entry.status(), rows, entry.committedRows(), null);
	}

	synchronized void running(final TableGeneratorConfig config) {
		transactional = databaseTransactional;
		committed = 0L;
		set(config, Status.RUNNING, null, null, null);
	}

	/** The insert does not join the transaction of the command. */
	synchronized void notTransactional() {
		transactional = false;
	}

	/** The outcome of a commit is unknown until it returns. */
	synchronized void committing() {
		committed = null;
	}

	synchronized void committed(final Long rows) {
		committed = rows;
	}

	synchronized void completed(final TableGeneratorConfig config) {
		set(config, Status.COMPLETED, entry(config).plannedRows(), committed, null);
	}

	/**
	 * @param counted whether the driver has reported the rows of every batch so far
	 */
	synchronized void failed(final TableGeneratorConfig config, final boolean counted, final Throwable failure) {
		set(config, Status.FAILED, entry(config).plannedRows(), transactional && counted ? committed : null,
				failure.getMessage() == null ? failure.getClass().getName() : failure.getMessage());
	}

	synchronized GeneratorLoadResult result() {
		return new GeneratorLoadResult(entries);
	}

	private Entry entry(final TableGeneratorConfig config) {
		return entries.get(positions.get(config));
	}

	private void set(final TableGeneratorConfig config, final Status status, final Long planned, final Long rows,
			final String error) {
		final Entry entry = entry(config);
		entries.set(positions.get(config),
				new Entry(entry.schemaName(), entry.tableName(), entry.configFile(), status, planned, rows, error));
	}
}
