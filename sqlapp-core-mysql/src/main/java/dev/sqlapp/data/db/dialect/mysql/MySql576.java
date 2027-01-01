package dev.sqlapp.data.db.dialect.mysql;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** General InnoDB tablespaces (5.7.6). */
public class MySql576 extends MySql570 {
	private static final long serialVersionUID = 1L;

	protected MySql576(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
