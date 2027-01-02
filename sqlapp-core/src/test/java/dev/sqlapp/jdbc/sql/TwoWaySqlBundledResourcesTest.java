/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.jdbc.sql.node.IfNode;
import dev.sqlapp.jdbc.sql.node.Node;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.eval.mvel.CachedMvelEvaluator;

/**
 * Phase 1 baseline test that parses and evaluates every bundled SQL resource
 * across {@code sqlapp-core} and {@code sqlapp-core-*} modules using fixed
 * deterministic contexts, and explicitly tracks resources that require fixtures.
 */
class TwoWaySqlBundledResourcesTest {

	/** Intentionally empty placeholder resources (0 bytes). */
	static final Set<String> EMPTY_PLACEHOLDER_RESOURCES = Set.of(
			"sqlapp-core-informix/src/main/resources/dev/sqlapp/data/db/dialect/informix/metadata/dummy.sql",
			"sqlapp-core-mdb/src/main/resources/dev/sqlapp/data/db/dialect/mdb/metadata/dummy.sql",
			"sqlapp-core-sqlite/src/main/resources/dev/sqlapp/data/db/dialect/sqlite/metadata/dummy.sql");

	/**
	 * Resources that dereference {@code readerOptions.excludeSystemObjects} and
	 * therefore require a {@code readerOptions} fixture.
	 */
	static final Set<String> READER_OPTIONS_FIXTURE_RESOURCES = Set.of(
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/checkConstraints.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/columnPrivileges.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/columns.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/columns30.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/domains.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/foreignKeyConstraints.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/functions.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/functions30.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/indexes.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/indexes50.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/objectPrivileges.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/packageBodies.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/packages.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/procedures.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/procedures30.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/roleMembers.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/roles20.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/roles40.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/routinePrivileges.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/sequences.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/tables.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/tables21.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/tables30.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/triggers.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/uniqueConstraints.sql",
			"sqlapp-core-firebird/src/main/resources/dev/sqlapp/data/db/dialect/firebird/metadata/views.sql");

	/** Resources that require a boolean {@code hasPageSize} fixture. */
	static final Set<String> HAS_PAGE_SIZE_FIXTURE_RESOURCES = Set.of(
			"sqlapp-core-informix/src/main/resources/dev/sqlapp/data/db/dialect/informix/metadata/tableSpaces.sql");

	/**
	 * Resources whose entire query is guarded by {@code dbaOrUser == 'DBA'} or
	 * {@code dbaOrUser == 'USER'} and therefore yield empty SQL without a
	 * {@code dbaOrUser} fixture.
	 */
	static final Set<String> DBA_OR_USER_FIXTURE_RESOURCES = Set.of(
			"sqlapp-core-oracle/src/main/resources/dev/sqlapp/data/db/dialect/oracle/metadata/rolePrivileges.sql",
			"sqlapp-core-oracle/src/main/resources/dev/sqlapp/data/db/dialect/oracle/metadata/userPrivileges.sql");

	/**
	 * Resources with a list that is always required. Their readers do not run them
	 * for an empty list; a test in each module proves it.
	 */
	static final Set<String> REQUIRED_LIST_RESOURCES = Set.of(
			"sqlapp-core-informix/src/main/resources/dev/sqlapp/data/db/dialect/informix/metadata/indexOperatorClasses.sql",
			"sqlapp-core-informix/src/main/resources/dev/sqlapp/data/db/dialect/informix/metadata/indexRoutines.sql",
			"sqlapp-core-informix/src/main/resources/dev/sqlapp/data/db/dialect/informix/metadata/routinePrivilegeParameters.sql",
			"sqlapp-core-oracle/src/main/resources/dev/sqlapp/data/db/dialect/oracle/metadata/materializedViewDefinitions10g.sql",
			"sqlapp-core-phoenix/src/main/resources/dev/sqlapp/data/db/dialect/phoenix/metadata/indexColumns.sql",
			"sqlapp-core-postgres/src/main/resources/dev/sqlapp/data/db/dialect/postgres/metadata/typeById.sql",
			"sqlapp-core-sybase/src/main/resources/dev/sqlapp/data/db/dialect/sybase/metadata/columnDefinitions.sql");

