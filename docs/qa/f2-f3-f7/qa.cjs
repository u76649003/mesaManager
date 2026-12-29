// QA F2/F3/F7 contra la pila local brillf2 (datos ficticios).
const { chromium } = require('playwright');
const { execSync } = require('child_process');
const path = require('path');
const EXE = process.env.USERPROFILE + '/AppData/Local/ms-playwright/chromium-1260/chrome-win64/chrome.exe';
const BASE = 'http://127.0.0.1:47380';
const QA = path.resolve(__dirname, '..');
const SHOTS = process.argv[3];
const PROFILE = process.argv[2] || 'escritorio';
const sql = (q) => execSync('docker exec -i supabase_db_brillf2 psql -X -At -U postgres', { input: q }).toString().trim();
const sqlFile = (f) => execSync(`docker exec -i supabase_db_brillf2 psql -X -q -v ON_ERROR_STOP=1 -U postgres`, { input: require('fs').readFileSync(path.join(QA, f)) });
const results = [];
const check = (id, ok, detail) => { results.push({ id, ok, detail }); console.log(`${ok ? 'APROBADA' : 'FALLIDA '} ${id} ${detail}`); };
const ROOM = '22222222-2222-4222-8222-222222222222';
const G = '55555555-5555-4555-8555-555555555555';
const G56 = '55555555-5555-4555-8555-666666666666';
const RES = '77777777-7777-4777-8777-000000000001';
const M1 = '66666666-6666-4666-8666-000000000001';
const M4 = '66666666-6666-4666-8666-000000000004';


async function openEdit(page) {
  await page.getByRole('button', { name: /Lista de Reservas/ }).first().click();
  await page.getByText('Cliente Ficticio Grupo').first().waitFor({ timeout: 30000 });
  const timeField = page.locator('select[name=time], input[name=time]').first();
  await page.getByText('Cliente Ficticio Grupo').first().click();
  await page.waitForTimeout(1500);
  if (!(await timeField.isVisible())) {
    await page.getByRole('button', { name: /Cambiar Fecha/ }).first().click();
  }
  await timeField.waitFor({ timeout: 15000 });
  return timeField;
}

