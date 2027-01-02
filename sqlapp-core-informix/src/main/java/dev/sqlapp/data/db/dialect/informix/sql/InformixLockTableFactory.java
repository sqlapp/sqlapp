/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import dev.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractLockTableFactory;

/** {@code LOCK TABLE}, which Informix accepts only inside a transaction of a logged database. */
public class InformixLockTableFactory extends AbstractLockTableFactory<InformixSqlBuilder> {
}