	/** Catalog function calls that take one schema and one table. */
	static final Set<String> SINGLE_NAME_RESOURCES = Set.of("columnComments2000.sql", "tableComments2000.sql",
			"columnComments.sql", "tableComments.sql");

	private final SqlParser parser = SqlParser.getInstance();
	private final Dialect dialect = DialectResolver.getInstance().getDefaultDialect();

	private static Path resolveRepoRoot() {
		final Path cwd = Path.of("").toAbsolutePath().normalize();
		if (Files.isDirectory(cwd.resolve("sqlapp-core"))) {
			return cwd;
		}
		final Path parent = cwd.getParent();
		if (parent != null && Files.isDirectory(parent.resolve("sqlapp-core"))) {
			return parent;
		}
		throw new IllegalStateException("Cannot locate repository root from " + cwd);
	}

	private static List<Path> findBundledSqlResources(final Path repoRoot) throws IOException {
		final List<Path> result = new ArrayList<>();
		try (Stream<Path> modules = Files.list(repoRoot)) {
			final List<Path> coreModules = modules
					.filter(Files::isDirectory)
					.filter(p -> {
						final String name = p.getFileName().toString();
						return name.equals("sqlapp-core") || name.startsWith("sqlapp-core-");
					})
					.sorted(Comparator.comparing(p -> p.getFileName().toString()))
					.toList();
			for (final Path module : coreModules) {
				final Path resourcesDir = module.resolve("src/main/resources");
				if (!Files.isDirectory(resourcesDir)) {
					continue;
				}
				try (Stream<Path> walk = Files.walk(resourcesDir)) {
					walk.filter(Files::isRegularFile)
							.filter(p -> p.getFileName().toString().endsWith(".sql"))
							.sorted()
							.forEach(result::add);
				}
			}
		}
		return result;
	}

	private static ParametersContext fixedEmptyContext() {
		return new ParametersContext();
	}

	/** Populated context that enables all positive / non-empty / DBA / true branches. */
	private static ParametersContext fixedPopulatedContext() {
		final ParametersContext context = new ParametersContext();
		context.put("accountHost", "localhost");
		context.put("assemblyName", List.of("ASM_A"));
		context.put("catalogName", List.of("CAT_A"));
		context.put("columnName", List.of("COL_A"));
		context.put("complexTypesOnly", Boolean.TRUE);
		context.put("constantName", List.of("CONST_A"));
		context.put("constraintName", List.of("CON_A"));
		context.put("containsHiddenColumns", Boolean.TRUE);
		context.put("dbaOrAll", "DBA");
		context.put("dbaOrUser", "DBA");
		context.put("dbLinkName", List.of("DBL_A"));
		context.put("definitionName", List.of("DEF_A"));
		context.put("definitionOwner", List.of("OWN_A"));
		context.put("definitionIds", List.of(1));
		context.put("dimensionName", List.of("DIM_A"));
		context.put("directoryName", List.of("DIR_A"));
		context.put("domainName", List.of("DOM_A"));
		context.put("eventName", List.of("EVT_A"));
		context.put("fileId", List.of(1));
		context.put("functionName", List.of("FN_A"));
		context.put("grantee", List.of("GRANTEE_A"));
		context.put("granteeHost", "localhost");
		context.put("granteeKind", "N");
		context.put("granteeUser", "USR_A");
		context.put("hasPageSize", Boolean.TRUE);
		context.put("id", List.of(1));
		context.put("indexName", List.of("IDX_A"));
		context.put("indexNames", List.of("IDX_A"));
		context.put("indexSize", "true");
		context.put("maskName", List.of("MASK_A"));
		context.put("mvewLogName", List.of("MVL_A"));
		context.put("materializedViewName", List.of("MV_A"));
		context.put("objectName", List.of("OBJ_A"));
		context.put("objectType", List.of("TABLE"));
		context.put("oid", List.of(1));
		context.put("operatorClassIds", List.of(1));
		context.put("operatorClassName", List.of("OPCLASS_A"));
		context.put("operatorName", List.of("OP_A"));
		context.put("packageName", List.of("PKG_A"));
		context.put("partitionFunctionName", List.of("PF_A"));
		context.put("partitionName", List.of("PART_A"));
		context.put("partitionSchemeName", List.of("PS_A"));
		context.put("procedureName", List.of("PROC_A"));
		context.put("programName", List.of("PRG_A"));
		context.put("projectionName", List.of("PROJ_A"));
		context.put("readerOptions", Map.of("excludeSystemObjects", Boolean.TRUE, "readDefinition", Boolean.TRUE));
		context.put("relkind", List.of("r"));
		context.put("roleName", List.of("ROLE_A"));
		context.put("routineIds", List.of(1));
		context.put("routineName", List.of("RTN_A"));
		context.put("ruleName", List.of("RULE_A"));
		context.put("scheduleName", List.of("SCHED_A"));
		context.put("schemaName", List.of("SCH_A"));
		context.put("sequenceName", List.of("SEQ_A"));
		context.put("settingName", List.of("SET_A"));
		context.put("synonymName", List.of("SYN_A"));
		context.put("tableName", List.of("TBL_A"));
		context.put("tableSpaceName", List.of("TS_A"));
		context.put("triggerName", List.of("TRG_A"));
		context.put("typeId", 1L);
		context.put("usedPages", "true");
		context.put("typeName", List.of("TYPE_A"));
		context.put("userName", List.of("USR_A"));
		context.put("viewName", List.of("VW_A"));
		context.put("xmlSchemaName", List.of("XSC_A"));
		return context;
	}

