package dev.sqlapp.data.db.dialect.mysql.sql;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.mysql.MySql8013;
import dev.sqlapp.data.db.dialect.mysql.MySql8023;
import dev.sqlapp.data.db.dialect.mysql.MySql800;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.TableSpace;

/** General InnoDB tablespaces only; the explicit datafile is never inferred. */
public class MySqlCreateTableSpaceFactory extends SimpleSqlFactory<TableSpace, MySqlSqlBuilder> {
	private static final Set<String> OPTIONS = Set.of("ENGINE", "PAGE_SIZE", "FILE_BLOCK_SIZE", "ENCRYPTION", "AUTOEXTEND_SIZE");
	protected boolean isCreate() { return true; }

	@Override
	public List<SqlOperation> createSql(TableSpace space) {
		final String name = space.getName();
		validateText(name, "tablespace name");
		if (name.length() > 64 || name.codePoints().anyMatch(point -> point > 0xffff)
				|| name.endsWith(" ") || name.contains("/") || name.contains("\\")) {
			throw new IllegalArgumentException("MySQL tablespace names require at most 64 BMP characters, without slashes or trailing spaces");
		}
		if ("mysql".equalsIgnoreCase(name) || name.toLowerCase(java.util.Locale.ROOT).startsWith("innodb_")) {
			throw new IllegalArgumentException("Reserved MySQL tablespaces cannot be created or dropped by this factory");
		}
		final String engine = space.getSpecifics().get("ENGINE");
		if (engine != null && !"InnoDB".equalsIgnoreCase(engine)) {
			throw new IllegalArgumentException("MySQL tablespaces support ENGINE=InnoDB only");
		}
		final var builder = createSqlBuilder()._add(isCreate() ? "CREATE TABLESPACE `" : "DROP TABLESPACE `")
				._add(name.replace("`", "``"))._add("`");
		if (isCreate()) {
			if (space.getOwnerName() != null || space.getLocation() != null || space.isDefault()
					|| Boolean.TRUE.equals(space.getReadOnly()) || space.getRemarks() != null
					|| !OPTIONS.containsAll(space.getSpecifics().keySet())) {
				throw new IllegalArgumentException("Unsupported MySQL tablespace attributes; use only ENGINE, PAGE_SIZE, FILE_BLOCK_SIZE, ENCRYPTION and AUTOEXTEND_SIZE specifics");
			}
			if (space.getTableSpaceFiles().size() != 1) {
				throw new IllegalArgumentException("MySQL general tablespaces require exactly one explicit datafile");
			}
			final var file = space.getTableSpaceFiles().get(0);
			// Schema XML omits filePath when it is identical to the explicit file name.
			final String path = file.getFilePath() == null ? file.getName() : file.getFilePath();
			validateText(path, "datafile path");
			if (path.indexOf('\\') >= 0 || !path.endsWith(".ibd")) {
				throw new IllegalArgumentException("MySQL datafile paths must end in .ibd and use forward slashes (also on Windows)");
			}
			if (!file.isAutoExtensible() || !file.getSpecifics().isEmpty() || file.getRemarks() != null) {
				throw new IllegalArgumentException("MySQL general datafiles autoextend; disabling growth and file-specific options are unsupported");
			}
			builder._add(" ADD DATAFILE '")._add(path.replace("'", "''"))._add("'");
			final Long page = number(space, "PAGE_SIZE");
			final Long block = number(space, "FILE_BLOCK_SIZE");
			if (page != null && (page < 4096 || page > 65536 || (page & (page - 1)) != 0)) {
				throw new IllegalArgumentException("PAGE_SIZE must be 4096, 8192, 16384, 32768 or 65536; the target server must use the same innodb_page_size");
			}
			if (block != null) {
				if (block < 1024 || block > 65536 || (block & (block - 1)) != 0 || (page != null && block > page)) {
					throw new IllegalArgumentException("FILE_BLOCK_SIZE must be a power of two between 1024 and the InnoDB page size");
				}
				builder._add(" FILE_BLOCK_SIZE=")._add(block.toString());
			}
			final String encryption = space.getSpecifics().get("ENCRYPTION");
			if (encryption != null) {
				if (!Set.of("Y", "N").contains(encryption)) throw new IllegalArgumentException("ENCRYPTION must be Y or N");
				if (getDialect() instanceof MySql8013) builder._add(" ENCRYPTION='")._add(encryption)._add("'");
				else if (!"N".equals(encryption)) throw new IllegalArgumentException("General tablespace encryption requires MySQL 8.0.13+");
			}
			final Long growth = number(space, "AUTOEXTEND_SIZE");
			if (growth != null) {
				if (growth < 0 || growth % (4 * 1024 * 1024) != 0) throw new IllegalArgumentException("AUTOEXTEND_SIZE must be zero or a positive multiple of 4 MiB");
				if (getDialect() instanceof MySql8023) builder._add(" AUTOEXTEND_SIZE=")._add(growth.toString());
				else if (growth != 0) throw new IllegalArgumentException("AUTOEXTEND_SIZE requires MySQL 8.0.23+");
			}
		}
		// The 8.x dictionary identifies the engine; newer servers removed ENGINE from DROP.
		if (isCreate() || !(getDialect() instanceof MySql800)) builder._add(" ENGINE=InnoDB");
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, space);
		return operations;
	}

	private static Long number(TableSpace space, String key) {
		final String value = space.getSpecifics().get(key);
		if (value == null) return null;
		try { return Long.valueOf(value); }
		catch (NumberFormatException exception) { throw new IllegalArgumentException(key + " requires an integer number of bytes", exception); }
	}

	private static void validateText(String value, String label) {
		if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
				|| value.codePoints().anyMatch(Character::isISOControl)) {
			throw new IllegalArgumentException("MySQL " + label + " requires nonblank UTF-8 text without control characters");
		}
	}
}
