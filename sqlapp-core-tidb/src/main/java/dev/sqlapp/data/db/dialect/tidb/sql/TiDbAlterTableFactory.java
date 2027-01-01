/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.mysql.sql.MySqlAlterTableFactory;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/** TiDB physical ALTERs and separate statements for replacing named objects. */
public class TiDbAlterTableFactory extends MySqlAlterTableFactory {
	private static final List<String> TTL = List.of(TiDB.TTL_COLUMN, TiDB.TTL_INTERVAL, TiDB.TTL_UNIT,
			TiDB.TTL_ENABLE, TiDB.TTL_JOB_INTERVAL);
	private static final List<String> TIFLASH = List.of(TiDB.TIFLASH_REPLICAS, TiDB.TIFLASH_LABELS);

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Table original = difference.getOriginal(Table.class);
		Table target = difference.getTarget(Table.class).clone();
		var physical = physicalChanges(original, target);
		Table intermediate = original.clone();
		// TiDB rejects DROP and ADD of the same index/constraint in one ALTER.
		for (var index : original.getIndexes()) {
			var requested = target.getIndexes().get(index.getName());
			if (requested != null && index.diff(requested, difference.getUsedEqualsHandler()).getState().isChanged())
				intermediate.getIndexes().remove(index.getName());
		}
		for (var constraint : original.getConstraints()) {
			Constraint requested = target.getConstraints().get(constraint.getName());
			if (requested == null || requested.getClass() != constraint.getClass()) continue;
			resolveConstraintLifecycle(constraint, requested, requested);
			if (constraint.diff(requested, difference.getUsedEqualsHandler()).getState().isChanged()
					&& !isConstraintLifecycleChangeOnly(constraint, requested)) {
				if (constraint instanceof UniqueConstraint unique && unique.isPrimaryKey()
						&& !"NONCLUSTERED".equalsIgnoreCase(constraint.getSpecifics().get(TiDB.CLUSTERED)))
					throw new UnsupportedOperationException("TiDB cannot replace a clustered or unknown-clustering primary key; use an explicit reviewed table rebuild");
				intermediate.getConstraints().remove(constraint.getName());
			}
		}
		var result = new ArrayList<SqlOperation>();
		var drops = original.diff(intermediate, difference.getUsedEqualsHandler());
		if (drops.getState().isChanged()) result.addAll(super.createDiffSql(drops));
		result.addAll(super.createDiffSql(intermediate.diff(target, difference.getUsedEqualsHandler())));
		result.addAll(physical);
		return result;
	}

	private List<SqlOperation> physicalChanges(Table original, Table target) {
		var result = new ArrayList<SqlOperation>();
		if (changed(original, target, List.of(TiDB.PRE_SPLIT_REGIONS)))
			throw new UnsupportedOperationException("TiDB PRE_SPLIT_REGIONS is a CREATE-only option; use explicit region maintenance");
		for (var group : List.of(List.of(TiDB.SHARD_ROW_ID_BITS), List.of(TiDB.AUTO_ID_CACHE),
				List.of(TiDB.PLACEMENT_POLICY), TTL, TIFLASH)) {
			if (!changed(original, target, group)) continue;
			for (String key : group) {
				if (original.getSpecifics().get(key) != null && target.getSpecifics().get(key) == null)
					throw new UnsupportedOperationException("Removing TiDB option " + key
							+ " requires explicit reviewed DDL; specify an explicit target value instead");
			}
			Table options = target.clone();
			options.getSpecifics().clear();
			for (String key : group) {
				String value = target.getSpecifics().get(key);
				if (value != null) options.getSpecifics().put(key, value);
			}
			if (group == TIFLASH) {
				result.addAll(TiDbTableOptions.tiFlash(getDialect(), options));
			} else {
				var builder = createSqlBuilder();
				builder.alter().table().name(target, getOptions().isDecorateSchemaName());
				TiDbTableOptions.append(getDialect(), options, builder);
				result.add(createOperation(builder.toString(), SqlType.ALTER, original, target));
			}
		}
		return result;
	}

	private static boolean changed(Table original, Table target, List<String> keys) {
		return keys.stream().anyMatch(key -> !Objects.equals(original.getSpecifics().get(key), target.getSpecifics().get(key)));
	}

}
