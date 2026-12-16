// Standalone migration smoke test. Install @electric-sql/pglite in a temporary
// directory and point NODE_PATH at its node_modules. No network or Supabase.
const { PGlite } = require('@electric-sql/pglite');
const { readFileSync } = require('node:fs');
const assert = require('node:assert/strict');

async function main() {
  const db = new PGlite();
  try {
    await db.exec(`
      CREATE ROLE service_role;
      CREATE ROLE authenticated;
      CREATE ROLE anon;
      CREATE TABLE reservations (
        status text DEFAULT 'pending', id int PRIMARY KEY, tenant_id int, prepayment_amount numeric, is_prepayment boolean,
        payment_method text, payment_status text
      );
      GRANT ALL ON reservations TO service_role, authenticated;
    `);
    await db.exec(readFileSync('supabase/migrations/20261216000000_reservation_checkout.sql', 'utf8'));
    await db.exec(`
      SET ROLE authenticated;
      INSERT INTO reservations VALUES ('pending',1, 1, 15, true, 'online', 'pending');
    `);
    await assert.rejects(db.exec("UPDATE reservations SET stripe_session='fake'"), /server-managed/);
    await db.exec('SET ROLE service_role');
    const claims = await Promise.all(Array.from({ length: 10 }, () =>
      db.query('UPDATE reservations SET stripe_attempt=gen_random_uuid() WHERE stripe_attempt IS NULL RETURNING id')));
    assert.equal(claims.flatMap(result => result.rows).length, 1);
    await db.exec("UPDATE reservations SET stripe_session='cs_test_1'");
    await assert.rejects(db.exec('UPDATE reservations SET prepayment_amount=25'), /Cannot replace/);
    await db.exec("UPDATE reservations SET payment_status='paid', stripe_intent='pi_1'");
    await assert.rejects(db.exec("UPDATE reservations SET payment_status='pending'"), /Cannot replace/);
    console.log('PASS migration, role guard, conditional claim, amount and paid state');
  } finally {
    await db.close();
  }
}
main().catch(err => { console.error(err); process.exitCode = 1; });
