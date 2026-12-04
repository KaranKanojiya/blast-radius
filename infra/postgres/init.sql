-- The shop database is created by POSTGRES_DB. The knowledge base for runbook RAG lives next to it.
CREATE DATABASE knowledge OWNER shop;
\connect knowledge
CREATE EXTENSION IF NOT EXISTS vector;
