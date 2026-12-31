package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** MySQL 8.0.16 enforces CHECK constraints and supports ALTER CHECK. */
public class MySql8016 extends MySql8013 {
	private static final long serialVersionUID = 1L;

	protected MySql8016(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
