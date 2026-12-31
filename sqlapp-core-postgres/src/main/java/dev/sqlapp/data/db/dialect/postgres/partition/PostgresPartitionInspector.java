package dev.sqlapp.data.db.dialect.postgres.partition;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.PartitionParent;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Finds PostgreSQL partitions: tables whose partition parent is the given
 * table. The bound is read from the bound expression kept by the table reader,
 * or from the low and high values.
 */
public class PostgresPartitionInspector implements PartitionInspector {

	private final Dialect dialect;

	public PostgresPartitionInspector() {
		this(DialectHolder.postgreSQL110);
	}

	public PostgresPartitionInspector(Dialect dialect) {
		this.dialect = dialect == null ? DialectHolder.postgreSQL110 : dialect;
	}

	private boolean isAtLeast(Dialect version) {
		return dialect.compareTo(version) >= 0;
	}

	@Override
	public List<PartitionPlanIssue> validateSubpartitionedExpiry(Table parent, PartitionPolicy policy,
			Collection<Table> tables) {
		PartitionExpiry expiry = policy.expiry();
		if (expiry == null) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (expiry.action() != PartitionExpiry.Action.DETACH) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"PostgreSQL subpartitioned expiry supports DETACH only, not " + expiry.action()));
		}
		if (expiry.archive() != null) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Archiving detached subpartitioned tables is not supported on PostgreSQL because "
							+ "ALTER TABLE ... SET SCHEMA does not move child subpartitions; "
							+ "remove expiry.archive from the policy " + policy.id()));
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (!isAtLeast(DialectHolder.postgreSQL110)) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"PostgreSQL empty-table partition initialization requires PostgreSQL 11 or later"));
			return issues;
		}
		Set<String> requiredKeyCols = new LinkedHashSet<>();
		requiredKeyCols.add(policy.partitionBy());
		if (policy.subpartitionBy() != null) {
			requiredKeyCols.add(policy.subpartitionBy().column());
		}
		for (Constraint constraint : table.getConstraints()) {
			if (constraint instanceof UniqueConstraint uc) {
				checkUniqueIncludesKeys(uc.isPrimaryKey() ? "PRIMARY KEY" : "UNIQUE constraint " + uc.getName(),
						uc.getColumns(), requiredKeyCols, table.getName(), issues);
			}
		}
		for (Index index : table.getIndexes()) {
			if (index.isUnique()) {
				checkUniqueIncludesKeys("UNIQUE index " + index.getName(), index.getColumns(), requiredKeyCols,
						table.getName(), issues);
			}
		}
		if (tables != null) {
			for (Table other : tables) {
				if (other == table) {
					continue;
				}
				for (Constraint constraint : other.getConstraints()) {
					if (constraint instanceof ForeignKeyConstraint fk && !fk.isVirtual() && references(fk, table)) {
						String reason = !isAtLeast(DialectHolder.postgreSQL120)
								? "Incoming foreign key " + fk.getName() + " on " + other.getName()
										+ " referencing a partitioned table requires PostgreSQL 12 or later"
								: "Incoming foreign key " + fk.getName() + " on " + other.getName() + " references "
										+ table.getName() + " and cannot be re-bound safely across recreate/swap";
						issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
								PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null, reason));
					}
				}
			}
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateExistingPartitioning(Table parent, PartitionPolicy policy,
			PartitionKey resolvedKey, Collection<Table> tables) {
		List<Table> children = directChildren(parent, tables);
		SubpartitionPolicy expected = policy.subpartitionBy();
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (expected == null) {
			for (Table child : children) {
				if (child.getPartitioning() != null) {
					issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
							PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, child.getName(), null,
							"Table " + parent.getName() + " has subpartitioned period " + child.getName()
									+ "; specify subpartitionBy in the policy to manage HASH subpartitions"));
					break;
				}
			}
			return issues;
		}
		String expectedColumn;
		try {
			expectedColumn = expected.resolveColumn(parent).getName();
		} catch (IllegalArgumentException e) {
			return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.KEY_MISMATCH, null, null, e.getMessage()));
		}
		for (Table child : children) {
			Partitioning sub = child.getPartitioning();
			if (sub == null || sub.getPartitioningType() != PartitioningType.Hash) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.KEY_MISMATCH, child.getName(), null,
						"Policy subpartitionBy expects HASH on period " + child.getName() + ", but found "
								+ (sub == null ? "no subpartitioning" : sub.getPartitioningType())));
				continue;
			}
			String actualCol = null;
			if (sub.getPartitioningColumns().size() == 1) {
				ReferenceColumn rc = sub.getPartitioningColumns().get(0);
				if (!rc.isExpression()) {
					actualCol = rc.getName();
				}
			}
			if (!expectedColumn.equals(actualCol)) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.KEY_MISMATCH, child.getName(), null,
						"Policy subpartitionBy.column expects " + expected.column() + " on " + child.getName()
								+ ", but found " + actualCol));
			}
			List<Table> leaves = directChildren(child, tables);
			int leafCount = leaves.size();
			if (leafCount != expected.count()) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.KEY_MISMATCH, child.getName(), null,
						"Policy subpartitionBy.count expects " + expected.count() + " hash leaves on "
								+ child.getName() + ", but found " + leafCount));
			}
			Set<Integer> remainders = new java.util.HashSet<>();
			for (Table leaf : leaves) {
				PartitionBound bound = PostgresPartitionBoundParser.parse(expression(leaf, leaf.getPartitionParent()));
				if (leaf.getPartitioning() != null || bound == null || bound.type() != PartitionBound.Type.HASH
						|| !Integer.valueOf(expected.count()).equals(bound.modulus()) || bound.remainder() == null
						|| bound.remainder() < 0 || bound.remainder() >= expected.count()
						|| !remainders.add(bound.remainder())) {
					issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
							PartitionPlanIssue.Code.KEY_MISMATCH, leaf.getName(), null,
							"Hash leaf " + leaf.getName() + " must have a distinct remainder in [0, "
									+ expected.count() + ") with MODULUS " + expected.count()
									+ " and no further subpartitioning"));
				}
			}
		}
		return issues;
	}

	private static List<Table> directChildren(Table parent, Collection<Table> tables) {
		List<Table> result = new ArrayList<>();
		if (tables == null) {
			return result;
		}
		for (Table table : tables) {
			PartitionParent pp = table.getPartitionParent();
			if (pp == null || !Objects.equals(pp.getTableName(), parent.getName())) {
				continue;
			}
			String parentSchema = pp.getSchemaName() != null ? pp.getSchemaName() : table.getSchemaName();
			if (Objects.equals(parentSchema, parent.getSchemaName())) {
				result.add(table);
			}
		}
		return result;
	}

	private static void checkUniqueIncludesKeys(String label, Iterable<ReferenceColumn> columns,
			Set<String> requiredKeyCols, String tableName, List<PartitionPlanIssue> issues) {
		Set<String> present = new LinkedHashSet<>();
		List<String> presentNames = new ArrayList<>();
		for (ReferenceColumn rc : columns) {
			if (rc.getName() != null) {
				present.add(rc.getName().toLowerCase(Locale.ROOT));
				presentNames.add(rc.getName());
			}
		}
		List<String> missing = new ArrayList<>();
		for (String req : requiredKeyCols) {
			if (!present.contains(req.toLowerCase(Locale.ROOT))) {
				missing.add(req);
			}
		}
		if (!missing.isEmpty()) {
			List<String> suggested = new ArrayList<>(presentNames);
			suggested.addAll(missing);
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
					label + " on " + tableName + " must include partition key column(s) " + missing
							+ "; suggested key: (" + String.join(", ", suggested) + ")"));
		}
	}

	private static boolean references(ForeignKeyConstraint fk, Table target) {
		if (fk.getRelatedTableName() == null || !fk.getRelatedTableName().equalsIgnoreCase(target.getName())) {
			return false;
		}
		String fkSchema = fk.getRelatedTableSchemaName();
		return fkSchema == null || target.getSchemaName() == null
				|| fkSchema.equalsIgnoreCase(target.getSchemaName());
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		List<ExistingPartition> result = new ArrayList<>();
		for (Table table : tables) {
			PartitionParent partitionParent = table.getPartitionParent();
			if (partitionParent == null || !Objects.equals(partitionParent.getTableName(), parent.getName())) {
				continue;
			}
			String parentSchema = partitionParent.getSchemaName() != null ? partitionParent.getSchemaName()
					: table.getSchemaName();
			if (!Objects.equals(parentSchema, parent.getSchemaName())) {
				continue;
			}
			result.add(new ExistingPartition(table.getSchemaName(), table.getName(),
					PostgresPartitionBoundParser.parse(expression(table, partitionParent)), kind(table),
					"true".equals(table.getSpecifics().get(PostgresTableReader.DETACH_PENDING_SPECIFIC))));
		}
		return result;
	}

	private static ExistingPartition.Kind kind(Table table) {
		if ("true".equals(table.getSpecifics().get(PostgresTableReader.FOREIGN_TABLE_SPECIFIC))) {
			return ExistingPartition.Kind.FOREIGN_TABLE;
		}
		if (table.getPartitioning() != null) {
			return ExistingPartition.Kind.PARTITIONED_TABLE;
		}
		return ExistingPartition.Kind.TABLE;
	}

	/**
	 * Server encodings and their Java names. An encoding not listed, such as
	 * {@code SQL_ASCII}, which stores bytes as given, leaves the encoding unknown,
	 * so name lengths in bytes are not checked.
	 */
	private static final Map<String, String> ENCODINGS = Map.ofEntries(Map.entry("UTF8", "UTF-8"),
			Map.entry("EUC_JP", "EUC-JP"), Map.entry("EUC_KR", "EUC-KR"), Map.entry("EUC_CN", "GB2312"),
			Map.entry("LATIN1", "ISO-8859-1"), Map.entry("LATIN2", "ISO-8859-2"), Map.entry("LATIN3", "ISO-8859-3"),
			Map.entry("LATIN4", "ISO-8859-4"), Map.entry("LATIN5", "ISO-8859-9"), Map.entry("LATIN7", "ISO-8859-13"),
			Map.entry("LATIN9", "ISO-8859-15"), Map.entry("ISO_8859_5", "ISO-8859-5"),
			Map.entry("ISO_8859_6", "ISO-8859-6"), Map.entry("ISO_8859_7", "ISO-8859-7"),
			Map.entry("ISO_8859_8", "ISO-8859-8"), Map.entry("KOI8R", "KOI8-R"), Map.entry("KOI8U", "KOI8-U"),
			Map.entry("WIN1250", "windows-1250"), Map.entry("WIN1251", "windows-1251"),
			Map.entry("WIN1252", "windows-1252"), Map.entry("WIN1253", "windows-1253"),
			Map.entry("WIN1254", "windows-1254"), Map.entry("WIN1255", "windows-1255"),
			Map.entry("WIN1256", "windows-1256"), Map.entry("WIN1257", "windows-1257"),
			Map.entry("WIN1258", "windows-1258"), Map.entry("WIN866", "IBM866"), Map.entry("WIN874", "x-windows-874"));

	/**
	 * Reads the product, the version, and the identifier limit:
	 * {@code max_identifier_length} bytes (NAMEDATALEN - 1) in the server encoding.
	 */
	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		String productName = metaData.getDatabaseProductName();
		String productVersion = metaData.getDatabaseProductVersion();
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT current_setting('max_identifier_length'), current_setting('server_encoding')")) {
			if (!rs.next()) {
				return new PartitionEnvironment(productName, productVersion, null);
			}
			int maxBytes = Integer.parseInt(rs.getString(1).trim());
			return new PartitionEnvironment(productName, productVersion,
					new IdentifierLimit(null, maxBytes, charset(rs.getString(2))));
		}
	}

	/**
	 * @param serverEncoding PostgreSQL server encoding
	 * @return the Java charset, or {@code null} when it is not known
	 */
	static Charset charset(String serverEncoding) {
		String name = serverEncoding == null ? null : ENCODINGS.get(serverEncoding.toUpperCase(java.util.Locale.ROOT));
		if (name == null || !Charset.isSupported(name)) {
			return null;
		}
		return Charset.forName(name);
	}

	private static String expression(Table table, PartitionParent partitionParent) {
		String expression = table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		if (expression != null) {
			return expression;
		}
		if (partitionParent.getLowValue() != null) {
			return "FOR VALUES FROM (" + partitionParent.getLowValue() + ") TO (" + partitionParent.getHighValue()
					+ ")";
		}
		if (partitionParent.getHighValue() != null) {
			return "FOR VALUES IN (" + partitionParent.getHighValue() + ")";
		}
		return PartitionBound.Type.UNKNOWN.name();
	}
}
