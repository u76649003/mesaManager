# Guion de ejecución en el remoto (plan B) para el Líder Técnico

Lo ejecuta **solo el Líder Técnico**, contra el proyecto `ssxurxarttjmgrvlpcfe`. Quien preparó este guion no ha tocado el remoto ni la copia cifrada. Las cifras salen del ensayo local de §9.2 de `RUNBOOK.md` (main **1c4d15a3**). Al final se separa lo ejecutado de lo solo revisado.

- Sin credenciales en ningún comando.
- Si la CLI pide la contraseña de la base de datos, **se teclea** en el prompt. No va en variables persistentes, ficheros, chat ni historial.
- `ventana.sh` hace su propio `supabase link` en un directorio temporal dentro del `--run-dir`. **No** usa ni modifica el directorio enlazado `C:\Users\JUSTO\orca-backups\supabase-mesamanager-20261229\w`. Lo que reutiliza es la sesión de la CLI (`supabase login`), que ya está abierta.

## 0. Preparación (PowerShell, en el terminal de Orca con la sesión de la CLI)

```powershell
# Checkout limpio de main en el commit ensayado (o posterior sin cambios en supabase/migrations)
Set-Location C:\Users\JUSTO\orca\workspaces\mesaManager\<checkout de main>
git fetch origin
git switch --detach origin/main
git rev-parse HEAD                                   # 1c4d15a357e63a820a166c3dbdd1d064ec2a5c16 o posterior
git diff --stat 1c4d15a357e63a820a166c3dbdd1d064ec2a5c16 HEAD -- supabase/migrations supabase/rollbacks audit/runbook
#   -> debe salir vacío. Si no lo está, PARAR: hay que reensayar.
supabase --version                                   # 2.108.x (la ensayada)

$bash   = 'C:\Program Files\Git\bin\bash.exe'
$runDir = "$env:TEMP\ventana-p025-$(Get-Date -Format yyyyMMdd)"   # FUERA del repo; el mismo en todos los pasos
```

## a) Comprobación previa: huella del remoto y copia (PARAR si algo no coincide)

**a.1 Carpeta de migraciones** (local, no conecta):

```powershell
& $bash audit/runbook/ventana.sh --check --plan B
```

Debe terminar con «Comprobación terminada sin conectar a ninguna base de datos» y código 0:
- S02–S21 con `ok` y el sha256 de `HASHES`;
- ninguna línea `HASH DISTINTO`, `FALTA` ni `RECHAZADA`.

Si sale `PARADA`, **no seguir**: hay una migración nueva o cambiada y hay que reensayar (RUNBOOK §10).

**a.2 Copia cifrada previa** (la hace el Líder Técnico justo antes de la ventana; ver RUNBOOK §2.2):

```powershell
$env:VENTANA_COPIA        = '<ruta de la copia cifrada>'
$env:VENTANA_COPIA_SHA256 = '<sha256 anotado fuera del repo>'
(Get-FileHash $env:VENTANA_COPIA -Algorithm SHA256).Hash.ToLower()   # debe ser igual a VENTANA_COPIA_SHA256
```

`ventana.sh` vuelve a calcular el hash al empezar y **para** si no coincide. No descifra la copia.

**a.3 Huella del remoto, solo lectura:**

```powershell
$env:VENTANA_CONFIRMAR_REMOTO = 'ssxurxarttjmgrvlpcfe'
& $bash audit/runbook/ventana.sh --execute-remote --plan B --fingerprint previa --run-dir $runDir
#   pide teclear el project_ref y «EJECUTAR VENTANA»; hace supabase db dump (lectura) y supabase migration list
Get-Content "$runDir\fp_previa.txt"
```

Tiene que coincidir **exactamente** (md5 y recuento) con la huella pre de S01 de `audit/runbook/huellas-esperadas-B.txt`:

| Componente | md5 | Recuento |
|---|---|---|
| acl | `619e97e5d22bcc5564639911f6c5010a` | 77 |
| policies | `0223594d0b6583bd1ec1d735302bfec1` | 36 |
| functions | `57ddb7a8aa8be4b7649d873d258e5ed8` | 7 |
| secdef | `e5ebde58c58a12c5842fe07a3efd75c5` | 5 |
| columns | `f823a7c34ceeacb3523a91dae8eb2bd8` | 45 |
| triggers | `2bfb96f600d4158154497a1ca143fb33` | 7 |
| schemas | `4c8808be86f144a63d254482878472e8` | 1 |
| history | `ac1941df4d9e874311d74028b21edee2` | 8 |

