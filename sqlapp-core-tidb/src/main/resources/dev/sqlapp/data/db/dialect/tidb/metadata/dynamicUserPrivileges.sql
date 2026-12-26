SELECT User, Host, PRIV, WITH_GRANT_OPTION FROM mysql.global_grants u
WHERE 1=1
  /*if isNotEmpty(userName)*/
  AND u.User IN /*userName*/('%')
  /*end*/
  /*if accountHost != null*/
  AND u.Host=/*accountHost*/''
  /*end*/
ORDER BY u.Host,u.User,u.PRIV
