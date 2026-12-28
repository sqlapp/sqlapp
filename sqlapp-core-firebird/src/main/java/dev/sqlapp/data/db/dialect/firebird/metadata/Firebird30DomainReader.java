/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import static dev.sqlapp.util.CommonUtils.trim;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.jdbc.ExResultSet;

/** Firebird 3.0 introduced domain ownership in RDB$FIELDS. */
public class Firebird30DomainReader extends FirebirdDomainReader {
	protected Firebird30DomainReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Domain createDomain(ExResultSet rs) throws SQLException {
		Domain domain = super.createDomain(rs);
		String owner = trim(getString(rs, "RDB$OWNER_NAME"));
		if (owner != null) {
			domain.getSpecifics().put("firebird.owner", owner);
		}
		return domain;
	}
}
