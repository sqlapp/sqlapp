package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import dev.sqlapp.data.db.dialect.postgres.Postgres92;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;

/** Changes named domain CHECKs while preserving omitted lifecycle axes. */
public class PostgresAlterDomainFactory extends SimpleSqlFactory<Domain, PostgresSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(Domain domain) {
		throw new IllegalArgumentException("ALTER DOMAIN requires an original/target difference");
	}

	@Override
	public List<SqlOperation> createDiffSql(DbObjectDifference difference) {
		Domain original = difference.getOriginal(Domain.class), target = difference.getTarget(Domain.class);
		if (original == null || target == null) throw new IllegalArgumentException("ALTER DOMAIN requires both versions");
		Domain before = original.clone(), after = target.clone();
		before.getChecks().clear(); after.getChecks().clear();
		if (!before.equals(after))
			throw new UnsupportedOperationException("Change domain CHECKs separately from the domain definition: " + target.getName());
		List<SqlOperation> result = new ArrayList<>();
		var names = new LinkedHashSet<String>();
		original.getChecks().forEach(c -> names.add(c.getName()));
		target.getChecks().forEach(c -> names.add(c.getName()));
		for (String name : names) {
			DomainCheckConstraint old = original.getChecks().get(name), requested = target.getChecks().get(name);
			DomainCheckConstraint resolved = requested == null ? null : requested.clone();
			if (resolved != null) {
				if (old != null) {
					if (resolved.getEnforced() == null) resolved.setEnforced(old.getEnforced());
					if (resolved.getValidated() == null) resolved.setValidated(old.getValidated());
				}
				if (Boolean.FALSE.equals(resolved.getEnforced()) || resolved.getDeferrability() != null
						&& resolved.getDeferrability() != Deferrability.NotDeferrable)
					throw new IllegalArgumentException("PostgreSQL domain checks must be enforced and not deferrable");
				if (Boolean.FALSE.equals(resolved.getValidated()) && !(getDialect() instanceof Postgres92))
					throw new UnsupportedOperationException("Unvalidated domain checks require PostgreSQL 9.2 or later");
			}
			if (Objects.equals(old, resolved)) continue;
			if (old != null && resolved != null) {
				DomainCheckConstraint normalized = resolved.clone();
				normalized.setEnforced(old.getEnforced()).setValidated(old.getValidated());
				if (old.equals(normalized) && !Boolean.FALSE.equals(resolved.getValidated())) {
					if (Boolean.TRUE.equals(requested.getValidated()) && !Boolean.TRUE.equals(old.getValidated())) {
						if (!(getDialect() instanceof Postgres92)) throw new UnsupportedOperationException("Domain validation requires PostgreSQL 9.2 or later");
						var b = alter(target).space()._add("VALIDATE CONSTRAINT ").name(name);
						result.add(createOperation(b.toString(), SqlType.VALIDATE_CONSTRAINT, original, target));
					}
					continue;
				}
			}
			if (old != null) result.add(createOperation(alter(target).space()._add("DROP CONSTRAINT ").name(name).toString(), SqlType.ALTER, original, target));
			if (resolved != null) {
				if (resolved.getExpression() == null || resolved.getExpression().isBlank()) throw new IllegalArgumentException("Domain CHECK requires an expression: " + name);
				var b = alter(target).space()._add("ADD CONSTRAINT ").name(name).space()._add("CHECK (")._add(resolved.getExpression())._add(")");
				if (Boolean.FALSE.equals(resolved.getValidated())) b.space()._add("NOT VALID");
				result.add(createOperation(b.toString(), SqlType.ALTER, original, target));
			}
		}
		return result;
	}

	private PostgresSqlBuilder alter(Domain domain) {
		return createSqlBuilder().alter().space()._add("DOMAIN").space().name(domain, getOptions().isDecorateSchemaName());
	}
}
