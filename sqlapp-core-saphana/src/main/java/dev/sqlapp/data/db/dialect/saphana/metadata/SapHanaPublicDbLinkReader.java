/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PublicDbLinkReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.PublicDbLink;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Remote sources. Passwords of technical users are never in the catalog. */
public class SapHanaPublicDbLinkReader extends PublicDbLinkReader {

	protected SapHanaPublicDbLinkReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<PublicDbLink> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final SqlNode node = getSqlNodeCache().getString("remoteSources.sql");
		final List<PublicDbLink> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				result.add(createPublicDbLink(rs));
			}
		});
		return result;
	}

	protected PublicDbLink createPublicDbLink(final ExResultSet rs) throws SQLException {
		final PublicDbLink source = new PublicDbLink(getString(rs, "REMOTE_SOURCE_NAME"));
		source.setDriverClassName(getString(rs, "ADAPTER_NAME"));
		source.setDataSource(getString(rs, "CONNECTION_INFO"));
		final String location = getString(rs, "LOCATION");
		if (!"indexserver".equalsIgnoreCase(location))
			setSpecifics("LOCATION", location, source);
		setSpecifics(rs, "AGENT_NAME", source);
		setSpecifics(rs, "AGENT_GROUP_NAME", source);
		setSpecifics(rs, "CREDENTIAL_TYPE", source);
		return source;
	}
}
