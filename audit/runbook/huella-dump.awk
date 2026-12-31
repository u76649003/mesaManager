# Huella de seguridad a partir de la salida de `supabase db dump` (SQL de pg_dump --schema-only).
# Parte el volcado en sentencias respetando las cadenas con dólar ($$, $_$, $tag$) y clasifica:
#   acl       GRANT / REVOKE / ALTER DEFAULT PRIVILEGES
#   policies  CREATE POLICY y ALTER TABLE ... ROW LEVEL SECURITY
#   functions CREATE [OR REPLACE] FUNCTION/PROCEDURE (texto completo)
#   secdef    cabecera de las funciones SECURITY DEFINER (nombre + search_path)
#   columns   CREATE TABLE, defaults y restricciones (ALTER TABLE ... ADD CONSTRAINT / SET DEFAULT)
#   triggers  CREATE [OR REPLACE] TRIGGER
#   schemas   CREATE SCHEMA
#   (fuera de la huella) archivo: tablas *_snapshot_reverted que dejan en app_private los rollbacks de #30/#35/#37.
#   Son archivo de datos sin grants ni políticas; si contaran, la huella tras revertir y reaplicar nunca volvería a la ensayada.
#   Por el mismo motivo se normaliza el sufijo numérico de los nombres de clave primaria (_pkey1 -> _pkey).
# Salida: una línea por sentencia "<categoría>\t<sentencia normalizada en una línea>".
function flush(   s, c) {
  s = stmt; gsub(/[ \t]+/, " ", s); sub(/^ /, "", s); sub(/ $/, "", s)
  stmt = ""
  if (s == "" || s ~ /^SET / || s ~ /^SELECT pg_catalog\.set_config/ || s ~ /^COMMENT ON / || s ~ / OWNER TO /) return
  gsub(/_pkey[0-9]+"/, "_pkey\"", s)
  if (s ~ /_snapshot_reverted"/) c = "archivo"
  else if (s ~ /^(GRANT|REVOKE) / || s ~ /^ALTER DEFAULT PRIVILEGES /) c = "acl"
  else if (s ~ /^CREATE POLICY / || s ~ /ROW LEVEL SECURITY;?$/) c = "policies"
  else if (s ~ /^CREATE (OR REPLACE )?(FUNCTION|PROCEDURE) /) {
    c = "functions"
    if (s ~ /SECURITY DEFINER/) {
      h = s; sub(/ AS .*/, "", h); print "secdef\t" h
    }
  }
  else if (s ~ /^CREATE TABLE / || s ~ /^ALTER TABLE .* (ADD CONSTRAINT|SET DEFAULT|ALTER COLUMN)/) c = "columns"
  else if (s ~ /^CREATE (OR REPLACE )?(CONSTRAINT )?TRIGGER /) c = "triggers"
  else if (s ~ /^CREATE SCHEMA /) c = "schemas"
  else c = "other"
  print c "\t" s
}
{
  line = $0
  if (!inq && line ~ /^[ \t]*$/ && stmt == "") next
  stmt = stmt " " line
  rest = line
  while (1) {
    if (!inq) {
      if (match(rest, /\$[A-Za-z0-9_]*\$/)) { tag = substr(rest, RSTART, RLENGTH); inq = 1; rest = substr(rest, RSTART + RLENGTH) }
      else break
    } else {
      p = index(rest, tag)
      if (p) { inq = 0; rest = substr(rest, p + length(tag)) } else break
    }
  }
  if (!inq && line ~ /;[ \t]*$/) flush()
}
END { if (stmt != "") flush() }
