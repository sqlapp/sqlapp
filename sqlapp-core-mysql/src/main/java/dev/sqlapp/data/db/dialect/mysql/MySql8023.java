package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** Tablespace AUTOEXTEND_SIZE (8.0.23). */
public class MySql8023 extends MySql8019 {
	private static final long serialVersionUID = 1L;

	protected MySql8023(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
