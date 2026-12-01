-- V1: user accounts
-- "users" (plural) because USER is a reserved word in PostgreSQL.

CREATE TABLE users (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    name          VARCHAR(100) NOT NULL,
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,          -- BCrypt hash (60 chars), never the plain password
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),

    CONSTRAINT uq_users_email            UNIQUE (email),
    CONSTRAINT ck_users_email_lowercase  CHECK (email = lower(email)),
    CONSTRAINT ck_users_name_not_blank   CHECK (length(trim(name)) > 0)
);

COMMENT ON TABLE  users               IS 'Registered CloudSync users';
COMMENT ON COLUMN users.password_hash IS 'BCrypt hash of the password';
