# Runbook · ventana de despliegue de Supabase (P0 #25)

Proyecto remoto: `ssxurxarttjmgrvlpcfe`.

- **Guion:** `audit/runbook/ventana.sh`. Uno solo, idempotente y reanudable.
- **Restauración:** `audit/runbook/restaurar.sh`.
- **Huellas esperadas:** `audit/runbook/huellas-esperadas-B.txt` (plan B) y `huellas-esperadas-A.txt` (contingencia), generadas en el ensayo local.
- **Ensayo reproducible:** `audit/runbook/lab/ensayo-ventana.sh`.
- **Resultados del ensayo:** §9 de este documento y `audit/runbook/ensayo/*.log`.

> Nada de este runbook se ha ejecutado contra el remoto. Todo lo que aparece como «ejecutado» se hizo en una pila Supabase local propia (`p025rb`, puertos 47960–47970) con una base que emula el remoto. La copia cifrada real (`C:\Users\JUSTO\orca-backups\supabase-mesamanager-20261229`) no se ha abierto, ni descifrado, ni hasheado.

## 1. Orden exacto de versiones de la ventana

Hay dos planes. El guion los selecciona con `--plan A|B`; por defecto, B.

| Plan | Cuándo usarlo | Puerta |
|---|---|---|
| **B (objetivo)** | main **ae278559** (#53, #54, #55, #59, #62, #63 y #73 integradas) **+ #77** (`ui_delete_waiter` solo borra personal inactivo, en la migración nueva 20261230050000; devuelve 20261230030000 a su versión de 16dcf089). #77 se integra antes de la ventana: todo sale de `supabase/migrations` y `supabase/rollbacks` de main | S20 y S21 |
| **A (contingencia)** | main 64b2406, anterior a #53–#55. Ya no aplica a main; solo si se revirtieran #54/#55 antes de la ventana | S16 |

S01–S15 son idénticos en los dos planes, con las mismas huellas.

**Puertas del plan B** (🔒; el guion se detiene en ellas y pide una frase escrita):
- **S20, revoke_tables_write (20261216010000):** solo con la **web nueva** desplegada y verificada en producción. Frase: «REVOCAR ESCRITURA DE MESAS».
- **S21, revoke de escrituras clásicas y del SELECT de secretos de `tenants` (20261230040000):** solo con la **web nueva y el Android de #62** desplegados (Android distribuido a todos los dispositivos). Frase: «REVOCAR ESCRITURAS DIRECTAS». Una web anterior dejaría de cargar Ajustes (`tenants select('*')`) y de guardar ajustes, personal, plano e importador.

Todos los demás pasos se aplican sin puerta. S18 (#62) y S19 (#77) no retiran nada y son compatibles con los clientes anteriores.

| Paso | Versión | Origen | Qué hace | Reversión |
|---|---|---|---|---|
| S01 | (9 versiones) | remoto | `migration repair --status applied` de 20260710120000, 20260715000000, 20260715100000, 20260715200000, 20260715300000, 20260822000000, 20260822010000, 20260822020000 y 20261211000000. El esquema ya las contiene; solo faltaba registrarlas | `migration repair --status reverted` de las 9 |
| S02 | 20261215121301 | main (#42) | Marcador: ya registrado en el remoto; solo se comprueban el registro y el hash | no aplica |
| S03 | 20260831000000 | main | `tenants.gemini_api_key` | restaurar (§7) |
| S04 | 20261215000000 | main | service_read | restaurar (§7) |
| S05 | 20261215010000 | main | reservation_transitions | restaurar (§7) |
| S06 | 20261216000000 | main | ui_set_table_status | restaurar (§7) |
| S07 | 20261216100000 | main | web_form_read_grants | restaurar (§7) |
| S08 | 20261217000000 | main | ui_settings | restaurar (§7) |
| S09 | 20261217010000 | main | ui_settings parcial | restaurar (§7) |
| S10 | 20261229000000 | main (#30) | aislamiento entre restaurantes | `supabase/rollbacks/20261229000000_…down.sql` |
| S11 | 20261229020000 | main (#35) | grants para unir mesas | `supabase/rollbacks/20261229020000_…down.sql` |
| S12 | 20261229030000 | main (#37) | service_role con DML explícito | `supabase/rollbacks/20261229030000_…down.sql` |
| S13 | 20261229100000 | main (#43) | RPC del editor del plano | `supabase/rollbacks/20261229100000_…down.sql` |
| S14 | 20261229120000 | main (#49) | `ui_update_reservation` (editar por RPC) | `supabase/rollbacks/20261229120000_…down.sql` |
| S15 | 20261229130000 | main (#50) | `ui_delete_reservation` (borrar por RPC) | `supabase/rollbacks/20261229130000_…down.sql` |
| **Plan A** · S16 🔒 | 20261216010000 | main | **revoke_tables_write**: **solo** con la web nueva desplegada y verificada. Paso con puerta | `audit/runbook/rollbacks/20261216010000_…down.sql` |
| **Plan B** · S16 | **20261230010000** | main (#54, sustituye a #46, #21 y #32) | asignaciones físicas (`assigned_tables`), claves idempotentes y `guard_booking` con marca de reasignación. Amplía `ui_update_reservation`, la única RPC de edición | `supabase/rollbacks/20261230010000_…down.sql`, la versión **repetible** de #59 (issue 58), ya en main |
| **Plan B** · S17 | **20261230020000** | main (#55, sustituye a #51) | `ui_create_reservation`: sala, mesas y grupo del restaurante (cierre del P1); `table_ids` | `supabase/rollbacks/20261230020000_…down.sql` |
| **Plan B** · S18 | **20261230030000** | main (#62) | RPC `ui_save_room`, `ui_delete_room`, `ui_save_table_type`, `ui_save_shift`, `ui_delete_shift`, `ui_upsert_waiter`, `ui_delete_waiter` y `ui_update_tenant_integrations` para ajustes, personal, plano e importador, todas solo owner/manager (el camarero, solo lectura). Da a authenticated SELECT por columnas en `tenants` salvo los secretos (H2). **No retira nada**: la web y el Android anteriores siguen funcionando | `supabase/rollbacks/20261230030000_…down.sql` |
| **Plan B** · S19 | **20261230050000** | **#77** | `ui_delete_waiter` (`CREATE OR REPLACE`) solo borra personal **inactivo**: comprueba primero rol y restaurante (42501) y con un activo da 409 `waiter_active`. Versión posterior a 0400 para que `supabase migration up` la aplique en bases ya migradas; en la ventana va **antes de las puertas** porque no retira nada | `supabase/rollbacks/20261230050000_…down.sql` (devuelve la función de S18 exacta) |
| **Plan B** · S20 🔒 | 20261216010000 | main | **revoke_tables_write**, con la misma puerta que S16 del plan A | `audit/runbook/rollbacks/20261216010000_…down.sql` |
| **Plan B** · S21 🔒 | **20261230040000** | main (#63) | **revoke de escrituras directas de authenticated** (§9.4): quita INSERT/UPDATE/DELETE (y TRUNCATE, REFERENCES, TRIGGER, MAINTAIN) en todas las tablas de public, salvo lo de #35, y la escritura en los privilegios por defecto; retira también el SELECT de tabla de `tenants` a authenticated y anon, así que `smtp_pass`, `stripe_secret_key`, `gemini_api_key` y los tokens de Google dejan de ser legibles desde el cliente (H2). Puerta propia: **solo** con la web **y** el Android de #62 desplegados | `supabase/rollbacks/20261230040000_…down.sql` (instantánea de ACL de tabla, columna y por defecto: reversión exacta) |

#53 (sustituye a #45/#19) no añade migraciones.

Excluidas: el guion las ignora con aviso y nunca las copia ni las aplica.

| Fichero | Motivo |
|---|---|
| `20261229010000_ui_create_reservation_overlap.sql` | #32, cerrada en favor de #54 |
| `20261216000000_reservation_checkout.sql` | #14, colisión de versión con main |
| `20261218000000_reservation_commitments.sql` | versión antigua de #21 |
| `20261229040000_reservation_commitments.sql` | versión de #46, cerrada; ahora es la 20261230010000 de #54 |
| `20261229050000_ui_create_reservation_tables.sql` | versión de #51, cerrada; ahora es la 20261230020000 de #55 |

Cualquier otro fichero de `supabase/migrations` que no esté en el plan ni entre las versiones ya registradas o reparadas **se rechaza**, y el guion para. En el plan A, por ejemplo, la 20261230010000 se rechaza: hay que usar el plan B.

### 1.1 Colisiones de versión y su resolución

Revisé main (ae278559) y las PR abiertas con cambios en `supabase/migrations`: #14 y #77. #60, #61, #62, #63, #65 y #73 ya están en main; #73 editó 20261230030000 y #77 lo deshace, moviendo el cambio a 20261230050000.

| Versión | Conflicto | Resolución |
|---|---|---|
| 20261216000000 | #14 `reservation_checkout` y main `ui_set_table_status`: **la misma versión** | #14 no entra en la ventana. Propuesta: renombrarla a **20261230000000**. La primera propuesta, 20261229120000, la ocupa ahora #49. El parche está en `audit/runbook/parches/pr14-renombrar-migracion.patch`: aplica limpio sobre d566a77 y actualiza `AND-004.md`, `scripts/and004-db.cjs` y `scripts/and004-postgres.ps1`. **No se ha tocado la rama de #14.** |
| 20261218000000 → 20261229040000 → **20261230010000** | #21/#46 quedaba antes de #49/#50, pero tiene que ir después porque amplía `ui_update_reservation` | Renombrada en la PR nueva #54. Las ramas de #21 y #46 no se han tocado |
| 20261229050000 → **20261230020000** | #51 tiene que ir detrás de #54 | Renombrada en la PR nueva #55 |
| 20261229010000 | #32 | Cerrada en favor de #54 y excluida en el guion |
| 20261216010000 | revoke_tables_write está en main con una versión antigua, pero en el remoto se aplica la última, fuera del orden de versiones | No se renombra: ya está integrada y aplicada en otros entornos. En bases nuevas se aplica pronto, lo cual es correcto porque el editor usa RPC (#43). La CLI lo admite con `--include-all` |
| 20261230030000 / 20261230040000 | La primera propuesta para la revoke era 20261230030000, pero las RPC de #62 tienen que ir antes | Las RPC son 20261230030000 (#62) y la revoke 20261230040000 (#63). No colisionan con main ea248d2 ni con las PR abiertas (#14, #60 y #61; las dos últimas no traen migraciones) |
| 20261229030000, 20261229100000, 20261229120000, 20261229130000 | ninguno | — |

## 2. Prerrequisitos

1. **Elegir el plan:**
   - **plan B:** main con #77 integrada (ae278559 + 4da91f1, o posterior sin más cambios en `supabase/migrations`). `--check` lo comprueba: sin #77, S18 da «HASH DISTINTO» (la 0300 editada por #73) y falta S19. Antes de abrir S20, la web nueva desplegada; antes de abrir S21, la web **y** el Android de #62 desplegados (Android distribuido a todos los dispositivos);
   - **plan A:** solo main 64b2406.

   El día de la ventana, `supabase/migrations` de main debe contener **exactamente** los ficheros ensayados para ese plan, con el mismo hash. `ventana.sh --check --plan <A|B>` lo comprueba. Si alguna PR cambia su migración tras el ensayo, el hash no coincide y **hay que reensayar** (§10).
2. **Copia cifrada previa a la ventana** hecha por el Líder Técnico, con su SHA-256 anotado fuera del repositorio. Formato recomendado: `pg_dump -Fc -n public -n app_private -n reservation_internal -n supabase_migrations`. Si la copia existente tiene otro formato (por ejemplo, el SQL de `supabase db dump`), ver §7.4. Comprobar además que el plan del proyecto tiene PITR o copia diaria reciente en el panel.
3. **Puesto del operador:**
   - Git Bash;
   - Supabase CLI **2.108** (la ensayada) autenticada con `supabase login`;
   - Docker en marcha (la CLI lanza `pg_dump` en contenedor);
   - cliente PostgreSQL ≥ 17 (`psql`, `pg_restore`) solo para la restauración;
   - checkout limpio de main en el commit que se despliega.
4. **Calibración de la huella de partida** (muy recomendable, de solo lectura y con autorización): `supabase db dump --linked -s public,app_private,reservation_internal` del remoto. Con ese volcado se reconstruye la base emulada (§10) y se regeneran las huellas esperadas. Si no se hace, es probable que el guion **pare en la huella pre de S01**: la emulación local se basa en el inventario, por ejemplo en el default de `waiters.assigned_tables`. Esa parada no cambia nada, pero aborta la ventana.

## 3. Aprobaciones

| Quién | Qué aprueba | Cuándo |
|---|---|---|
| Fundador | **Ejecución en remoto** (`--execute-remote`) y el horario de la ventana | Antes de abrir la ventana |
| QA | Plan B: #62 y #63 aprobadas (44a5f4b y 5537d25) e integradas con #53, #54, #55, #59 y #73. **#77** (4da91f1) aprobada e integrada | #77 antes de la ventana |
| Líder Técnico | **Lanza la ventana** tras el QA de #43 y elige el plan (A o B); custodia la clave de la copia cifrada | Al abrir la ventana |
| Líder Técnico + web | Abrir la **puerta S20** (revoke_tables_write; S16 en el plan A): solo con la web nueva desplegada y verificada en producción | Al final, en la misma ventana o en otra |
| Líder Técnico + web + Android | Abrir la **puerta S21** (revoke de escrituras de authenticated): solo con la web **y** el Android de #62 desplegados y verificados (ajustes, personal, plano e importador) | Tras S20; puede ir en otra ventana (`--until S20`) |

## 4. Cómo se ejecuta

Desde la raíz del repositorio, en Git Bash:

```bash
# 0) Solo lectura local: herramientas, plan, hashes, excluidas, huellas esperadas. No conecta a nada.
bash audit/runbook/ventana.sh --check --plan B      # o --plan A (contingencia)

# 1) Ventana real (lo lanza el Líder Técnico con la aprobación del fundador)
export VENTANA_CONFIRMAR_REMOTO=ssxurxarttjmgrvlpcfe
export VENTANA_COPIA='<ruta de la copia cifrada>'        # se calcula su sha256; no se descifra
export VENTANA_COPIA_SHA256='<sha256 que da el Líder Técnico>'
bash audit/runbook/ventana.sh --execute-remote --plan B --run-dir "$TEMP/ventana-p025-$(date +%Y%m%d)"
#    -> pide teclear el project_ref y «EJECUTAR VENTANA»
#    -> hace supabase link en un directorio temporal FUERA del repo; si pide la contraseña de la BD, solo se teclea
#    -> plan B: aplica S01–S19 y se detiene en la puerta S20 sin cambios (plan A: S01–S15 y puerta S16)

# 2) Puertas, solo con los clientes nuevos desplegados y verificados
export VENTANA_CONFIRMAR_REVOKE=si
bash audit/runbook/ventana.sh --execute-remote --plan B --include-revoke --until S20 --run-dir <el mismo run-dir>
#    -> reanuda: salta lo registrado, valida con la huella pre de S20 y pide «REVOCAR ESCRITURA DE MESAS» (web nueva)
bash audit/runbook/ventana.sh --execute-remote --plan B --include-revoke --run-dir <el mismo run-dir>
#    -> S21: pide «REVOCAR ESCRITURAS DIRECTAS» (web Y Android de #62 desplegados)
```

Qué hace el guion en cada paso:
1. Calcula la **huella pre** y la compara con la esperada; si no coincide, **para**.
2. Aplica el paso:
   - `repair` en S01;
   - comprobación en S02;
   - `supabase db push --include-all` en el resto. El directorio temporal contiene solo las versiones ya registradas más la del paso, así que la CLI aplica **exactamente** esa migración en su propia transacción y la registra.
3. Calcula la **huella post** y la compara con la esperada; si no coincide, **para**.
4. Anota en el registro, con marcas de tiempo, `estado.txt` y los tiempos.

La huella se calcula sobre `supabase db dump -s public,app_private,reservation_internal`, lo que funciona igual en local (`--db-url`) y en remoto (`--linked`) sin credenciales en ficheros, más el historial de `supabase migration list`. Componentes:

| Componente | Qué incluye |
|---|---|
| `acl` | GRANT, REVOKE y ALTER DEFAULT PRIVILEGES |
| `policies` | CREATE POLICY y RLS |
| `functions` | texto completo de las funciones |
| `secdef` | cabeceras de las funciones SECURITY DEFINER, con su search_path |
| `columns` | CREATE TABLE, defaults y restricciones |
| `triggers` | disparadores |
| `schemas` | esquemas |
| `history` | historial de migraciones |

Quedan fuera de la huella las tablas `app_private.*_snapshot_reverted` que dejan los rollbacks de #30, #35 y #37. Son archivo de datos, sin grants ni políticas. Sin esta exclusión, tras revertir y reaplicar la huella nunca volvería a la ensayada. Por el mismo motivo se normaliza el sufijo numérico de los nombres de clave primaria (`_pkey1` → `_pkey`).

El guion no reintenta ni avanza tras un fallo, y es reanudable: un paso ya registrado en el historial se salta, y su resultado se valida con la huella **pre** del siguiente paso pendiente (o, si no queda ninguno, comparando el estado actual con la huella post del último paso). Tras una reversión ensayada, la huella pre de un paso se acepta también si coincide con su huella «rev». El registro (`ventana.log`) no contiene secretos: no hay URL con contraseña, y la salida de la CLI pasa por un filtro de URL, JWT y claves.

## 5. Tiempos (ensayo local)

Ver §9.

En remoto hay que sumar la latencia: cada llamada a la CLI es un viaje de red, y hay unas 4 por paso más 2 volcados de esquema. Estimación de la ventana:

| Tramo | Duración |
|---|---|
| Plan A, S01–S15 | **25–40 min** |
| Plan B, S01–S19 | **30–45 min** |
| Puertas: S16 en A; S20 y S21 en B | 3–5 min cada una, aparte |
| Cambios de esquema efectivos | < 1 min en total |

## 6. Si el guion para

1. **No relanzar a ciegas ni editar nada.** Leer las últimas líneas de `ventana.log` y `estado.txt` en el `--run-dir`.
2. **Según el tipo de parada:**

   | Tipo de parada | Qué significa | Qué hacer |
   |---|---|---|
   | Huella **pre** distinta | El destino no está como se ensayó, y el paso no se ha ejecutado | Comparar el `dump_<paso>_pre.sql` con el ensayo. Si la diferencia es esperada (calibración pendiente), recalibrar (§10) y reensayar. Si no, escalar al Líder Técnico |
   | Fallo de `db push`, `repair` o `link` | La migración falló **dentro de su transacción**: no hay cambios parciales ni registro | Leer `push_<paso>.out`, corregir la causa fuera de la ventana y reensayar |
   | Huella **post** distinta | El paso se aplicó y quedó registrado, pero el resultado no es el ensayado | Decidir con el Líder Técnico entre revertir el paso (§7.1) o restaurar (§7.3) |
   | Puerta (S16 en A; S20 o S21 en B) | No es un error | Fin normal hasta desplegar la web nueva (S20) o la web y el Android de #62 (S21) |

3. **Reanudar:** se relanza el mismo comando con el mismo `--run-dir`.

## 7. Reversión y restauración

### 7.1 Reversión por paso (con script)

```bash
bash audit/runbook/ventana.sh --execute-remote --revert S15 --run-dir <run-dir>   # mismas confirmaciones
```

Cómo funciona:
- La CLI no ejecuta SQL suelto, así que el guion aplica el script de reversión como **migración temporal** (versión `20991231hhmmss`) y después desregistra esa temporal y la versión revertida (`repair --status reverted`).
- Después comprueba que la huella vuelve a la **pre** del paso, o a la «rev» ensayada si es distinta.
- Hay que revertir **en orden inverso**:
  - plan B: S21 → S20 → S19 → S18 → S17 → S16 → S15 → … → S10;
  - plan A: S16 → S15 → … → S10.

Particularidades:
- **S10–S12 (#30, #35, #37):** sus rollbacks dejan en `app_private` las tablas `*_snapshot_reverted`, fuera de la huella (§4). Es el comportamiento aceptado (F5).
- **S13 (#43):** sin estos RPC y con la puerta aplicada, la web nueva no puede editar el plano. Hay que revertir antes la puerta o volver a la web anterior.
- **S14 y S15 (#49, #50):** los clientes de main editan y borran solo por estas RPC. Revertirlas deja la web y Android sin editar ni borrar reservas. Solo con los clientes anteriores.
- **Plan B · S16 (#54):**
  - el rollback archiva `assigned_tables`, `assigned_capacity` y las claves de petición en el esquema `rollback_archive`;
  - es **repetible** (issue 58, #59): cada ejecución archiva en tablas con sufijo de fecha y hora (`alloc_<AAAAMMDD_HHMMSS_US>`, `requests_<…>`), aunque ya existan archivos de una reversión anterior. Ensayado dos veces seguidas con reaplicación (§9.2);
  - quita `guard_booking` y `guard_membership`;
  - vuelve a las funciones de main, incluida la `ui_update_reservation` de #49.

  Los clientes de main siguen funcionando: envían `request_id`, que el servidor anterior ignora. Antes hay que revertir S17.
- **Plan B · S17 (#55):** vuelve al `create_ui` de #54 y se pierde la validación de sala, mesas y grupo (vuelve el P1). Con varias mesas, el Android de #55 envía también `expected_table_ids`, y #54 agrupa por esa lista.
- **Plan B · S18 (#62):** quita las RPC. Antes hay que revertir S21 y S19: sin RPC y sin grants clásicos, la web y el Android de #62 no pueden guardar ajustes, personal, plano ni importador. Con los grants clásicos devueltos, los clientes anteriores vuelven a funcionar.
- **Plan B · S19 (#77):** devuelve `ui_delete_waiter` de S18 (vuelve a borrar personal activo). Idempotente; sin efecto si S18 ya está revertida.
- **Puerta S20 (S16 en A):** reabre la escritura directa de mesas. Solo en emergencia.
- **Puerta S21 (#63):** devuelve a `authenticated`, desde la instantánea, **exactamente** los privilegios que retiró: de tabla, por columna y por defecto, incluido el SELECT de tabla de `tenants` de authenticated y anon (vuelven a ser legibles los secretos). Reabre la escritura directa clásica. Solo en emergencia (por ejemplo, un cliente antiguo que no se puede actualizar a tiempo). Es repetible: la instantánea queda como `*_snapshot_reverted`, fuera de la huella.
- **S01:** `supabase migration repair --status reverted <las 9>` (solo historial). **S02:** nada.
- **S03–S09:** no tienen script. Se vuelve atrás restaurando la copia (§7.3).

### 7.2 Reglas obligatorias de restauración (F4)

- **Nunca `DROP SCHEMA public`**, ni `pg_restore --clean` sobre el esquema, ni recrearlo de ninguna otra forma. Se perderían los *default privileges* de `supabase_admin` (en el ensayo fueron 48 entradas), que el rol `postgres` no puede recrear; en el remoto solo podría reponerlos el soporte de Supabase.
- `pg_restore` **solo con la lista filtrada**: sin `SCHEMA - public`, sin su ACL ni su comentario, y sin las entradas `DEFAULT ACL … supabase_admin`.
- **Foto de los default privileges de `supabase_admin` antes y después.** Si difieren o salen vacíos: **parar y escalar**.

`restaurar.sh` aplica las tres reglas.

### 7.3 Restauración completa desde la copia cifrada

1. **Pedir la clave al Líder Técnico** por un canal efímero (voz o gestor de contraseñas compartido). **No** escribirla en el chat, en ficheros, en el historial de la shell ni en variables persistentes. Introducirla solo en el prompt del programa de descifrado, que debe leerla por terminal y no como argumento.
2. Verificar el hash de la copia cifrada:
   ```bash
   sha256sum '<copia cifrada>'
   ```
   Compararlo con el que da el Líder Técnico.
3. Descifrar en un directorio temporal **fuera del repo**, con `umask 077`, y con la herramienta que indique el Líder Técnico (gpg, age u openssl, según cómo se cifró). En el ensayo se usó `openssl enc -d -aes-256-cbc -pbkdf2 -pass env:…` con una clave efímera generada en memoria.
4. Conectar sin contraseña en ficheros:
   ```bash
   export PGHOST=db.ssxurxarttjmgrvlpcfe.supabase.co PGPORT=5432 PGUSER=postgres PGDATABASE=postgres PGSSLMODE=require
   read -rs PGPASSWORD; export PGPASSWORD   # se teclea; al terminar: unset PGPASSWORD
   ```
   Si la red no admite IPv6, usar la conexión directa o el pooler en modo sesión que indique el panel.
5. Ejecutar la restauración:
   ```bash
   bash audit/runbook/restaurar.sh <copia.pgc> <directorio de trabajo fuera del repo>
   ```
   Hace la foto de los default privileges, vacía `public` objeto a objeto y borra `app_private`, `reservation_internal`, `rollback_archive` y `supabase_migrations`. Después aplica `pg_restore` con la lista filtrada y vuelve a comprobar los default privileges.
6. Comprobar la huella. Debe ser igual a la huella **pre de S01** de este run:
   ```bash
   bash audit/runbook/ventana.sh --execute-remote --fingerprint restaurada --run-dir <run-dir>
   ```
7. **Limpieza:**
   - borrar (`shred -u` o `rm`) la copia descifrada;
   - `unset PGPASSWORD`;
   - cerrar la terminal.

En el ensayo local la restauración se hizo con una **copia propia ficticia** (§9.4).

### 7.4 Si la copia no es un pg_dump custom

Si la copia es el SQL de `supabase db dump` (`roles.sql`, `schema.sql`, `data.sql`):
1. Antes de usarla con `psql`, quitar `DROP SCHEMA`, `CREATE SCHEMA "public"` y las líneas `ALTER DEFAULT PRIVILEGES FOR ROLE "supabase_admin"`.
2. Mantener la foto de los default privileges antes y después.

Este camino **no se ha ensayado**. Confirmar el formato con el Líder Técnico antes de la ventana.

## 8. Comprobaciones tras la ventana

- `supabase migration list --linked`: local y remoto coinciden en todas las versiones del plan.
- Smoke HTTP con usuarios de prueba: login, plano, unir mesas, alta y edición de reserva, Ajustes, formulario público. Es lo mismo que `audit/lab/deploy-rehearsal/clientes-main.mjs`, ejecutado contra producción solo con datos de prueba autorizados.
- **No ejecutar las suites SQL contra producción:** crean datos y consumen secuencias.
- **Grants de authenticated y anon** (solo lectura). Tras S21, `authenticated` solo debe conservar SELECT, más INSERT/DELETE en `table_groups` e INSERT en `table_group_members` (#35); en `tenants`, solo SELECT por columnas sin los secretos; `anon`, nada. Ver §9.4:
  ```sql
  select c.relname, a.grantee::regrole, string_agg(a.privilege_type, ',' order by a.privilege_type)
  from pg_class c, aclexplode(c.relacl) a
  where c.relnamespace = 'public'::regnamespace and a.grantee in ('anon'::regrole, 'authenticated'::regrole)
  group by 1, 2 order by 1, 2;
  ```
- **Secretos de tenants** (solo lectura, plan B tras S21): debe dar 0 filas.
  ```sql
  select r, col from unnest(array['authenticated','anon']) r,
    unnest(array['smtp_pass','stripe_secret_key','gemini_api_key','google_access_token','google_refresh_token']) col
  where has_column_privilege(r, 'public.tenants', col, 'SELECT');
  ```

## 9. Resultados del ensayo local

**Entorno del ensayo:**
- pila Supabase local propia `p025rb` (puertos 47960–47970), CLI 2.108, en Windows con Git Bash;
- base que emula el remoto (`lab/emular-remoto.sh`): migraciones de main hasta 20261211000000, salvo 20260831000000, más `00_emular_remoto.sql` (grants clásicos e historial de 8 versiones), con datos ficticios;
- huellas esperadas grabadas en esta misma pila.

El equipo estaba muy cargado durante el ensayo: había otras pilas y compilaciones Android en paralelo. Los tiempos son una cota alta. Logs: `audit/runbook/ensayo/`.

### 9.1 Plan A (main 64b2406), 30-12-2026

**Avance completo con huellas** (fase `verificar`, desde la base emulada):
- todas las huellas pre y post coinciden con las esperadas;
- tras cada paso se ejecutaron las 10 suites SQL de main;
- duración: **767 s** (12,8 min), incluidas las suites. La grabación sin suites duró 978 s, con la máquina más cargada.

| Paso | Acción | Huellas (pre+post) | Huella post (recuentos acl/policies/functions/secdef/columns/triggers/schemas/history) | Suites tras el paso |
|---|---|---|---|---|
| S01 | 18.1 s | 24.6 s | 77/36/7/5/45/7/1/17 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S03 | 19.2 s | 19.1 s | 77/36/7/5/45/7/1/18 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S04 | 14.7 s | 18.6 s | 77/36/7/5/45/7/1/19 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S05 | 15.0 s | 18.7 s | 80/36/8/6/45/7/1/20 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S06 | 15.6 s | 25.9 s | 83/36/9/7/45/7/1/21 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S07 | 15.9 s | 23.0 s | 83/36/9/7/45/7/1/22 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S08 | 14.8 s | 27.7 s | 103/36/16/14/45/7/1/23 | 0/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S09 | 20.5 s | 17.5 s | 103/36/16/14/45/7/1/24 | 1/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, update_reservation, web_form_read |
| S10 | 20.7 s | 22.1 s | 94/34/21/15/47/7/2/25 | 2/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S11 | 21.2 s | 17.6 s | 94/34/21/15/49/7/2/26 | 2/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S12 | 23.0 s | 17.6 s | 94/34/21/15/51/7/2/27 | 2/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S13 | 17.9 s | 17.5 s | 104/34/25/18/51/7/2/28 | 2/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S14 | 27.5 s | 17.5 s | 107/34/26/19/51/7/2/29 | 3/10 OK; fallan: floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S15 | 22.8 s | 29.1 s | 110/34/27/20/51/7/2/30 | 4/10 OK; fallan: floor_editor, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S16 | 24.0 s | 19.0 s | 110/32/27/20/51/7/2/31 | 6/10 OK; fallan: service_read, service_role_grants, table_groups_grants, web_form_read |

Que las suites fallen en los primeros pasos es lo esperado: prueban funciones que aún no existen. Al final de la ventana pasan 6 de 10. Las 4 que fallan lo hacen por el **hallazgo §9.4**: los grants clásicos del remoto. No es un fallo de ningún paso.

**Reversión de cada paso con script** (S16 → S10, 9 min en total, unos 75 s por paso, incluida la comprobación):
- la huella vuelve a la esperada en los 7 pasos;
- S11–S16: rev = pre;
- S10: rev ≠ pre, como se espera. El rollback de #30 deja el esquema `app_private` (schemas 1→2) y su ACL (+1). Está documentado en §7.1 y grabado como «rev».

**Reaplicación tras revertir** (reanudación):
- S01–S09 se saltan porque ya están registrados;
- la huella pre de S10 se acepta como su «rev»;
- S10–S16 se reaplican con huella post = esperada en todos, en **321 s**.

**Restauración:** copia propia ficticia de la base emulada con datos ficticios.
- **Copia:** `pg_dump -Fc` cifrado con `openssl enc -aes-256-cbc -pbkdf2` y una clave efímera en memoria; 72 KB. Su SHA-256 se comprueba en el paso 0 con `VENTANA_COPIA`.
- **Ventana completa** con la puerta abierta: 690 s. Punto de partida comprobado: huella post de S16.
- **Restauración** (`restaurar.sh`):
  - descifrado con `umask 077` fuera del repo;
  - foto de los default privileges de `supabase_admin`: 48 entradas;
  - lista filtrada: 134 de 140 entradas;
  - `pg_restore` OK en 1,7 s;
  - default privileges **intactos** (48).
  - Total: 4 s.
- **Resultado:** **huella restaurada = huella pre de S01** en los 8 componentes. Los datos ficticios quedan igual: 1 restaurante, 2 mesas, 2 reservas y 1 camarero.
- La copia descifrada se borró al terminar.

**Ensayo negativo:**

| Caso | Qué se fuerza | Resultado |
|---|---|---|
| N1 | Fallo SQL inyectado en S11 (`SELECT 1/0` al final de la migración) | **Para** con código 3: «db push … falló». No intenta S12; 20261229020000 y 030000 quedan sin registrar (0) |
| N2 | `GRANT INSERT ON tenants TO anon` a mano antes de reanudar | **Para** en la huella pre de S11 («DISTINTA»), sin ejecutar nada |
| N3 | Avance sin `--include-revoke` | Se detiene en la **puerta S16** con código 0 y sin cambios; 20261216010000 sin registrar |
| N4 | Carpeta con la migración de #32, la de #21 antigua, la de #46 y una intrusa | Las dos primeras aparecen como EXCLUIDA; 20261229040000 y la intrusa como **RECHAZADA**; **para** en el paso 0 |
| N5 | Migración del plan modificada | «HASH DISTINTO … reensayar» y **para** en el paso 0 |
| N6 | S01 revertido solo con la CLI (`repair --status reverted` de las 9) | La huella vuelve exactamente a la pre de S01 |

### 9.2 Plan B final (main ae278559 + #77 4da91f1), 30-12-2026

Ensayo del 30-12-2026, en la pila `p025rb` con la base que emula el remoto, sin ramas.
- **Carpeta de migraciones:** 36 migraciones, montadas con `lab/preparar-release.sh` desde `supabase/migrations` de main. El reensayo se lanzó con `MAIN_REF=4da91f1` (#77), cuyos árboles git de `supabase/migrations`, `supabase/rollbacks` y `supabase/tests` son **idénticos** a los de main **1c4d15a3**: `d0c928aa…`, `b05a18dd…` y `a971bce4…`.
- **`--check --plan B` sobre main 1c4d15a3:** rc 0. S02–S21 coinciden con `HASHES` y no hay nada RECHAZADO.
- **Rechazos de `--check`:** main 16dcf089 sin #77 para con «HASH DISTINTO» en S18 (la 0300 editada por #73) y falta S19. Una migración intrusa da RECHAZADA y PARADA.
- **Suites:** las 13 de main (`supabase/tests/*.sql`). `security_fingerprint.sql` no es una suite: es la consulta de huella de seguridad.

**Grabación** (fase `grabar`):
- avance S01–S21: **1294 s**;
- reversiones S21 → S10: S11–S21 rev = pre, y S10 rev ≠ pre, como se espera (§7.1). Son 34–53 s por paso y 934 s en total;
- `huellas-esperadas-B.txt`: 432 líneas. S01–S17 son idénticas a las del ensayo anterior.

**Avance completo con huellas** (fase `verificar`, desde la base emulada):
- todas las huellas pre y post coinciden con las esperadas;
- tras cada paso se ejecutaron las 13 suites;
- duración: **1005 s** con las suites;
- solo acción y huellas: S01–S19 **687 s**, S20 37 s y S21 38 s.

| Paso | Acción | Huellas (pre+post) | Huella post (acl/policies/functions/secdef/columns/triggers/schemas/history) | Suites tras el paso |
|---|---|---|---|---|
| S01 | 11.9 s | 17.0 s | 77/36/7/5/45/7/1/17 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S03 | 12.9 s | 16.6 s | 77/36/7/5/45/7/1/18 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S04 | 13.0 s | 16.8 s | 77/36/7/5/45/7/1/19 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S05 | 13.2 s | 23.8 s | 80/36/8/6/45/7/1/20 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S06 | 14.3 s | 17.1 s | 83/36/9/7/45/7/1/21 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S07 | 24.9 s | 17.3 s | 83/36/9/7/45/7/1/22 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S08 | 15.0 s | 17.7 s | 103/36/16/14/45/7/1/23 | 0/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S09 | 14.8 s | 21.0 s | 103/36/16/14/45/7/1/24 | 1/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, tenant_isolation, update_reservation, web_form_read |
| S10 | 16.3 s | 16.7 s | 94/34/21/15/47/7/2/25 | 2/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, update_reservation, web_form_read |
| S11 | 16.4 s | 16.8 s | 94/34/21/15/49/7/2/26 | 2/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, update_reservation, web_form_read |
| S12 | 16.8 s | 16.6 s | 94/34/21/15/51/7/2/27 | 2/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, update_reservation, web_form_read |
| S13 | 22.0 s | 17.2 s | 104/34/25/18/51/7/2/28 | 2/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, update_reservation, web_form_read |
| S14 | 22.6 s | 18.2 s | 107/34/26/19/51/7/2/29 | 3/13 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S15 | 32.7 s | 17.3 s | 110/34/27/20/51/7/2/30 | 4/13 OK; fallan: commitments, create_reservation_tables, floor_editor, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S16 | 17.9 s | 21.9 s | 119/34/34/25/55/10/3/31 | 5/13 OK; fallan: create_reservation_tables, floor_editor, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S17 | 18.8 s | 31.7 s | 119/34/34/25/55/10/3/32 | 6/13 OK; fallan: floor_editor, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S18 | 24.5 s | 21.7 s | 175/34/44/33/55/10/3/33 | 6/13 OK; fallan: floor_editor, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S19 | 32.6 s | 21.3 s | 175/34/44/33/55/10/3/34 | 6/13 OK; fallan: floor_editor, service_read, service_role_grants, settings_write_rpcs, table_groups_grants, table_status, web_form_read |
| S20 | 19.9 s | 17.3 s | 175/32/44/33/55/10/3/35 | 8/13 OK; fallan: service_read, service_role_grants, settings_write_rpcs, table_groups_grants, web_form_read |
| S21 | 20.3 s | 17.7 s | 174/32/44/33/57/10/3/36 | 13/13 OK |

Tras S21 pasan **13/13**. Antes de S20 y S21 fallan `floor_editor`, `service_read`, `service_role_grants`, `settings_write_rpcs`, `table_groups_grants`, `table_status` y `web_form_read`. Es lo esperado: comprueban que las escrituras directas clásicas ya no existen, y eso solo es cierto tras las puertas (§9.4). No es un fallo de ningún paso.

**Reversión de cada paso con script** (S21 → S10, fase `verificar`, unos 16 min):
- la huella rev coincide con la esperada en los 12 pasos;
- S11–S21: rev = pre;
- S10: rev ≠ pre, como se espera (§7.1);
- tras las reversiones, las suites fallan como antes de la ventana, que es lo esperado.

**Reaplicación** de S10–S21 con las puertas abiertas: las 12 huellas post coinciden con las esperadas, en **536 s**.

**e2e PostgREST con JWT reales** contra la API de la pila tras S21 (`supabase/tests/e2e/settings_writes_e2e.mjs`): **73/73 PASS**: ajustes, personal (H6 y `waiter_active`), plano, importador, secretos de `tenants` (H2) y escrituras directas rechazadas.

**Restauración** (fase `restaurar`). Base emulada con datos ficticios → copia cifrada ficticia (72 KB) → ventana completa S01–S21 (1303 s) → restauración:
- punto de partida comprobado: huella post de S21;
- `restaurar.sh`: 9 s en total:
  - lista filtrada de 134 entradas de 140;
  - `pg_restore` en 1,9 s;
  - default privileges de `supabase_admin` intactos (48 entradas);
- privilegios por defecto de `postgres` en public = los de antes de la ventana (48 entradas);
- **huella restaurada = pre de S01**. Los datos ficticios quedan igual: 1 restaurante, 2 mesas, 2 reservas y 1 camarero.

**Ensayo negativo:**

| Caso | Prueba | Resultado |
|---|---|---|
| N1 | Avanzar hasta S10 y forzar un fallo SQL en S11 | Código 3. S12 no se intenta y 20261229020000/030000 no quedan registradas |
| N2 | Privilegio añadido a mano (anon INSERT en tenants) antes de seguir | Para en la **huella pre de S11**, con código 3 y sin ejecutar el paso |
| N3 | Avance sin `--include-revoke` | Aplica hasta S19 y se detiene en la **puerta S20** con código 0. Puertas registradas (20261216010000 y 20261230040000): 0 |
| N4 | Carpeta con 20261218000000 (#21 antigua), la de #32, la 20261229040000 de #46 y una intrusa | Las tres primeras aparecen como EXCLUIDA y la intrusa como **RECHAZADA**; **para** en el paso 0 |
| N5 | Migración del plan modificada (S11) | «HASH DISTINTO … reensayar» y **para** en el paso 0 |
| N6 | S01 revertido solo con la CLI (`repair --status reverted`) | La huella vuelve exactamente a la pre de S01 |


### 9.2.1 Plan B anterior (main a26f4f3, S01–S18 sin #62/#63), 30-12-2026

Ensayo previo, sustituido por §9.2. En él, S18 era revoke_tables_write; ahora es S19.

Ensayo del 30-12-2026, misma pila y misma base emulada que el plan A.
- **Carpeta de migraciones:** 33 migraciones, idénticas a `supabase/migrations` de main **a26f4f3** (#53, #54 y #55 integradas).
- **Hashes:** los de `HASHES` en `ventana.sh` coinciden con main a26f4f3.
- **#38 y #40 corregidas:** no traen migraciones. Si trajeran alguna, `--check` la rechazaría y pararía en el paso 0 (caso N4).
- **Rollback de S16:** la versión repetible de #59 (issue 58).

La máquina estaba aún más cargada que en el plan A, con varias pilas de QA en paralelo. Los tiempos son una cota alta.

**Grabación** (fase `grabar`, sin suites):
- avance: 2555 s;
- reversiones S18 → S10: S11–S18 rev = pre, y S10 rev ≠ pre, igual que en el plan A (§7.1);
- `huellas-esperadas-B.txt`: 360 líneas.

**Avance completo con huellas** (fase `verificar`, desde la base emulada):
- todas las huellas pre y post coinciden con las esperadas;
- tras cada paso se ejecutaron las 12 suites SQL de main a26f4f3;
- duración: **1713 s**, incluidas las suites.

| Paso | Acción | Huellas (pre+post) | Huella post (recuentos acl/policies/functions/secdef/columns/triggers/schemas/history) | Suites tras el paso |
|---|---|---|---|---|
| S01 | 40.3 s | 50.9 s | 77/36/7/5/45/7/1/17 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S03 | 57.8 s | 27.2 s | 77/36/7/5/45/7/1/18 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S04 | 21.8 s | 73.6 s | 77/36/7/5/45/7/1/19 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S05 | 56.1 s | 28.4 s | 80/36/8/6/45/7/1/20 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S06 | 35.3 s | 30.3 s | 83/36/9/7/45/7/1/21 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S07 | 36.3 s | 26.0 s | 83/36/9/7/45/7/1/22 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S08 | 41.1 s | 35.5 s | 103/36/16/14/45/7/1/23 | 0/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, ui_settings, update_reservation, web_form_read |
| S09 | 47.1 s | 23.2 s | 103/36/16/14/45/7/1/24 | 1/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, tenant_isolation, update_reservation, web_form_read |
| S10 | 51.2 s | 50.6 s | 94/34/21/15/47/7/2/25 | 2/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S11 | 21.9 s | 35.3 s | 94/34/21/15/49/7/2/26 | 2/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S12 | 47.4 s | 26.4 s | 94/34/21/15/51/7/2/27 | 2/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S13 | 53.0 s | 30.5 s | 104/34/25/18/51/7/2/28 | 2/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, update_reservation, web_form_read |
| S14 | 60.1 s | 37.6 s | 107/34/26/19/51/7/2/29 | 3/12 OK; fallan: commitments, create_reservation_tables, floor_editor, reservations_rpc_only, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S15 | 35.4 s | 40.5 s | 110/34/27/20/51/7/2/30 | 4/12 OK; fallan: commitments, create_reservation_tables, floor_editor, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S16 | 33.9 s | 24.1 s | 119/34/34/25/55/10/3/31 | 5/12 OK; fallan: create_reservation_tables, floor_editor, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S17 | 31.4 s | 21.3 s | 119/34/34/25/55/10/3/32 | 6/12 OK; fallan: floor_editor, service_read, service_role_grants, table_groups_grants, table_status, web_form_read |
| S18 | 27.7 s | 33.2 s | 119/32/34/25/55/10/3/33 | 8/12 OK; fallan: service_read, service_role_grants, table_groups_grants, web_form_read |

Tras S18 fallan solo `service_read`, `service_role_grants`, `table_groups_grants` y `web_form_read`, por los grants clásicos del remoto (§9.4). No es un fallo de la ventana. Las suites propias de #54 y #55 (`commitments`, `create_reservation_tables`) pasan desde su paso.

**Reversión de cada paso con script** (S18 → S10, unos 24 min en total con la máquina cargada):
- la huella vuelve a la esperada en los 9 pasos;
- S11–S18: rev = pre;
- S10: rev ≠ pre, como se espera (§7.1).

**Reaplicación tras revertir** (reanudación):
- S01–S09 se saltan porque ya están registrados;
- la pre de S10 se acepta como su «rev»;
- S10–S18 se reaplican con la puerta abierta, con huella post = esperada en todos, en **711 s**. Por paso: 23–62 s de acción y 27–43 s de huellas.

**Rollback repetible de S16 (issue 58, #59):** ciclo dirigido con el rollback nuevo.
- **Partida:** en `rollback_archive` ya existían `alloc_20261230` y `requests_20261230`, con el formato del rollback antiguo, que fallaba con `relation "alloc_20261230" already exists`.
- **Dos ciclos seguidos:** se revirtieron S18, S17 y S16 y se reaplicaron S16–S18.
  - Todas las huellas rev y post coinciden con las esperadas.
  - Cada reversión creó archivos nuevos con sufijo, por ejemplo `alloc_20261230_041413_541615` y `alloc_20261230_042746_117649`, con sus `requests_…`.
  - Reaplicación: 302 s en el primer ciclo y 176 s en el segundo.
- El archivo `rollback_archive.*` queda fuera de la huella (categoría «archivo», §4).

**Restauración:** copia propia ficticia, igual que en el plan A.
- **Copia:** `pg_dump -Fc` cifrado; 72 KB; hash comprobado en el paso 0.
- **Ventana completa** S01–S18 con la puerta abierta: 1319 s. Punto de partida comprobado: huella post de S18.
- **Restauración** (`restaurar.sh`):
  - default privileges de `supabase_admin`: 48 entradas;
  - lista filtrada: 134 de 140 entradas;
  - `pg_restore` OK en 3,9 s;
  - default privileges **intactos**.
  - Total: 17 s.
- **Resultado:** **huella restaurada = huella pre de S01**. Los datos ficticios quedan igual: 1 restaurante, 2 mesas, 2 reservas y 1 camarero.

**Ensayo negativo** (plan B):

| Caso | Qué se fuerza | Resultado |
|---|---|---|
| N1 | Fallo SQL inyectado en S11 | **Para** con código 3. No intenta S12; 020000 y 030000 quedan sin registrar |
| N2 | `GRANT INSERT ON tenants TO anon` a mano antes de reanudar | **Para** en la huella pre de S11, con código 3 y sin ejecutar nada |
| N3 | Avance sin `--include-revoke` | Aplica S10–S17 y se detiene en la **puerta S18** con código 0 y sin cambios; 20261216010000 sin registrar |
| N4 | Carpeta con 20261218000000 (#21 antigua), la de #32, la 20261229040000 de #46 y una intrusa | Las tres primeras aparecen como EXCLUIDA; la intrusa como **RECHAZADA**; **para** en el paso 0 |
| N5 | Migración del plan modificada (S11) | «HASH DISTINTO … reensayar» y **para** en el paso 0 |
| N6 | S01 revertido solo con la CLI | La huella vuelve exactamente a la pre de S01 |

**Estimación para la ventana real (plan B):**
- **S01–S17: 30–45 min**, con latencia de red;
- **puerta S18: 3–5 min**, aparte, solo con la web nueva desplegada;
- **reversión** de un paso: 2–4 min. La de todo el tramo B (S18–S16): unos 10 min;
- **restauración** completa desde la copia: < 5 min de `pg_restore`, más el descifrado y la comprobación de huella.

Margen de reserva recomendado: 90 min en total.

En local, con la máquina descargada, el avance del plan A duró 12–16 min. Con la carga de este ensayo, el plan B tardó 22–42 min, porque cada volcado de huella usa un contenedor Docker de `pg_dump`. En remoto, el volcado por red sustituye a ese contenedor y se suman unos 4 viajes de red por paso.

### 9.3 Suites de las PR nuevas (en una base limpia, `db reset`)

| Rama | Suites |
|---|---|
| #62 44a5f4b + #63 5537d25 (integradas en main 16dcf089) | 13/13 suites OK, con `settings_write_rpcs` (96 PASS); `security_fingerprint.sql` no es una suite, es la consulta de huella de seguridad. e2e PostgREST con JWT reales y la puerta aplicada 71/71; `repeat_20261230030000_040000.sh` PASS (reversión exacta y repetible con grants clásicos emulados) |
| #53 `and006-b-capacidad` f52d2e1 | 10/10 OK |
| #54 `and006-b-commitments` f2a5714 | 11/11 OK (con commitments M1–M9) |
| #55 `and006-b-mesas-tenant` 486d1ab/1774fe1 | 12/12 OK (create_reservation_tables 21 PASS) |

Comparación: main 64b2406 con las #46/#51 antiguas fallaba en floor_editor, service_read, service_role_grants, table_status, tenant_isolation y update_reservation.

### 9.4 Hallazgo: grants clásicos del remoto tras la ventana (P1, no lo crea la ventana)

El remoto tiene los grants clásicos de Supabase: `arwdDxtm` en todas las tablas para anon y authenticated (inventario). La ventana se los quita a anon (#30) y quita la escritura directa de `tables` (puerta). Pero **authenticated conserva**:
- `SELECT, INSERT, UPDATE, DELETE` en `reservations`, `reservation_logs`, `rooms`, `shifts`, `waiters`, `table_types`, `table_groups` y `table_group_members`;
- `SELECT, UPDATE` en `tenants`;
- `INSERT` en `tables`.

En una base nueva con la CLI 2.108 no existen esos grants por defecto. Por eso las suites de main pasan en local y fallan sobre el remoto emulado tras la ventana:
- `service_read`: «Unexpected privileges», UPDATE en reservations;
- `service_role_grants`, caso S16 del test;
- `table_groups_grants` G23;
- `web_form_read`.

Consecuencia: «reservas sin escritura directa» (#50) y el resto de reglas «solo por RPC» **no se cumplen por grants en producción**, solo por RLS (restaurante). Con el plan B, `guard_booking` impide además cambiar la asignación por escritura directa.

**Resuelto en el plan B con #62 y #63** (S18 y la puerta S21):
- **#62** pasa a RPC todas las escrituras directas de los clientes. Inventario sobre main ea248d2:
  - **web:** ajustes (salas, tipos, turnos, ajustes generales y desconectar Google), personal, plano (`useFloorStore`: crear, editar y borrar sala; tipos y mesas iniciales), importador de layout y nombre del asistente;
  - **Android:** alta, edición y baja de personal;
  - el callback OAuth de Google guarda los tokens con service_role tras comprobar owner/manager;
  - unir y separar mesas sigue con los grants de #35.
- **#62** exige owner/manager en las 8 RPC: un camarero recibe 42501 y conserva la lectura (H6).
- **H2:** los secretos de `tenants` (`smtp_pass`, `stripe_secret_key`, `gemini_api_key` y los tokens de Google) solo se escriben con `ui_update_tenant_integrations` (owner/manager) y no se leen desde el cliente. `ui_get_settings` devuelve booleanos; correo, chat del asistente y prueba SMTP los leen en servidor con service_role tras comprobar el perfil. Ajustes envía solo los campos cambiados y no deja guardar si falla la carga (H1).
- **#63** revoca a `authenticated` las escrituras en todas las tablas de public, salvo #35, y la escritura en los privilegios por defecto. También retira el SELECT de tabla de `tenants` a authenticated y anon, y deja a authenticated el SELECT por columnas sin secretos. Va en la puerta, no en S18, porque la web anterior hace `tenants select('*')`.
- **Resultado en la base emulada:** las 4 suites pasan tras S21 (§9.2).

§8 incluye la consulta de solo lectura para comprobarlo tras la ventana.

## 10. Reensayar o recalibrar

Hay que reensayar si cambia cualquier migración del plan, si cambia la CLI o tras calibrar con el remoto:

```bash
# pila local propia (project_id nuevo, puertos libres 479xx) en $W; luego, desde la raíz del repo:
export SUPA_WORKDIR=$W VENTANA_DB_URL='postgresql://postgres:<contraseña de la pila local>@127.0.0.1:<puerto>/postgres'
PLAN_ID=B bash audit/runbook/lab/ensayo-ventana.sh grabar verificar restaurar negativo   # y PLAN_ID=A para la contingencia
```

- `lab/preparar-release.sh <dir> A|B` copia `supabase/migrations` de main (`MAIN_REF`, por defecto origin/main; en el plan A, 64b2406), sin ramas ni copias. En el plan B para si falta alguna de 20261230010000–040000. El día de la ventana, la carpeta es `supabase/migrations` de main: `--check --plan B` compara cada fichero con `HASHES` y rechaza cualquier migración fuera del plan.
- Tras regenerar, hay que actualizar en el mismo commit los hashes (`HASHES` en `ventana.sh`) y `huellas-esperadas-<plan>.txt`.
- Hay que reensayar si cualquier PR posterior cambia una migración del plan o añade una (el `--check` lo detecta: HASH DISTINTO o RECHAZADA). Los cambios solo de Android o web, como la PR de H5/H8, no afectan.
- **Para calibrar:** sustituir `lab/emular-remoto.sh` por la carga del volcado de esquema del remoto en la pila local, más el historial de 8 versiones. Después hay que regenerar las huellas.
