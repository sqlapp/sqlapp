/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.model;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelPlan;
import dev.sqlapp.data.schemas.migration.MigrationTransformPlan;
import dev.sqlapp.data.schemas.migration.MigrationTreeStep;

/**
 * Engines without verified tree-step support reject a run before any change.
 */
class MigrationTreeStepEngineSupportTest {

	MigrationTransformPlan plan() {
		var table = new Table("target");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		var models = MigrationModelPlan.of(List.of(
				new MigrationModel("first", null, "SELECT 1 AS id", MigrationModel.Materialization.TABLE, Map.of())),
				List.of());
		var step = new MigrationTreeStep("step", "1", List.of("first"),
				List.of(MigrationTreeStep.TableName.of(null, "target")), MigrationTreeStep.Replacement.APPEND,
				List.of(table), (session, context) -> fail("must not run"));
		return MigrationTransformPlan.of(models, List.of(step));
	}

	@Test
	void executorWithoutSupportRejectsStepsWhenTheRunBegins() throws Exception {
		var executor = new dev.sqlapp.jdbc.transform.AbstractMigrationModelExecutor(
				dev.sqlapp.data.db.dialect.DialectResolver.getInstance().getDialect("H2", 2, 0)) {
			@Override
			public void materialize(Connection connection, MigrationModel model, String selectSql) {
				fail("must not build");
			}
		};
		assertTrue(executor.supportsTransactions());
		assertFalse(executor.supportsTreeSteps());
		var plan = plan();
		var steps = plan.nodes().stream().filter(MigrationTransformPlan.StepNode.class::isInstance)
				.map(node -> ((MigrationTransformPlan.StepNode) node).step()).toList();
		var failure = assertThrows(IllegalArgumentException.class, () -> executor.beginRun(null,
				plan.models().models(), steps, dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings.DEFAULT));
		assertTrue(failure.getMessage().contains("tree steps"), failure.getMessage());
	}

	@Test
	void nontransactionalEngineRejectsBeforeBuilding() throws Exception {
		try (Connection hsql = DriverManager.getConnection("jdbc:hsqldb:mem:" + UUID.randomUUID(), "SA", "")) {
			var failure = assertThrows(IllegalArgumentException.class,
					() -> MigrationModelRunner.run(hsql, plan(), MigrationModelRunner.Options.DEFAULT));
			assertTrue(failure.getMessage().contains("Tree steps"), failure.getMessage());
		}
	}
}
