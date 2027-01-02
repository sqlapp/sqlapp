/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

class SchemaComparisonPanelTest {
	@org.junit.jupiter.api.io.TempDir
	java.nio.file.Path directory;

	@Test
	void changingEitherInputInvalidatesThePreviousReview() throws Exception {
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel();
			assertFalse(panel.save.isEnabled());
			for (final var input : new javax.swing.JTextField[] { panel.original, panel.target }) {
				panel.preview.setText("old SQL");
				panel.save.setEnabled(true);
				input.setText("changed.xml");
				assertEquals("", panel.preview.getText());
				assertFalse(panel.save.isEnabled());
			}
		});
	}

	@Test
	void comparesAndSavesOffEdtAndRetainsDraftAfterSaveFailure() throws Exception {
		final var exported = java.nio.file.Files.createDirectory(directory.resolve("exports"));
		final var ref = new java.util.concurrent.atomic.AtomicReference<SchemaComparisonPanel>();
		final var ready = new java.util.concurrent.CountDownLatch(1);
		final var failed = new java.util.concurrent.CountDownLatch(1);
		final var saved = new java.util.concurrent.CountDownLatch(1);
		final var snapshot = new SchemaComparisonService.Result(java.nio.file.Path.of("before.xml"),
				java.nio.file.Path.of("after.xml"), "review", "CREATE TABLE T(ID INT);", 1);
		final var calls = new java.util.concurrent.atomic.AtomicInteger();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel(request -> {
				assertFalse(SwingUtilities.isEventDispatchThread());
				return snapshot;
			}, (result, destination, sqlDraft) -> {
				assertFalse(SwingUtilities.isEventDispatchThread());
				assertSame(snapshot, result);
				assertTrue(sqlDraft);
				if (calls.getAndIncrement() == 0)
					throw new java.io.IOException("disk full");
			});
			ref.set(panel);
			panel.original.setText("before.xml");
			panel.target.setText("after.xml");
			onEnabled(panel.compare, ready);
			panel.compare.doClick();
		});
		assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			assertEquals(snapshot.sqlDraft(), panel.sqlPreview.getText());
			panel.sqlCode.navigation.query.setText("TABLE");
			panel.sqlCode.navigation.next.doClick(0);
			assertEquals("TABLE", panel.sqlPreview.getSelectedText());
			panel.reviewCode.navigation.query.setText("review");
			panel.reviewCode.navigation.count.doClick(0);
			assertEquals("1 match (non-overlapping)", panel.reviewCode.navigation.status.getText());
			assertEquals("TABLE", panel.sqlCode.navigation.query.getText());
			assertTrue(panel.saveSql.isEnabled());
			onEnabled(panel.compare, failed);
			panel.saveTo(java.nio.file.Path.of("draft.sql"), true);
			assertFalse(panel.saveSql.isEnabled());
			assertFalse(panel.sqlCode.navigation.next.isEnabled());
		});
		assertTrue(failed.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			assertTrue(panel.status.getText().contains("disk full"));
			assertTrue(panel.sqlCode.navigation.next.isEnabled());
			assertEquals("TABLE", panel.sqlCode.navigation.query.getText());
			assertTrue(panel.statusPanel.detailsText().contains("disk full"));
			assertEquals(snapshot.sqlDraft(), panel.sqlPreview.getText());
			onEnabled(panel.compare, saved);
			panel.saveTo(exported.resolve("retry.sql"), true);
		});
		assertTrue(saved.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = ref.get();
			assertTrue(panel.status.getText().contains("Saved SQL draft"));
			assertEquals(exported.toFile(), panel.outputChooser(true).getCurrentDirectory());
			assertEquals(panel.status.getText(), panel.statusPanel.detailsText());
			assertEquals(panel.status.getText(), panel.status.getToolTipText());
			panel.target.setText("new.xml");
			assertFalse(panel.saveSql.isEnabled());
			assertTrue(panel.sqlPreview.getText().isEmpty());
			assertTrue(panel.sqlCode.navigation.query.getText().isEmpty());
			assertTrue(panel.reviewCode.navigation.query.getText().isEmpty());
		});
	}

	@Test
	void riskIsCheckedAfterComparingAndAFailureCanBeRetried() throws Exception {
		final var checks = new java.util.ArrayDeque<>(
				java.util.List.of(SchemaCheck.completed(1, 2, true, "first"), SchemaCheck.failed("cause")));
		final var ref = new java.util.concurrent.atomic.AtomicReference<SchemaComparisonPanel>();
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel(request -> {
				assertTrue(request.withDown());
				return new SchemaComparisonService.Result(request.original(), request.target(), "review", "SQL", 1);
			}, (result, destination, sqlDraft) -> {
			});
			panel.riskChecker = request -> checks.removeFirst();
			ref.set(panel);
			panel.original.setText("before.xml");
			panel.target.setText("after.xml");
			panel.compare.doClick();
		});
		final var panel = ref.get();
		awaitRisk(panel, SchemaCheck.State.FINDINGS);
		SwingUtilities.invokeAndWait(() -> {
			assertEquals("Risk of the changes: 1 finding, 2 could not be judged (policy failed)",
					panel.riskStatus.getText());
			assertTrue(panel.saveSql.isEnabled(), "findings do not block");
			panel.checkRisk.doClick();
			assertEquals(SchemaCheck.State.NOT_CHECKED, panel.risk().state(), "the old result is not current");
		});
		awaitRisk(panel, SchemaCheck.State.FAILED);
		SwingUtilities.invokeAndWait(() -> {
			assertEquals("Retry", panel.checkRisk.getText());
			assertEquals("cause", panel.riskPreview.getText());
			assertTrue(panel.saveSql.isEnabled());
			assertTrue(panel.riskForApply().contains("unknown"));
			panel.target.setText("other.xml");
			assertEquals(SchemaCheck.NOT_CHECKED, panel.risk());
			assertFalse(panel.checkRisk.isEnabled());
		});
	}

	private static void awaitRisk(final SchemaComparisonPanel panel, final SchemaCheck.State state) throws Exception {
		final boolean[] reached = new boolean[1];
		for (int i = 0; i < 500 && !reached[0]; i++) {
			Thread.sleep(10);
			SwingUtilities.invokeAndWait(() -> reached[0] = panel.risk().state() == state);
		}
		assertTrue(reached[0]);
	}

	@Test
	void discardsComparisonCompletedAfterInputsChanged() throws Exception {
		final var ref = new java.util.concurrent.atomic.AtomicReference<SchemaComparisonPanel>();
		final var release = new java.util.concurrent.CountDownLatch(1);
		final var ready = new java.util.concurrent.CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel(request -> {
				if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS))
					throw new IllegalStateException("timeout");
				return new SchemaComparisonService.Result(request.original(), request.target(), "stale", "stale SQL", 1);
			}, (result, destination, sqlDraft) -> fail("No stale export"));
			ref.set(panel);
			panel.original.setText("before.xml");
			panel.target.setText("after.xml");
			onEnabled(panel.compare, ready);
			panel.compare.doClick();
			panel.target.setText("changed.xml");
		});
		release.countDown();
		assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertTrue(ref.get().preview.getText().isEmpty());
			assertTrue(ref.get().sqlPreview.getText().isEmpty());
			assertFalse(ref.get().save.isEnabled());
			assertFalse(ref.get().saveSql.isEnabled());
		});
	}

	@Test
	void rowDataIsLeftOutOnlyAfterAQuestionAndTheRenameFileIsPassedOn() throws Exception {
		final var requests = new java.util.concurrent.CopyOnWriteArrayList<SchemaComparisonService.Request>();
		final var ref = new java.util.concurrent.atomic.AtomicReference<SchemaComparisonPanel>();
		final var compared = new java.util.concurrent.CountDownLatch(2);
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel(request -> {
				requests.add(request);
				if (!request.withoutRows())
					throw new SchemaComparisonService.RowDataException(request.target());
				return new SchemaComparisonService.Result(request.original(), request.target(), "review", "SQL", 1);
			}, (result, destination, sqlDraft) -> {
			});
			ref.set(panel);
			panel.withoutRows = message -> message.contains("row data");
			assertTrue(panel.selectFiles(java.nio.file.Path.of("before.xml"), java.nio.file.Path.of("after.xml"),
					java.nio.file.Path.of("after.renames.yaml")));
			onEnabled(panel.compare, compared);
			panel.compare.doClick();
			assertFalse(panel.selectFiles(null, java.nio.file.Path.of("other.xml"), null), "busy");
		});
		assertTrue(compared.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertEquals("SQL", ref.get().sqlPreview.getText());
			assertEquals(2, requests.size());
			assertEquals(java.nio.file.Path.of("after.renames.yaml"), requests.getLast().renames());
			ref.get().renames.setText("");
			assertEquals("", ref.get().sqlPreview.getText(), "another input makes the preview stale");
		});
	}

	@Test
	void noChangesAllowsReviewSavingButDisablesSqlExport() throws Exception {
		final var ref = new java.util.concurrent.atomic.AtomicReference<SchemaComparisonPanel>();
		final var ready = new java.util.concurrent.CountDownLatch(1);
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel(request -> new SchemaComparisonService.Result(request.original(),
					request.target(), "No changes", "-- No changes", 0), (result, destination, sqlDraft) -> {
					});
			ref.set(panel);
			panel.original.setText("same.xml");
			panel.target.setText("same.xml");
			onEnabled(panel.compare, ready);
			panel.compare.doClick();
		});
		assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
		SwingUtilities.invokeAndWait(() -> {
			assertTrue(ref.get().save.isEnabled());
			assertFalse(ref.get().saveSql.isEnabled());
		});
	}

	@Test
	void sqlDraftChooserDefaultsToProjectMigrationUpDirectory() throws Exception {
		final var design = java.nio.file.Files.createDirectories(directory.resolve("schemas/design"))
				.resolve("catalog.xml");
		final var upDir = java.nio.file.Files.createDirectories(directory.resolve("src/main/sql/migration/up"));
		SwingUtilities.invokeAndWait(() -> {
			final var panel = new SchemaComparisonPanel();
			panel.target.setText(design.toString());
			assertEquals(design.getParent().toFile(), panel.outputChooser(true).getCurrentDirectory());
			panel.setDraftDirectory(() -> upDir);
			assertEquals(upDir.toFile(), panel.outputChooser(true).getCurrentDirectory());
			assertEquals(design.getParent().toFile(), panel.outputChooser(false).getCurrentDirectory());
		});
	}

	private static void onEnabled(final javax.swing.JButton button, final java.util.concurrent.CountDownLatch latch) {
		button.addPropertyChangeListener("enabled", event -> {
			if (Boolean.TRUE.equals(event.getNewValue()))
				latch.countDown();
		});
	}

}
