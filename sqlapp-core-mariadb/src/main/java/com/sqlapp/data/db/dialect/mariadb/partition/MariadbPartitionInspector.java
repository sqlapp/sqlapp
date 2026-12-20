/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.mariadb.partition;

import java.util.Collection;
import java.util.List;

import com.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionInspector;
import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.schemas.Table;

/**
 * Reads the RANGE partitions of a MariaDB table. On MariaDB 10.5/10.6
 * ({@code nativeConvert = false}), a table in the same database with the same
 * name as a partition is reported as a pending detach. On MariaDB 10.7+
 * ({@code nativeConvert = true}), {@code CONVERT PARTITION ... TO TABLE} is
 * atomic so there is no pending detach state.
 */
public class MariadbPartitionInspector extends MySqlPartitionInspector {

	private final boolean nativeConvert;

	public MariadbPartitionInspector(boolean nativeConvert) {
		this.nativeConvert = nativeConvert;
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		return super.partitionsOf(parent, nativeConvert ? List.of() : tables);
	}
}