(async () => {
  sqlFile('reset.sql'); sqlFile('seed.sql');
  const browser = await chromium.launch({ executablePath: EXE });
  const ctxOpts = PROFILE === 'movil'
    ? { viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true, userAgent: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36' }
    : { viewport: { width: 1440, height: 900 } };
  const ctx = await browser.newContext(ctxOpts);
  const page = await ctx.newPage();
  const denied = [];
  page.on('response', (r) => { if (r.url().includes('/rest/v1/') && r.status() >= 400) denied.push(`${r.request().method()} ${r.status()} ${r.url().replace(/^.*\/rest\/v1\//, '').slice(0, 80)}`); });
  page.on('dialog', (d) => d.accept());
  const shot = (n) => page.screenshot({ path: path.join(SHOTS, `${PROFILE}-${n}.png`) });

  await page.goto(BASE + '/login');
  await page.fill('input[type=email], input[name=email]', 'encargada@ficticio.test');
  await page.fill('input[type=password]', 'Ficticio-2026!');
  await page.click('button[type=submit]');
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 60000 });

  // F7 · Ajustes por URL directa (carga nueva de página).
  await page.goto(BASE + '/dashboard/settings');
  await page.getByText('Terraza QA').first().waitFor({ timeout: 30000 }).catch(() => {});
  const settingsText = await page.locator('body').innerText();
  await shot('1-ajustes-url-directa');
  check('F7 ajustes por URL directa muestran salas', settingsText.includes('Salón QA') && settingsText.includes('Terraza QA'), 'Salón QA + Terraza QA visibles');

  // F2 · Editor del plano.
  await page.goto(BASE + '/');
  await page.getByText('M1', { exact: true }).first().waitFor({ timeout: 60000 });
  await page.getByRole('button', { name: /Editar Plano/ }).first().click();
  await page.waitForTimeout(1200);
  const m1 = page.getByText('M1', { exact: true }).first();
  const box = await m1.boundingBox();
  const before = sql(`SELECT position_x||','||position_y FROM tables WHERE id='${M1}'`);
  if (PROFILE === 'movil') {
    // TouchSensor: retardo 100 ms y tolerancia 8 px; se emula con CDP.
    const cdp = await ctx.newCDPSession(page);
    const x = box.x + box.width / 2, y = box.y + box.height / 2;
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
    await page.waitForTimeout(250);
    for (let i = 1; i <= 10; i++) { await cdp.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x: x + i * 6, y: y + i * 5 }] }); await page.waitForTimeout(30); }
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  } else {
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
    await page.mouse.down();
    for (let i = 1; i <= 12; i++) await page.mouse.move(box.x + box.width / 2 + i * 8, box.y + box.height / 2 + i * 6);
    await page.mouse.up();
  }
  await page.waitForTimeout(2000);
  const after = sql(`SELECT position_x||','||position_y FROM tables WHERE id='${M1}'`);
  check('F2 mover mesa (ui_upsert_table)', after !== before, `${before} -> ${after}`);
  await page.reload();
  await page.getByText('M1', { exact: true }).first().waitFor({ timeout: 60000 });
  await page.waitForTimeout(1500);
  await shot('2-plano-tras-mover-y-recargar');

  // Renombrar M4.
  await page.getByRole('button', { name: /Editar Plano/ }).first().click();
  await page.waitForTimeout(800);
  await page.getByText('M4', { exact: true }).first().click();
  const nameInput = page.locator('label:has-text("Nombre") + input').first();
  await nameInput.waitFor({ timeout: 10000 });
  await nameInput.fill('M4 QA');
  await page.waitForTimeout(1500);
  await shot('3-editar-mesa');
  check('F2 renombrar mesa (ui_upsert_table)', sql(`SELECT label FROM tables WHERE id='${M4}'`) === 'M4 QA', sql(`SELECT label FROM tables WHERE id='${M4}'`));
  // Eliminar M4 (baja lógica).
  await page.getByText('Eliminar Mesa del Plano').first().click();
  await page.waitForTimeout(1500);
  check('F2 eliminar mesa (ui_delete_table)', sql(`SELECT is_active FROM tables WHERE id='${M4}'`) === 'f', 'is_active=' + sql(`SELECT is_active FROM tables WHERE id='${M4}'`));
  const goneFromPlan = !(await page.getByText('M4 QA', { exact: true }).count());
  check('F2 la mesa eliminada desaparece del plano', goneFromPlan, '');
  // Eliminar M1 (tiene reserva? no) -> se prueba el rechazo con M2 (unión con reserva viva).
  await page.keyboard.press('Escape').catch(() => {});
  await page.reload();
  await page.getByText('M2', { exact: true }).first().waitFor({ timeout: 60000 });
  await page.getByRole('button', { name: /Editar Plano/ }).first().click();
  await page.waitForTimeout(800);
  await page.getByText('M2', { exact: true }).first().click();
  await page.getByText('Eliminar Mesa del Plano').first().click();
  await page.waitForTimeout(1500);
  const m2Active = sql(`SELECT is_active FROM tables WHERE label='M2' AND room_id='${ROOM}'`);
  await shot('4-eliminar-mesa-con-reserva-rechazado');
  check('F2 no elimina mesa de una unión con reserva viva', m2Active === 't', 'M2 is_active=' + m2Active);
  // Añadir mesa.
  await page.reload();
  await page.getByText('M1', { exact: true }).first().waitFor({ timeout: 60000 });
  await page.getByRole('button', { name: /Editar Plano/ }).first().click();
  await page.waitForTimeout(800);
  const countBefore = Number(sql(`SELECT count(*) FROM tables WHERE room_id='${ROOM}' AND is_active`));
  await page.getByText('Añadir Mesa').first().click();
  await page.getByText('Mesa 2 pers.').first().click();
  await page.waitForTimeout(2000);
  const countAfter = Number(sql(`SELECT count(*) FROM tables WHERE room_id='${ROOM}' AND is_active`));
  check('F2 añadir mesa (ui_upsert_table)', countAfter === countBefore + 1, `${countBefore} -> ${countAfter}`);
  await shot('5-mesa-anadida');

  // F3 · Edición de reserva.
  await page.reload();
  const timeField = await openEdit(page);
  const timeValue = await timeField.inputValue();
  check('F3 la hora se muestra 20:30 (no 20:30:00)', timeValue === '20:30', `valor=${timeValue}`);
  await shot('6-editar-reserva-hora');

  // F3 · atomicidad: el PATCH de la reserva falla -> la unión antigua sigue y la nueva se deshace.
  await page.getByText('Elegir mesas en el plano').first().click();
  await page.locator('button[title^="Mesa M1 ·"]').first().click();
  await page.route('**/rest/v1/reservations?*', (route) => route.request().method() === 'PATCH'
    ? route.fulfill({ status: 503, contentType: 'application/json', body: JSON.stringify({ code: 'QA503', message: 'fallo inyectado por QA' }) })
    : route.continue());
  await page.getByRole('button', { name: /Actualizar reserva/ }).click();
  await page.waitForTimeout(3000);
  await page.unroute('**/rest/v1/reservations?*');
  {
    const r = sql(`SELECT coalesce(group_id::text,'-')||'|'||coalesce(table_id::text,'-') FROM reservations WHERE id='${RES}'`);
    const gActive = sql(`SELECT is_active FROM table_groups WHERE id='${G}'`);
    const created = sql(`SELECT count(*)||'/'||count(*) FILTER (WHERE is_active) FROM table_groups WHERE room_id='${ROOM}' AND id NOT IN ('${G}','${G56}')`);
    await shot('7-fallo-inyectado-grupo-intacto');
    check('F3 fallo al guardar: reserva sin cambios', r === `${G}|-`, r);
    check('F3 fallo al guardar: la unión antigua sigue activa', gActive === 't', 'is_active=' + gActive);
    check('F3 fallo al guardar: la unión creada en el intento se deshace', created === '1/0', 'creadas/activas=' + created);
    check('F3 fallo al guardar: el modal sigue abierto', await page.getByRole('button', { name: /Actualizar reserva/ }).count() > 0, '');
  }

  // F3 · pasar a la unión libre M5+M6: se reutiliza, sin duplicados.
  await page.reload();
  await openEdit(page);
  const groupsBefore = sql(`SELECT count(*) FROM table_groups WHERE room_id='${ROOM}'`);
  await page.getByRole('button', { name: /M5.*M6|M6.*M5/ }).first().click();
  let deniedBefore = denied.length;
  await page.getByRole('button', { name: /Actualizar reserva/ }).click();
  await page.waitForTimeout(3000);
  {
    const r = sql(`SELECT coalesce(group_id::text,'-')||'|'||coalesce(table_id::text,'-')||'|'||time FROM reservations WHERE id='${RES}'`);
    check('F3 editar reserva a otra unión guarda (sin custom_message)', r === `${G56}|-|20:30:00`, r);
    check('F3 reutiliza la unión existente (sin grupos nuevos)', sql(`SELECT count(*) FROM table_groups WHERE room_id='${ROOM}'`) === groupsBefore, '');
    check('F3 splitGroup: la unión antigua M2+M3 se deshace tras guardar', sql(`SELECT is_active FROM table_groups WHERE id='${G}'`) === 'f', '');
    check('F3 sin errores HTTP al guardar (unión)', denied.length === deniedBefore, denied.slice(deniedBefore).join('; '));
    await shot('8-reserva-editada-union');
  }

  // F3 · pasar de la unión a la mesa M1.
  await page.reload();
  await openEdit(page);
  await page.getByRole('button', { name: /Mesa M1\b/ }).first().click();
  deniedBefore = denied.length;
  await page.getByRole('button', { name: /Actualizar reserva/ }).click();
  await page.waitForTimeout(3000);
  {
    const r = sql(`SELECT coalesce(group_id::text,'-')||'|'||coalesce(table_id::text,'-')||'|'||time FROM reservations WHERE id='${RES}'`);
    check('F3 editar reserva a mesa suelta guarda', r === `-|${M1}|20:30:00`, r);
    check('F3 sin errores HTTP al guardar (mesa)', denied.length === deniedBefore, denied.slice(deniedBefore).join('; '));
    check('F3 splitGroup: M5+M6 se deshace y conserva miembros (histórico)',
      sql(`SELECT is_active||'/'||(SELECT count(*) FROM table_group_members WHERE group_id='${G56}') FROM table_groups WHERE id='${G56}'`) === 'false/2', '');
    await shot('9-reserva-editada-mesa');
  }

  // Servicio: ocupar y liberar una mesa sin reserva (ui_set_table_status).
  await page.goto(BASE + '/');
  await page.getByText('M1', { exact: true }).first().waitFor({ timeout: 60000 });
  await page.getByRole('button', { name: /Ver Mesas/ }).first().click();
  await page.waitForTimeout(800);
  await page.getByText('M3', { exact: true }).first().click();
  await page.getByText('Sentar Clientes Ahora').first().click();
  await page.waitForTimeout(2000);
  const st1 = sql(`SELECT status FROM tables WHERE label='M3' AND room_id='${ROOM}'`);
  check('Servicio ocupar mesa (ui_set_table_status)', st1 === 'occupied', st1);
  await page.getByText('M3', { exact: true }).first().click();
  await page.getByText('Liberar y Limpiar Mesa').first().click();
  await page.waitForTimeout(2000);
  const st2 = sql(`SELECT status FROM tables WHERE label='M3' AND room_id='${ROOM}'`);
  check('Servicio liberar mesa (ui_set_table_status)', st2 === 'cleaning', st2);
  await shot('10-servicio-liberar');

  const expected = (d) => (d.includes('reservations?') && d.includes(' 503 ')) || /^POST 409 rpc\/ui_delete_table/.test(d);
  check('Rechazo de eliminar mesa en uso llega como 409', denied.some((d) => /^POST 409 rpc\/ui_delete_table/.test(d)), denied.filter((d) => d.includes('ui_delete_table')).join('; '));
  check('Sin 4xx/5xx inesperados de PostgREST', denied.filter((d) => !expected(d)).length === 0, denied.filter((d) => !expected(d)).join('; ') || 'ninguno');
  await browser.close();
  require('fs').writeFileSync(path.join(SHOTS, `${PROFILE}-resultados.json`), JSON.stringify(results, null, 2));
  process.exit(results.every((r) => r.ok) ? 0 : 2);
})().catch((e) => { console.error(e); process.exit(1); });