	/**
	 * Complementary context for mutually exclusive conditions: {@code isEmpty(...)},
	 * {@code dbaOrAll == 'ALL'}, {@code dbaOrUser == 'USER'},
	 * {@code !containsHiddenColumns}, {@code !hasPageSize} and
	 * {@code !excludeSystemObjects}.
	 */
	private static ParametersContext fixedAlternateContext() {
		final ParametersContext context = new ParametersContext();
		context.put("complexTypesOnly", Boolean.FALSE);
		context.put("containsHiddenColumns", Boolean.FALSE);
		context.put("dbaOrAll", "ALL");
		context.put("dbaOrUser", "USER");
		context.put("hasPageSize", Boolean.FALSE);
		context.put("readerOptions", Map.of("excludeSystemObjects", Boolean.FALSE, "readDefinition", Boolean.FALSE));
		return context;
	}

	private static void collectIfNodes(final Node node, final List<IfNode> out) {
		if (node instanceof IfNode ifNode) {
			out.add(ifNode);
			ifNode.getElseIfNodes().forEach(branch -> collectIfNodes(branch, out));
			if (ifNode.getElseNode() != null) {
				collectIfNodes(ifNode.getElseNode(), out);
			}
		}
		for (final Node child : node.getChildNodes()) {
			collectIfNodes(child, out);
		}
	}

