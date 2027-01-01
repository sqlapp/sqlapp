package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** General tablespace encryption (8.0.13). */
public class MySql8013 extends MySql803 {
	private static final long serialVersionUID = 1L;

	protected MySql8013(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
