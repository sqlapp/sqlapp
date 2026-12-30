SELECT u.User, u.Host
FROM mysql.user u
WHERE 1=1
  /*if isNotEmpty(userName) || accountHost != null */
  AND u.User IN /*userName;type=NVARCHAR*/('%')
  /*end*/
  /*if accountHost != null */
  AND u.Host = /*accountHost;type=NVARCHAR*/''
  /*end*/
ORDER BY u.Host, u.User
