/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

/** A data set file is missing, malformed or does not fit the database. */
public class DataSetException extends DbTestException {
	private static final long serialVersionUID = 1L;

	public DataSetException(final String message) {
		super(message);
	}

	public DataSetException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
