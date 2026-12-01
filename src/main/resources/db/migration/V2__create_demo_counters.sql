-- Tables used only by the demo handler "counter.increment" (see CounterIncrementHandler).
CREATE TABLE demo_counter (
    name  VARCHAR(100) PRIMARY KEY,
    counter_value BIGINT NOT NULL
);

-- One row per idempotency key that has already been applied.
CREATE TABLE demo_counter_applied (
    idempotency_key VARCHAR(200) PRIMARY KEY
);
