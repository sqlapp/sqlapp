SELECT TRIM(SEC$USER_NAME) AS user_name, TRIM(SEC$PLUGIN) AS plugin_name,
       SEC$FIRST_NAME AS first_name, SEC$MIDDLE_NAME AS middle_name, SEC$LAST_NAME AS last_name,
       CASE WHEN SEC$ACTIVE THEN 1 ELSE 0 END AS is_active,
       CASE WHEN SEC$ADMIN THEN 1 ELSE 0 END AS is_admin,
       SEC$DESCRIPTION AS remarks
FROM SEC$USERS
WHERE 1=1
  /*if isNotEmpty(userName) */
  AND SEC$USER_NAME IN /*userName*/('%')
  /*end*/
ORDER BY SEC$USER_NAME, SEC$PLUGIN
