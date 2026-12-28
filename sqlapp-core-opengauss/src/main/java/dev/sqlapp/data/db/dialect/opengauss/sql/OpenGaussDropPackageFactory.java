/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropPackageFactory;

/** {@code DROP PACKAGE}, which also drops the body. */
public class OpenGaussDropPackageFactory extends AbstractDropPackageFactory<PostgresSqlBuilder> {
}
