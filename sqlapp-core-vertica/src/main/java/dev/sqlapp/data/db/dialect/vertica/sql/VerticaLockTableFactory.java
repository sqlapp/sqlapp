/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import dev.sqlapp.data.db.dialect.vertica.util.VerticaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractLockTableFactory;

/** {@code LOCK TABLE}, held until the transaction ends. */
public class VerticaLockTableFactory extends AbstractLockTableFactory<VerticaSqlBuilder> {
}
