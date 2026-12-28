/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.diagnostics;

/**
 * Whether the diagnostic run itself completed. A policy failure is still
 * COMPLETED.
 */
public enum ExecutionStatus {
	COMPLETED, FAILED
}
