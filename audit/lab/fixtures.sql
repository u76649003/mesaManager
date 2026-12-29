-- Datos ficticios: dos restaurantes A y B
INSERT INTO auth.users VALUES ('00000000-0000-0000-0000-0000000000a1'),('00000000-0000-0000-0000-0000000000a2'),('00000000-0000-0000-0000-0000000000b1'),('00000000-0000-0000-0000-0000000000c1');
INSERT INTO tenants(id,name,slug,smtp_pass,stripe_secret_key) VALUES ('aaaaaaaa-0000-0000-0000-000000000000','Ficticio A','fa','x-fake','sk_fake'),('bbbbbbbb-0000-0000-0000-000000000000','Ficticio B','fb',NULL,NULL);
INSERT INTO user_profiles(id,tenant_id,role,full_name) VALUES
 ('00000000-0000-0000-0000-0000000000a1','aaaaaaaa-0000-0000-0000-000000000000','owner','Owner A'),
 ('00000000-0000-0000-0000-0000000000a2','aaaaaaaa-0000-0000-0000-000000000000','waiter','Waiter A'),
 ('00000000-0000-0000-0000-0000000000b1','bbbbbbbb-0000-0000-0000-000000000000','owner','Owner B');
INSERT INTO rooms(id,tenant_id,name) VALUES ('aaaaaaaa-1111-0000-0000-000000000000','aaaaaaaa-0000-0000-0000-000000000000','Sala A'),('bbbbbbbb-1111-0000-0000-000000000000','bbbbbbbb-0000-0000-0000-000000000000','Sala B');
INSERT INTO table_types(id,tenant_id,name,shape,capacity) VALUES ('aaaaaaaa-2222-0000-0000-000000000000','aaaaaaaa-0000-0000-0000-000000000000','T4','square',4);
INSERT INTO tables(id,room_id,label,table_type_id) VALUES
 ('aaaaaaaa-3333-0000-0000-000000000001','aaaaaaaa-1111-0000-0000-000000000000','A1','aaaaaaaa-2222-0000-0000-000000000000'),
 ('aaaaaaaa-3333-0000-0000-000000000002','aaaaaaaa-1111-0000-0000-000000000000','A2-sin-tipo',NULL),
 ('bbbbbbbb-3333-0000-0000-000000000001','bbbbbbbb-1111-0000-0000-000000000000','B1',NULL);
INSERT INTO reservations(id,tenant_id,room_id,table_id,guest_name,party_size,date,time,status) VALUES
 ('bbbbbbbb-4444-0000-0000-000000000001','bbbbbbbb-0000-0000-0000-000000000000','bbbbbbbb-1111-0000-0000-000000000000',NULL,'Cliente B ficticio',2,'2027-01-10','20:00','confirmed');
