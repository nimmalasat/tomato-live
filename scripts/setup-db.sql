-- Run as the postgres superuser:  psql -U postgres -v app_password=... -f scripts/setup-db.sql
-- Safe to run more than once. An existing role keeps its old password.
\set ON_ERROR_STOP on

SELECT format('CREATE ROLE tomato_app LOGIN PASSWORD %L', :'app_password')
 WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'tomato_app') \gexec

SELECT 'CREATE DATABASE tomato OWNER tomato_app'
 WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'tomato') \gexec

SELECT 'CREATE DATABASE tomato_test OWNER tomato_app'
 WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'tomato_test') \gexec