Las 8 versiones registradas en el remoto deben ser: 20260630000000, 20260630000001, 20260630000002, 20260701000001, 20260708000000, 20260708120000, 20260710100000 y 20261215121301.

**Si no coincide: PARAR.** No se ha cambiado nada. La causa más probable es que la base emulada del ensayo no es idéntica al remoto (calibración pendiente, RUNBOOK §2.4 y §10). Hay que guardar `$runDir\dump_previa.sql`, recalibrar en local con ese volcado de esquema, regenerar las huellas, reensayar y abrir otra ventana. **No editar las huellas esperadas a mano para que coincidan.**

**a.4 Recomendado: huella de la copia = huella del remoto.**

Es para quien custodie la clave, en su equipo y en una pila local, nunca en el remoto:
1. Restaurar la copia en una pila Supabase local vacía (RUNBOOK §7.3, pasos 1–5, apuntando a la pila local).
2. Calcular su huella:
   ```powershell
   $env:VENTANA_DB_URL = '<URL de la pila local 127.0.0.1, sin pegarla en ficheros>'
   & $bash audit/runbook/ventana.sh --rehearse --plan B --fingerprint copia --run-dir "$runDir-copia"
   Compare-Object (Get-Content "$runDir\fp_previa.txt") (Get-Content "$runDir-copia\fp_copia.txt")   # sin salida = iguales
   ```

Si difieren en algo distinto de `history`, la copia no representa el estado actual: **PARAR** y repetir la copia.

## b) Ventana S01–S19 (sin puertas; parada automática)

```powershell
& $bash audit/runbook/ventana.sh --execute-remote --plan B --run-dir $runDir
#   pide el project_ref y «EJECUTAR VENTANA»
#   aplica S01–S19 y se detiene en la puerta S20 sin cambios (código 0, «Puerta»)
```

Qué hace en cada paso:
1. Huella **pre**: si no es la esperada, **para sin ejecutar** el paso.
2. Aplica la migración (`supabase db push --include-all`, una sola migración por paso y dentro de su transacción).
3. Huella **post**: si no es la esperada, **para**. El paso queda aplicado y registrado (RUNBOOK §6).

Ante cualquier fallo devuelve un código distinto de 0 y una línea `PARADA`. **No reintenta ni avanza.** Para reanudar, se relanza el **mismo** comando con el **mismo** `$runDir`: salta lo ya registrado.

- Duración medida en local: **687 s (11,5 min) de acción y huellas; 1005 s para S01–S21 con las 13 suites tras cada paso**. En remoto hay que sumar unos 4 viajes de red y 2 volcados por paso. Estimación: **30–45 min (RUNBOOK §5)**.
- Cambios de esquema efectivos: < 1 min en total. El resto es medir huellas.

## c) Puertas S20 y S21, SEPARADAS y solo con los clientes desplegados

**Puerta S20: revoke_tables_write (20261216010000).** Solo después de desplegar la **web nueva** (main 1c4d15a3 o posterior) y verificarla en producción con el smoke de RUNBOOK §8:

```powershell
$env:VENTANA_CONFIRMAR_REVOKE = 'si'
& $bash audit/runbook/ventana.sh --execute-remote --plan B --include-revoke --until S20 --run-dir $runDir
#   pide el project_ref, «EJECUTAR VENTANA» y, en S20, «REVOCAR ESCRITURA DE MESAS»
Remove-Item Env:VENTANA_CONFIRMAR_REVOKE
```

**Puerta S21: 20261230040000.** Revoca las escrituras clásicas de `authenticated` y el SELECT de los secretos de `tenants`. Solo cuando la web nueva **y** la app Android con #62/#65 estén distribuidas a **todos** los dispositivos. Puede ir en otra ventana:

```powershell
$env:VENTANA_CONFIRMAR_REVOKE = 'si'
& $bash audit/runbook/ventana.sh --execute-remote --plan B --include-revoke --run-dir $runDir
#   salta S01–S20, valida con la huella pre de S21 y pide «REVOCAR ESCRITURAS DIRECTAS»
Remove-Item Env:VENTANA_CONFIRMAR_REVOKE
```

- Duración medida en local: S20 **37 s** y S21 **38 s**, con las huellas incluidas.
- Estimación en remoto: 3–5 min cada una.

## d) Comprobación posterior: qué se mide y qué valores se esperan

