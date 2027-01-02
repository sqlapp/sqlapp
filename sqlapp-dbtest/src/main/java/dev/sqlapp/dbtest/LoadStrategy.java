/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

/** What happens to the tables of a data set before its rows are inserted. */
public enum LoadStrategy {
	/**
	 * Deletes all rows of the tables in the data set, children first, and then
	 * inserts, parents first. Other tables are not touched.
	 */
	CLEAN_INSERT,
	/** Inserts only. */
	INSERT
}
