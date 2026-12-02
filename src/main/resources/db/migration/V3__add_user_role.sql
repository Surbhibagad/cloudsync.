-- V3: authorization role of a user.
-- A single role column is enough for now (USER or ADMIN). A separate roles table can replace it
-- later if users ever need several roles at once. Registration always creates USER.

ALTER TABLE users
    ADD COLUMN role VARCHAR(20) NOT NULL DEFAULT 'USER';

ALTER TABLE users
    ADD CONSTRAINT ck_users_role CHECK (role IN ('USER', 'ADMIN'));