Tras S19, S20 y S21, `ventana.sh` ya compara la huella **post** con `huellas-esperadas-B.txt` y para si difiere. Los recuentos esperados (acl/policies/functions/secdef/columns/triggers/schemas/history) son:

| Tras | Recuentos de la huella post | Qué cambia respecto al paso anterior |
|---|---|---|
| S19 | 175/34/44/33/55/10/3/34 | `ui_delete_waiter` rechaza personal activo (cambia el md5 de functions; los recuentos no cambian) |
| S20 | 175/32/44/33/55/10/3/35 | `authenticated` sin INSERT/UPDATE/DELETE en `tables` |
| S21 | 174/32/44/33/57/10/3/36 | `authenticated` solo con SELECT, más las escrituras de #35; `tenants` solo por columnas, sin secretos |

Además, consultas **de solo lectura** (SQL editor del panel o `psql` con la contraseña tecleada):

```sql
-- 1) Historial: recuento = último valor (history) de la tabla anterior: tras S19 34, tras S20 35, tras S21 36
select count(*), max(version) from supabase_migrations.schema_migrations;

-- 2) Escrituras directas de authenticated (tras S21 solo: table_group_members INSERT, table_groups DELETE e INSERT)
select c.relname, string_agg(p, ',' order by p)
from pg_class c, unnest(array['INSERT','UPDATE','DELETE','TRUNCATE']) p
where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p')
  and has_table_privilege('authenticated', c.oid, p)
group by 1 order by 1;
-- Tras S20: tables ya no aparece. Tras S21: solo table_group_members (INSERT) y table_groups (DELETE,INSERT).

-- 3) Secretos de tenants (tras S21: 0 filas)
select r, col from unnest(array['authenticated','anon']) r,
  unnest(array['smtp_pass','stripe_secret_key','gemini_api_key','google_access_token','google_refresh_token']) col
where has_column_privilege(r, 'public.tenants', col, 'SELECT');

-- 4) ui_delete_waiter de S19 (tras S19: true)
select prosrc like '%waiter_active%' from pg_proc where oid = 'public.ui_delete_waiter(uuid)'::regprocedure;
```

Después, el smoke HTTP de RUNBOOK §8 con usuarios de prueba (login, plano, unir mesas, alta y edición de reserva, Ajustes y formulario público). **No** se ejecutan las suites SQL contra producción.

## e) Cómo revertir cada tramo y cuánto tarda (medido en local)

Se revierte **en orden inverso**, de un paso en un paso, con el mismo `$runDir`:

```powershell
& $bash audit/runbook/ventana.sh --execute-remote --plan B --revert S21 --run-dir $runDir   # luego S20, S19, … S10
```

| Tramo | Cómo | Tiempo medido (local) | Efecto |
|---|---|---|---|
| S21 | `--revert S21` | 42 s | devuelve exactamente los grants clásicos y el SELECT de `tenants` (reabre los secretos al cliente) |
| S20 | `--revert S20` | 39 s | reabre la escritura directa de `tables` |
| S19 | `--revert S19` | 43 s | `ui_delete_waiter` vuelve a borrar activos |
| S18 | `--revert S18` | 39 s | quita las RPC de ajustes, personal, plano e importador. Antes hay que revertir S21 y S19; solo con la web anterior |
| S17–S10 | `--revert S17` … `--revert S10` | 325 s (34–53 s por paso) en total | ver RUNBOOK §7.1 (S16 archiva en `rollback_archive`; S10 deja `rev ≠ pre`, esperado) |
| Todo S21→S10 | 12 reversiones seguidas | 934 s (15,5 min), con las comprobaciones de cada reversión | |
| S01–S09 | restaurar la copia (g) | 9 s para `restaurar.sh` (copia ficticia de 72 KB: lista filtrada de 134 de 140 entradas, `pg_restore` en 1,9 s), más 1–2 min de huella | |

Cada reversión comprueba que la huella vuelve a la **pre** del paso, o a la «rev» ensayada. Si no, **para**.

## f) Web de producción frente a la BD durante la ventana

