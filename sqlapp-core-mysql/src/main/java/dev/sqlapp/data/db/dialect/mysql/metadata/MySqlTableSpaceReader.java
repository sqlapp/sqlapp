package dev.sqlapp.data.db.dialect.mysql.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TableSpaceFileReader;
import dev.sqlapp.data.db.metadata.TableSpaceReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.TableSpaceFile;

/** Reads general InnoDB spaces and their files with one set-based query (5.7.6+). */
public class MySqlTableSpaceReader extends TableSpaceReader {

	public MySqlTableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	protected String spacesCatalog() { return "INNODB_SYS_TABLESPACES"; }
	protected String filesCatalog() { return "INNODB_SYS_DATAFILES"; }
	protected String encryptionColumn() { return "'N'"; }
	protected String autoextendColumn() { return "0"; }

	@Override
	protected String nativeCaseString(Connection connection, String value) { return value; }

	@Override
	protected List<TableSpace> doGetAll(Connection connection, ParametersContext context,
			ProductVersionInfo version) {
		final String name = getObjectName(context);
		final String sql = "SELECT s.SPACE, s.NAME, s.PAGE_SIZE, s.ZIP_PAGE_SIZE, d.PATH, "
				+ encryptionColumn() + " AS ENCRYPTION, " + autoextendColumn() + " AS AUTOEXTEND_SIZE"
				+ " FROM information_schema." + spacesCatalog() + " s LEFT JOIN information_schema."
				+ filesCatalog() + " d ON d.SPACE=s.SPACE"
				+ " WHERE s.SPACE_TYPE='General' AND s.SPACE<>0 AND BINARY s.NAME<>BINARY 'mysql'"
				+ (name == null ? "" : " AND BINARY s.NAME=BINARY ?") + " ORDER BY s.NAME, d.PATH";
		final List<TableSpace> result = new ArrayList<>();
		final var names = new HashSet<String>();
		try (var statement = connection.prepareStatement(sql)) {
			if (name != null) statement.setString(1, name);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					final String path = rows.getString("PATH");
					if (path == null || path.isBlank()) throw new SQLException("Missing datafile for general tablespace " + rows.getString("NAME"));
					final TableSpace space = new TableSpace(rows.getString("NAME"));
					space.getSpecifics().put("ENGINE", "InnoDB");
					final long page = rows.getLong("PAGE_SIZE");
					final long zip = rows.getLong("ZIP_PAGE_SIZE");
					space.getSpecifics().put("PAGE_SIZE", Long.toString(page));
					space.getSpecifics().put("FILE_BLOCK_SIZE", Long.toString(zip > 0 ? zip : page));
					space.getSpecifics().put("ENCRYPTION", rows.getString("ENCRYPTION"));
					space.getSpecifics().put("AUTOEXTEND_SIZE", rows.getString("AUTOEXTEND_SIZE"));
					space.getTableSpaceFiles().add(new TableSpaceFile(path, path));
					space.setDialect(getDialect());
					if (!names.add(space.getName())) {
						throw new SQLException("Multiple datafiles for general tablespace " + space.getName() + " are unsupported");
					}
					result.add(space);
				}
			}
		} catch (SQLException exception) {
			throw new IllegalStateException("Cannot read MySQL general tablespaces/datafiles; information_schema InnoDB catalogs require PROCESS", exception);
		}
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection connection, TableSpace space) {
		// Files are already loaded by the join; do not mutate the filter or run N+1 queries.
		space.setDialect(getDialect());
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() { return null; }
}
