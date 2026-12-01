package dev.yefymovych.jobqueue.handlers;

import dev.yefymovych.jobqueue.job.Job;
import dev.yefymovych.jobqueue.worker.JobHandler;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The idempotency example. Payload: {@code {"counter": "orders", "key": "order-42"}}.
 *
 * <p>The queue may run a job more than once (at-least-once). Incrementing a counter is not
 * idempotent by itself, so the handler records the idempotency key and the increment in
 * <b>one</b> database transaction: if the key was already recorded, the increment is
 * skipped. Whatever happens (retry, lease takeover, duplicate delivery), the counter goes
 * up exactly once per key.
 *
 * <p>If two executions of the same key race, one insert fails with a primary key
 * violation; that job fails once and its retry finds the key and does nothing.
 */
@Component
public class CounterIncrementHandler implements JobHandler {

    public static final String TYPE = "counter.increment";

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final JsonMapper jsonMapper;

    public CounterIncrementHandler(JdbcClient jdbc, TransactionTemplate transaction, JsonMapper jsonMapper) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public String jobType() {
        return TYPE;
    }

    @Override
    public void handle(Job job) {
        JsonNode payload = jsonMapper.readTree(job.payload());
        String counter = requireText(payload, "counter");
        String key = requireText(payload, "key");
        transaction.executeWithoutResult(status -> increment(counter, key));
    }

    private void increment(String counter, String key) {
        int firstTime = jdbc.sql("INSERT INTO demo_counter_applied (idempotency_key) "
                        + "SELECT :key WHERE NOT EXISTS "
                        + "(SELECT 1 FROM demo_counter_applied WHERE idempotency_key = :key)")
                .param("key", key)
                .update();
        if (firstTime == 0) {
            return; // this key was applied before: nothing to do
        }
        jdbc.sql("INSERT INTO demo_counter (name, counter_value) SELECT :name, 0 WHERE NOT EXISTS "
                        + "(SELECT 1 FROM demo_counter WHERE name = :name)")
                .param("name", counter)
                .update();
        jdbc.sql("UPDATE demo_counter SET counter_value = counter_value + 1 WHERE name = :name")
                .param("name", counter)
                .update();
    }

    /** Current value of a counter, zero if it does not exist. */
    public long valueOf(String counter) {
        return jdbc.sql("SELECT counter_value FROM demo_counter WHERE name = :name")
                .param("name", counter)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    private static String requireText(JsonNode payload, String field) {
        String value = payload.path(field).asString("");
        if (value.isBlank()) {
            throw new IllegalArgumentException("payload field '" + field + "' is required");
        }
        return value;
    }
}
