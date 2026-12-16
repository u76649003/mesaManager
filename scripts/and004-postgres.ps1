$ErrorActionPreference = 'Stop'
$bin = 'C:\Program Files\PostgreSQL\18\bin'
$directory = Join-Path ([IO.Path]::GetTempPath()) ("and004-" + [guid]::NewGuid())
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$listener.Start()
$port = $listener.LocalEndpoint.Port
$listener.Stop()
$env:PGCLIENTENCODING = 'UTF8'
$conn = @('-X', '-v', 'ON_ERROR_STOP=1', '-q', '-U', 'postgres', '-h', '127.0.0.1', '-p', "$port", '-d', 'postgres')
function Invoke-DisposableSql([string]$sql) {
    & "$bin\psql.exe" @conn -c $sql
    if ($LASTEXITCODE) { throw 'PostgreSQL assertion failed' }
}
& "$bin\initdb.exe" -D $directory -A trust -U postgres -E UTF8 --locale=C --no-sync | Out-Null
if ($LASTEXITCODE) { throw 'initdb failed' }
& "$bin\pg_ctl.exe" -D $directory -l "$directory\startup.log" -o "-h 127.0.0.1 -p $port" -w start
if ($LASTEXITCODE) { throw 'pg_ctl failed' }
try {
    Invoke-DisposableSql @'
CREATE ROLE anon;
CREATE ROLE authenticated;
CREATE ROLE service_role BYPASSRLS;
CREATE SCHEMA auth;
CREATE SCHEMA storage;
CREATE TABLE auth.users(id uuid PRIMARY KEY);
CREATE TABLE storage.objects(bucket_id text);
CREATE FUNCTION auth.uid() RETURNS uuid LANGUAGE sql AS 'SELECT NULL::uuid';
CREATE FUNCTION auth.role() RETURNS text LANGUAGE sql AS 'SELECT current_user::text';
'@
    foreach ($migration in Get-ChildItem supabase/migrations/*.sql | Sort-Object Name) {
        if ($migration.Name -eq '20261216000000_reservation_checkout.sql') {
            Invoke-DisposableSql @'
INSERT INTO tenants(name,slug) VALUES ('Test','test');
INSERT INTO reservations(tenant_id,guest_name,party_size,date,time,is_prepayment,payment_status,payment_method,prepayment_amount)
SELECT id,'Test',2,current_date,'12:00',true,'pending','online',15 FROM tenants;
'@
        }
        & "$bin\psql.exe" @conn -f $migration.FullName
        if ($LASTEXITCODE) { throw $migration.Name }
    }
    Invoke-DisposableSql @'
GRANT SELECT,UPDATE ON reservations TO service_role;
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM reservations WHERE stripe_legacy_pending) THEN RAISE EXCEPTION 'missing backfill'; END IF;
  BEGIN UPDATE reservations SET prepayment_amount=30; RAISE EXCEPTION 'unguarded amount';
  EXCEPTION WHEN raise_exception THEN IF SQLERRM NOT LIKE 'Cannot replace%' THEN RAISE; END IF; END;
  BEGIN UPDATE reservations SET status='cancelled'; RAISE EXCEPTION 'unguarded cancellation';
  EXCEPTION WHEN raise_exception THEN IF SQLERRM NOT LIKE 'Reconcile%' THEN RAISE; END IF; END;
  BEGIN DELETE FROM reservations; RAISE EXCEPTION 'unguarded delete';
  EXCEPTION WHEN raise_exception THEN IF SQLERRM NOT LIKE 'Keep%' THEN RAISE; END IF; END;
END $$;
'@
    foreach ($sql in @(
        "UPDATE reservations SET stripe_attempt=gen_random_uuid() WHERE stripe_attempt IS NULL",
        "UPDATE reservations SET stripe_intent='pi_test',payment_status='paid',status='confirmed' WHERE payment_status='pending'"
    )) {
        $clients = 1..10 | ForEach-Object {
            $out = Join-Path $directory "$_.txt"
            Start-Process -FilePath "$bin\psql.exe" -ArgumentList ($conn + @('-At','-c',"`"BEGIN; SET ROLE service_role; $sql RETURNING id; SELECT pg_sleep(0.5); COMMIT;`"")) -WindowStyle Hidden -RedirectStandardOutput $out -PassThru
        }
        foreach ($client in $clients) { $client.WaitForExit(); if ($client.ExitCode) { throw 'Client failed' } }
        if (@(Get-Content "$directory\*.txt" | Where-Object { $_ -match '^[a-f0-9-]{36}$' }).Count -ne 1) { throw 'Expected one winner' }
    }
    Write-Output 'PASS all migrations, cancellation/delete guards, 10 claim and 10 confirmation connections'
} finally {
    & "$bin\pg_ctl.exe" -D $directory -m fast -w stop
    if ($LASTEXITCODE -eq 0 -and (Resolve-Path $directory).Path -eq $directory -and
        (Split-Path $directory -Leaf) -match '^and004-[a-f0-9-]{36}$' -and
        (Split-Path $directory) -eq [IO.Path]::GetTempPath().TrimEnd('\')) {
        Remove-Item -LiteralPath $directory -Force -Recurse
    }
}