	@Test
	void allBundledSqlResourcesParseAndEvaluateWithFixedContexts() throws IOException {
		final Path repoRoot = resolveRepoRoot();
		final List<Path> sqlFiles = findBundledSqlResources(repoRoot);
		assertTrue(sqlFiles.size() >= 700, "Expected at least 700 bundled SQL resources, found " + sqlFiles.size());

		final Set<String> expectedEmptyFixtureResources = new TreeSet<>();
		expectedEmptyFixtureResources.addAll(EMPTY_PLACEHOLDER_RESOURCES);
		expectedEmptyFixtureResources.addAll(READER_OPTIONS_FIXTURE_RESOURCES);
		expectedEmptyFixtureResources.addAll(HAS_PAGE_SIZE_FIXTURE_RESOURCES);
		expectedEmptyFixtureResources.addAll(DBA_OR_USER_FIXTURE_RESOURCES);
		expectedEmptyFixtureResources.addAll(REQUIRED_LIST_RESOURCES);

		final Set<String> actualEmptyFixtureResources = new TreeSet<>();
		final Map<String, String> populatedFailures = new LinkedHashMap<>();
		final Map<String, String> alternateFailures = new LinkedHashMap<>();
		final Set<String> unenteredIfConditions = new TreeSet<>();

		final ParametersContext populated = fixedPopulatedContext();
		final ParametersContext alternate = fixedAlternateContext();
		final ParametersContext singleNames = fixedPopulatedContext();
		singleNames.put("schemaName", "SCH_A");
		singleNames.put("tableName", "TBL_A");

		for (final Path file : sqlFiles) {
			final String relative = repoRoot.relativize(file).toString().replace('\\', '/');
			final String sql = Files.readString(file, StandardCharsets.UTF_8);
			final SqlNode node = parser.parse(dialect, sql);
			assertNotNull(node, relative);

			try {
				final SqlParameterCollection evaluated = node.eval(fixedEmptyContext());
				assertNotNull(evaluated.getSql(), relative);
				if (evaluated.getSql().isBlank()) {
					actualEmptyFixtureResources.add(relative);
				}
			} catch (final RuntimeException e) {
				actualEmptyFixtureResources.add(relative);
			}

			if (EMPTY_PLACEHOLDER_RESOURCES.contains(relative)) {
				assertTrue(sql.isEmpty(), "Expected empty placeholder resource: " + relative);
				continue;
			}

			try {
				final SqlParameterCollection evaluated = node.eval(
						SINGLE_NAME_RESOURCES.contains(file.getFileName().toString()) ? singleNames : populated);
				assertNotNull(evaluated.getSql(), relative);
				assertFalse(evaluated.getSql().isBlank(), "Empty SQL after populated eval: " + relative);
			} catch (final RuntimeException e) {
				populatedFailures.put(relative, e.getClass().getSimpleName() + ": " + e.getMessage());
			}

			try {
				if (REQUIRED_LIST_RESOURCES.contains(relative)) {
					assertThrows(IllegalArgumentException.class, () -> node.eval(alternate), relative);
					continue;
				}
				final SqlParameterCollection evaluated = node.eval(alternate);
				assertNotNull(evaluated.getSql(), relative);
				assertFalse(evaluated.getSql().isBlank(), "Empty SQL after alternate eval: " + relative);
			} catch (final RuntimeException e) {
				alternateFailures.put(relative, e.getClass().getSimpleName() + ": " + e.getMessage());
			}

			final List<IfNode> ifNodes = new ArrayList<>();
			collectIfNodes(node, ifNodes);
			for (final IfNode ifNode : ifNodes) {
				final String expr = ifNode.getExpression();
				final boolean entered = evalBooleanSafely(expr, populated) || evalBooleanSafely(expr, alternate);
				if (!entered) {
					unenteredIfConditions.add(expr);
				}
			}
		}

		assertEquals(expectedEmptyFixtureResources, actualEmptyFixtureResources,
				"Fixture-dependent bundled SQL resources changed");
		assertTrue(populatedFailures.isEmpty(),
				"Bundled SQL resources failing with populated fixtures (" + populatedFailures.size() + "): "
						+ populatedFailures);
		assertTrue(alternateFailures.isEmpty(),
				"Bundled SQL resources failing with alternate fixtures (" + alternateFailures.size() + "): "
						+ alternateFailures);
		assertTrue(unenteredIfConditions.isEmpty(),
				"Unentered if conditions across bundled SQL resources (" + unenteredIfConditions.size() + "): "
						+ unenteredIfConditions);
	}

	private static boolean evalBooleanSafely(final String expression, final ParametersContext context) {
		try {
			return CachedMvelEvaluator.getInstance().evalBoolean(expression, context);
		} catch (final RuntimeException e) {
			return false;
		}
	}
}
