package dev.sqlapp.data.db.purge;

/** Row purge could not start; nothing was deleted. */
public class RowPurgeApplyException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public RowPurgeApplyException(String message, Throwable cause) {
		super(message, cause);
	}
}
