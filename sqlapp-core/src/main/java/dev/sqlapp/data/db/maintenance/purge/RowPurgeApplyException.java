package dev.sqlapp.data.db.maintenance.purge;

/** Row purge could not start; nothing was deleted. */
public class RowPurgeApplyException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public RowPurgeApplyException(String message, Throwable cause) {
		super(message, cause);
	}
}
