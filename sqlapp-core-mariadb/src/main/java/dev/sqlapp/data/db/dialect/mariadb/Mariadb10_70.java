/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mariadb.
 */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionApplySupport;
import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionDdlFactory;
import dev.sqlapp.data.db.dialect.mariadb.partition.MariadbPartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;

/**
 * MariaDB 10.7 dialect. Adds native atomic
 * {@code ALTER TABLE ... CONVERT PARTITION ... TO TABLE} support for partition
 * maintenance.
 */
public class Mariadb10_70 extends Mariadb10_50 {

	private static final long serialVersionUID = 1L;

	protected Mariadb10_70(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new MariadbPartitionDdlFactory(true);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new MariadbPartitionInspector(true);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new MariadbPartitionApplySupport(true);
	}
}
