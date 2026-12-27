SELECT
  U.*
FROM /*$dbaOrAll + '_USERS';identifier*/ALL_USERS U
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND USERNAME IN /*schemaName*/('%')
  /*end*/
ORDER BY USERNAME
