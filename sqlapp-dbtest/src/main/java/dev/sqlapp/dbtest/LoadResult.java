/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.util.List;

import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;

/**
 * What a load did.
 *
 * @param tables   the tables of the data set in insert order
 * @param counters the checked identity counters. The action
 *                 {@link dev.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action#BEHIND
 *                 BEHIND} marks a counter that {@link SyncCounters#AUTO} left alone
 *                 although the next automatic key can collide
 */
public record LoadResult(List<LoadedTable> tables, List<GeneratedKeyCounters.Result> counters) {

	public LoadResult {
		tables = List.copyOf(tables);
		counters = List.copyOf(counters);
	}

	/**
	 * @param schemaName   schema of the table, or null
	 * @param tableName    name of the table
	 * @param deletedRows  rows deleted before the insert
	 * @param insertedRows rows inserted
	 */
	public record LoadedTable(String schemaName, String tableName, long deletedRows, long insertedRows) {
	}
}
