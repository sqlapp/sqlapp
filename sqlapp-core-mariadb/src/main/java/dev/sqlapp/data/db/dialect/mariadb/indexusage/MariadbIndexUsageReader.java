/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.indexusage;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.mysql.indexusage.MySqlIndexUsageReader;

/**
 * Index definitions and statistics of MariaDB 10.5 and later. The performance
 * schema is off by default; without it only definitions are compared.
 */
public class MariadbIndexUsageReader extends MySqlIndexUsageReader {

	/** Not counted by 10.5, 11.4 and 11.8. */
	@Override
	protected boolean countsLookupsWithoutRow(final int majorVersion) {
		return false;
	}

	/**
	 * {@code information_schema} shows {@code WITHOUT OVERLAPS} only from 11.4. The
	 * definition of the table shows it in every version. It is read for each table
	 * with equal unique indexes, which is rare.
	 */
	@Override
	protected Set<UniqueIndex> withoutOverlaps(final Statement statement, final List<UniqueIndex> candidates)
			throws SQLException {
		final Set<UniqueIndex> found = new HashSet<>();
		for (final List<UniqueIndex> table : candidates.stream()
				.collect(Collectors.groupingBy(index -> List.of(index.schema(), index.table()))).values()) {
			try (ResultSet rs = statement.executeQuery("SHOW CREATE TABLE " + quote(table.getFirst().schema()) + "."
					+ quote(table.getFirst().table()))) {
				rs.next();
				final String definition = rs.getString(2);
				table.stream().filter(index -> isWithoutOverlaps(definition, index.name())).forEach(found::add);
			}
		}
		return found;
	}

	private static String quote(final String name) {
		return "`" + name.replace("`", "``") + "`";
	}

	/** The server writes one index on each line, and the name in the quotes of its SQL mode. */
	static boolean isWithoutOverlaps(final String definition, final String index) {
		return definition.lines().map(String::strip).filter(line -> line.contains(" WITHOUT OVERLAPS)"))
				.anyMatch(line -> "PRIMARY".equals(index) ? line.startsWith("PRIMARY KEY ")
						: line.startsWith("UNIQUE KEY " + quote(index) + " (")
								|| line.startsWith("UNIQUE KEY \"" + index.replace("\"", "\"\"") + "\" ("));
	}
}
