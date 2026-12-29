/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class ApplicationCloseTest {
	@Test
	void runningWorkBlocksClosingWithoutAskingAboutChanges() {
		final var busy = new AtomicBoolean(true);
		final var notices = new AtomicInteger();
		final var questions = new AtomicInteger();
		final var close = new ApplicationClose(busy::get, notices::incrementAndGet,
				List.of(() -> questions.incrementAndGet() > 0));
		assertFalse(close.request());
		assertEquals(1, notices.get());
		assertEquals(0, questions.get());
		busy.set(false);
		assertTrue(close.request());
		assertEquals(1, notices.get());
	}

	@Test
	void firstRefusedDiscardStopsTheRemainingQuestions() {
		final var second = new AtomicInteger();
		final var discard = new AtomicBoolean(false);
		final var close = new ApplicationClose(() -> false, () -> fail("not busy"),
				List.of(discard::get, () -> second.incrementAndGet() > 0));
		assertFalse(close.request());
		assertEquals(0, second.get());
		discard.set(true);
		assertTrue(close.request());
		assertEquals(1, second.get());
	}

	@Test
	void workStartedDuringAQuestionBlocksClosing() {
		final var busy = new AtomicBoolean();
		final var close = new ApplicationClose(busy::get, () -> {
		}, List.of(() -> {
			busy.set(true);
			return true;
		}));
		assertFalse(close.request());
	}

	@Test
	void secondRequestDuringAQuestionIsRefusedAndDoesNotAskAgain() {
		final var close = new AtomicReference<ApplicationClose>();
		final var questions = new AtomicInteger();
		close.set(new ApplicationClose(() -> false, () -> fail("not busy"), List.of(() -> {
			questions.incrementAndGet();
			assertFalse(close.get().request());
			return true;
		})));
		assertTrue(close.get().request());
		assertEquals(1, questions.get());
	}

	@Test
	void failedQuestionDoesNotBlockLaterRequests() {
		final var fails = new AtomicBoolean(true);
		final var close = new ApplicationClose(() -> false, () -> fail("not busy"), List.of(() -> {
			if (fails.get())
				throw new IllegalStateException("question");
			return true;
		}));
		assertThrows(IllegalStateException.class, close::request);
		fails.set(false);
		assertTrue(close.request());
	}
}
