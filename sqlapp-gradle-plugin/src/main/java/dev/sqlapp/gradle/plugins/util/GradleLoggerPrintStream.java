package dev.sqlapp.gradle.plugins.util;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Bridges a command's {@link PrintStream} output line-by-line to a Gradle
 * logger method (such as {@code logger::lifecycle} or {@code logger::error}) so
 * Gradle's console options ({@code --quiet}, {@code --console=plain}, etc.)
 * apply consistently.
 */
public final class GradleLoggerPrintStream extends PrintStream {

	private final LineOutputStream lineOut;

	public GradleLoggerPrintStream(final Consumer<String> lineConsumer) {
		this(new LineOutputStream(lineConsumer));
	}

	private GradleLoggerPrintStream(final LineOutputStream lineOut) {
		super(lineOut, true, StandardCharsets.UTF_8);
		this.lineOut = lineOut;
	}

	/**
	 * Flushes any buffered trailing characters that did not end with a newline.
	 */
	public void flushRemaining() {
		super.flush();
		lineOut.flushRemaining();
	}

	@Override
	public void close() {
		flushRemaining();
		super.close();
	}

	private static final class LineOutputStream extends OutputStream {

		private final Consumer<String> lineConsumer;
		private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		private boolean lastWasCr;

		private LineOutputStream(final Consumer<String> lineConsumer) {
			this.lineConsumer = lineConsumer;
		}

		@Override
		public synchronized void write(final int b) {
			if (b == '\r') {
				emitBuffer();
				lastWasCr = true;
				return;
			}
			if (b == '\n') {
				if (lastWasCr) {
					lastWasCr = false;
					return;
				}
				emitBuffer();
				return;
			}
			lastWasCr = false;
			buffer.write(b);
		}

		@Override
		public synchronized void write(final byte[] b, final int off, final int len) {
			for (int i = off; i < off + len; i++) {
				write(b[i] & 0xFF);
			}
		}

		synchronized void flushRemaining() {
			if (buffer.size() > 0) {
				emitBuffer();
			}
			lastWasCr = false;
		}

		private void emitBuffer() {
			final String line = buffer.toString(StandardCharsets.UTF_8);
			buffer.reset();
			lineConsumer.accept(line);
		}
	}
}
