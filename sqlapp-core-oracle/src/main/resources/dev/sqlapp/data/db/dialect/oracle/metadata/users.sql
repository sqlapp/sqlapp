SELECT
  U.USERNAME
  , U.USER_ID
  , U.CREATED
  /*if dbaOrAll=='DBA'*/
  , U.LOCK_DATE
  , U.EXPIRY_DATE
  /*end*/
FROM /*$dbaOrAll + '_USERS';identifier*/ALL_USERS U
WHERE 1=1
  /*if isNotEmpty(schemaName)*/
  AND USERNAME IN /*schemaName*/('%')
  /*end*/
ORDER BY USERNAME
