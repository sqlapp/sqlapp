SELECT *
FROM /*$dbaOrAll + '_TRIGGERS';identifier*/ALL_TRIGGERS
WHERE 1=1
  /*if isNotEmpty(schemaName) */
  AND OWNER IN /*schemaName*/('%')
  /*end*/
  /*if isNotEmpty(triggerName) */
  AND TRIGGER_NAME IN /*triggerName*/('%')
  /*end*/
ORDER BY OWNER, TRIGGER_NAME