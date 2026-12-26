/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-vertica.
 */
package dev.sqlapp.data.db.dialect.vertica;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.partition.VerticaPartitionApplySupport;
import dev.sqlapp.data.db.dialect.vertica.partition.VerticaPartitionDdlFactory;
import dev.sqlapp.data.db.dialect.vertica.partition.VerticaPartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;

/**
 * Vertica 25.1+. Adds verified retention-based partition maintenance support.
 */
public class Vertica25_1 extends Vertica12_0_4 {

	private static final long serialVersionUID = 1L;

	protected Vertica25_1(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public PartitionInspector createPartitionInspector() {
		return new VerticaPartitionInspector();
	}

	@Override
	public PartitionDdlFactory createPartitionDdlFactory() {
		return new VerticaPartitionDdlFactory(this);
	}

	@Override
	public PartitionApplySupport createPartitionApplySupport() {
		return new VerticaPartitionApplySupport();
	}
}
