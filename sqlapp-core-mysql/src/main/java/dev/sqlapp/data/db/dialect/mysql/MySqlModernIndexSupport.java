/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql;

/**
 * Marks a MySQL-compatible product, other than MySQL itself, whose server was
 * verified to accept the MySQL 8.0 index syntax: INVISIBLE indexes and
 * functional key parts. Implement it only on a {@link MySql800} subclass.
 */
public interface MySqlModernIndexSupport {
}
