#!/bin/bash
# 管理端创建账号（含学号）+ 自主注册 的唯一性校验验证
set -u
B=http://127.0.0.1:6666
H="Host: user.nmkangaroo.top"
PSQL="docker exec 1Panel-postgresql-STIB psql -U nm_account -d nm_account -tAc"

$PSQL "DELETE FROM nm_user WHERE username LIKE 't_%';" >/dev/null
T=$(curl -s -X POST $B/api/login -H "$H" -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}' | sed 's/.*"token":"\([^"]*\)".*/\1/')

mk_user() { # $1=描述 $2=json
  printf '%-40s ' "$1"
  curl -s -o /tmp/a.json -w "[%{http_code}] " -X POST $B/api/admin/users \
    -H "$H" -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d "$2"
  head -c 130 /tmp/a.json; echo
}

mk_user "A 管理端：张测试/20290101" \
 '{"username":"t_zhang","password":"pass1234","realName":"张测试","studentNo":"20290101","role":"user"}'
mk_user "B 管理端：同姓名+同学号（应 409）" \
 '{"username":"t_zhang2","password":"pass1234","realName":"张测试","studentNo":"20290101","role":"user"}'
mk_user "C 管理端：不同姓名+同学号（应 409）" \
 '{"username":"t_wang","password":"pass1234","realName":"王五","studentNo":"20290101","role":"user"}'
mk_user "D 管理端：同姓名+不同学号（应 201）" \
 '{"username":"t_zhang3","password":"pass1234","realName":"张测试","studentNo":"20290202","role":"user"}'
mk_user "E 管理端：学号 7 位（应 400）" \
 '{"username":"t_bad","password":"pass1234","realName":"赵六","studentNo":"2029010","role":"user"}'
mk_user "F 管理端：不填学号（应 201）" \
 '{"username":"t_nostu","password":"pass1234","realName":"无学号","role":"user"}'

echo
ORIG=$($PSQL "SELECT setting_value FROM nm_setting WHERE setting_key='turnstile.sitekey';" | tr -d '[:space:]')
restore() {
  $PSQL "UPDATE nm_setting SET setting_value='$ORIG' WHERE setting_key='turnstile.sitekey';" >/dev/null
  echo "sitekey 已恢复"
}
trap restore EXIT
$PSQL "UPDATE nm_setting SET setting_value='' WHERE setting_key='turnstile.sitekey';" >/dev/null

mk_reg() { # $1=描述 $2=json
  printf '%-40s ' "$1"
  curl -s -o /tmp/b.json -w "[%{http_code}] " -X POST $B/api/register \
    -H "$H" -H 'Content-Type: application/json' -d "$2"
  head -c 150 /tmp/b.json; echo
}

mk_reg "G 自主注册：张测试 + 260001（应拒）" \
 '{"username":"t_self1","password":"pass1234","realName":"张测试","cardType":"student","cardNumber":"260001","gender":"female"}'
mk_reg "H 自主注册：李四 + 260001（应拒）" \
 '{"username":"t_self2","password":"pass1234","realName":"李四","cardType":"student","cardNumber":"260001","gender":"female"}'
mk_reg "I 自主注册：李四 + 260062（应 201）" \
 '{"username":"t_self3","password":"pass1234","realName":"李四","cardType":"student","cardNumber":"260062","gender":"female"}'

echo
echo "=== 落库 ==="
$PSQL "SELECT username, real_name, student_no, card_number FROM nm_user WHERE username LIKE 't_%' OR username LIKE 'tmp_%' ORDER BY id;"
$PSQL "DELETE FROM nm_user WHERE username LIKE 't_%';" >/dev/null
echo "测试账号已清理"
