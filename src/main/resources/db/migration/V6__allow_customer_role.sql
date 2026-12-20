-- V6: Allow CUSTOMER role in users_role_check (fixes baselined Hibernate schemas)
ALTER TABLE users
    DROP CONSTRAINT IF EXISTS users_role_check;

ALTER TABLE users
    ADD CONSTRAINT users_role_check
    CHECK (role IN ('CUSTOMER', 'USER', 'ADMIN'));