**Situación actual, según el PM:** la web de producción ya es la nueva y va **por delante** de la BD. Usa RPC que el remoto aún no tiene (S13–S19), así que hoy le fallan los flujos que dependen de ellas:
- editar el plano (#43);
- editar y borrar reservas (#49, #50);
- alta con mesas (#54, #55);
- ajustes, personal, plano e importador (#62);
- borrar personal (#77).

Antes de la ventana hay que confirmar el commit desplegado. Este análisis supone main 1c4d15a3 o posterior, sin cambios en `supabase/migrations`.

- **S01–S19 solo arreglan la web nueva:** cada paso añade lo que le falta y no le quita nada. Al terminar S19, la web desplegada tiene todas sus RPC. Cuanto antes termine S19, antes deja de fallar.
- **Si en producción quedara una web anterior** (que escribe directamente en tablas), entre S16 y su sustitución:
  - no podría mover una reserva ya asignada a otra mesa, grupo o sala (`immutable_allocation`, de `guard_booking`);
  - podría recibir `invalid_room`, `invalid_group` o `invalid_duration` en datos que antes se aceptaban;
  - todo lo demás le seguiría funcionando hasta las puertas.
- **S20** solo afecta a clientes que escriben `tables` directamente; la web nueva no lo hace.
- **S21** solo afecta a clientes que escriben directamente o leen `tenants select('*')`: la web anterior y el Android anterior a #62/#65.

**Orden recomendado para que el hueco sea mínimo:**
1. Confirmar que la web desplegada es main 1c4d15a3 o posterior.
2. Abrir la ventana cuanto antes y ejecutar (b), S01–S19: **687 s (11,5 min) de acción y huellas; 1005 s para S01–S21 con las 13 suites tras cada paso** medidos en local, más la latencia de red.
3. Smoke de RUNBOOK §8 nada más terminar S19.
4. Puerta S20 en la misma ventana, con el smoke en verde.
5. Puerta S21 cuando el Android con #62/#65 esté en todos los dispositivos. Si no lo está, en otra ventana: hasta entonces la BD sigue con los grants clásicos, como hoy.

## g) Abortar y restaurar

**Abortar:** `Ctrl+C` solo entre pasos. Si se interrumpe en mitad de un `db push`, la migración está en su transacción y no deja cambios parciales. Mirar `$runDir\ventana.log` y `$runDir\estado.txt` antes de nada (RUNBOOK §6).

**Decidir:**
- con un paso aplicado y la huella post distinta, **revertir** ese paso (e);
- con el remoto en un estado no ensayado, o si hay que volver a antes de S10, **restaurar** la copia.

**Restaurar** (RUNBOOK §7.3 y §7.2, que son obligatorias). Desde Git Bash, porque `restaurar.sh` usa `read -s` para la contraseña:

```powershell
& 'C:\Program Files\Git\git-bash.exe'      # abre Git Bash; seguir RUNBOOK §7.3 pasos 1–7 en esa ventana
```

1. Verificar el hash de la copia.
2. Descifrarla en un directorio temporal fuera del repo; la clave solo se teclea.
3. `bash audit/runbook/restaurar.sh <copia.pgc> <dir de trabajo>`. Usa la lista filtrada: nunca `DROP SCHEMA public` y nunca los default privileges de `supabase_admin`. Hace foto de los default privileges antes y después y **para** si difieren.
4. Huella: `ventana.sh --execute-remote --fingerprint restaurada --run-dir $runDir` debe ser igual a la **pre de S01** (tabla de a.3).
5. Borrar la copia descifrada y la contraseña de la sesión, y cerrar la terminal.

Duración medida en local (base emulada con datos ficticios): **9 s de `restaurar.sh` más 1–2 min de huella, con la base emulada (copia de 72 KB)**. En remoto depende del tamaño de los datos y de la red.

## Ejecutado frente a revisado

- **Ejecutado (local, pila propia `p025rb`, base que emula el remoto):**
  - `--check` sobre main 1c4d15a3;
  - S01–S21 con huellas pre y post y las 13 suites tras cada paso;
  - reversión de S21 a S10 y reaplicación;
  - restauración con `pg_restore` filtrado y huella final = pre de S01;
  - ensayo negativo (N1–N6);
  - e2e PostgREST con JWT reales tras S21.
- **Revisado sin ejecutar:**
  - todos los comandos contra el remoto (`--execute-remote`, `--fingerprint previa`, `--revert`, `restaurar.sh` contra el remoto);
  - el paso a.4;
  - el descifrado de la copia real;
  - el despliegue de la web y la distribución del Android;
  - el análisis de (f), que sale de leer código y migraciones; requiere confirmar el commit desplegado de la web.
- **Lanzamiento desde PowerShell:** en el ensayo se lanzó desde Git Bash. Si `ventana.sh` responde «--execute-remote exige una terminal interactiva», abrir Git Bash (`& 'C:\Program Files\Git\git-bash.exe'`) y ejecutar los mismos comandos allí (RUNBOOK §5).
