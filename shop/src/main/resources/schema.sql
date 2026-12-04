CREATE TABLE IF NOT EXISTS orders (
    id           BIGSERIAL PRIMARY KEY,
    ref          TEXT        NOT NULL,
    sku          TEXT        NOT NULL,
    qty          INT         NOT NULL,
    amount_cents INT         NOT NULL,
    status       TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
