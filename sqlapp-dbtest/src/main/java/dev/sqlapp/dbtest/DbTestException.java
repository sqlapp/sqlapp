/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

/**
 * A data set could not be loaded or compared. A difference between expected and
 * actual rows is an {@link AssertionError} instead.
 */
public class DbTestException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public DbTestException(final String message) {
		super(message);
	}

	public DbTestException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
