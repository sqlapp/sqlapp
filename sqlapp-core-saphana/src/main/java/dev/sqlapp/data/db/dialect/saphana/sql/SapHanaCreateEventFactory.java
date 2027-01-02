/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateEventFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.util.CommonUtils;

/** {@code CREATE SCHEDULER JOB}. The statement holds the procedure and its parameters. */
public class SapHanaCreateEventFactory extends AbstractCreateEventFactory<SapHanaSqlBuilder> {
	private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSSSSS");

	@Override
	public List<SqlOperation> createSql(final Event job) {
		final List<SqlOperation> result = new ArrayList<>(super.createSql(job));
		if (!CommonUtils.isEmpty(job.getRemarks())) {
			final SapHanaSqlBuilder builder = createSqlBuilder();
			builder._add("COMMENT ON SCHEDULER JOB ").name(job, getOptions().isDecorateSchemaName())._add(" IS ")
					._add(literal(job.getRemarks()));
			addSql(result, builder, SqlType.CREATE, job);
		}
		return result;
	}

	@Override
	protected void addCreateObject(final Event job, final SapHanaSqlBuilder builder) {
		if (!CommonUtils.isEmpty(job.getDefinition())) {
			builder._add(job.getDefinition());
			return;
		}
		final String cron = job.getSpecifics().get("CRON");
		if (cron == null || cron.isBlank())
			throw new IllegalArgumentException("SAP HANA scheduler job requires specifics CRON: " + job.getName());
		if (CommonUtils.isEmpty(job.getStatement()))
			throw new IllegalArgumentException(
					"SAP HANA scheduler job requires a statement such as PROCEDURE P PARAMETERS X=1: " + job.getName());
		builder._add("CREATE SCHEDULER JOB ").name(job, getOptions().isDecorateSchemaName());
		builder._add(" CRON ")._add(literal(cron));
		addTime(" FROM ", job.getStarts(), builder);
		addTime(" UNTIL ", job.getEnds(), builder);
		builder._add(job.isEnabled() ? " ENABLE " : " DISABLE ")._add(job.getStatement());
	}

	private static void addTime(final String keyword, final LocalDateTime time, final SapHanaSqlBuilder builder) {
		if (time != null)
			builder._add(keyword)._add(literal(TIMESTAMP.format(time)));
	}

	static String literal(final String value) {
		return "'" + value.replace("'", "''") + "'";
	}
}
