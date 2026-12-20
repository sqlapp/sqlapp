/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-db2.
 */
package com.sqlapp.data.db.dialect.db2;

import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.dialect.db2.partition.Db2PartitionApplySupport;
import com.sqlapp.data.db.dialect.db2.partition.Db2PartitionDdlFactory;
import com.sqlapp.data.db.dialect.db2.partition.Db2PartitionInspector;
import com.sqlapp.data.db.partition.PartitionApplySupport;
import com.sqlapp.data.db.partition.PartitionDdlFactory;
import com.sqlapp.data.db.partition.PartitionInspector;

/**
 * Db2 LUW 11.5 dialect.
 */
public class Db2_1150 extends Db2_1110 {

	private static final long serialVersionUID = 1L;

	public Db2_1150(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new Db2PartitionInspector();
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new Db2PartitionDdlFactory(this);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new Db2PartitionApplySupport();
	}
}
