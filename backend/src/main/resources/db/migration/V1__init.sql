CREATE TABLE monitored_query (
    id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    name           VARCHAR(100) NOT NULL,
    sql_text       LONGTEXT     NOT NULL,
    params         LONGTEXT     NOT NULL,
    executable_sql LONGTEXT     NOT NULL,
    active         BOOLEAN      NOT NULL,
    created_at     DATETIME(3)  NOT NULL
);

CREATE TABLE measurement (
    id            BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    query_id      BIGINT      NOT NULL,
    kind          VARCHAR(20) NOT NULL,
    exec_time_ms  DOUBLE      NOT NULL,
    rows_examined BIGINT      NOT NULL,
    rows_returned BIGINT      NOT NULL,
    plan          LONGTEXT    NOT NULL,
    analyze_tree  LONGTEXT    NULL,
    indexes       LONGTEXT    NOT NULL,
    sample_count  INT         NOT NULL,
    measured_at   DATETIME(3) NOT NULL,
    KEY idx_measurement_query (query_id, kind, id),
    CONSTRAINT fk_measurement_query FOREIGN KEY (query_id) REFERENCES monitored_query (id)
);

CREATE TABLE check_result (
    id           BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    query_id     BIGINT      NOT NULL,
    baseline_id  BIGINT      NOT NULL,
    current_id   BIGINT      NULL,
    status       VARCHAR(10) NOT NULL,
    reasons      LONGTEXT    NOT NULL,
    time_ratio   DOUBLE      NULL,
    rows_ratio   DOUBLE      NULL,
    plan_changed BOOLEAN     NOT NULL,
    checked_at   DATETIME(3) NOT NULL,
    KEY idx_check_query (query_id, id),
    CONSTRAINT fk_check_query FOREIGN KEY (query_id) REFERENCES monitored_query (id),
    CONSTRAINT fk_check_baseline FOREIGN KEY (baseline_id) REFERENCES measurement (id),
    CONSTRAINT fk_check_current FOREIGN KEY (current_id) REFERENCES measurement (id)
);

CREATE TABLE suggestion (
    id                   BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    query_id             BIGINT      NOT NULL,
    rule_code            VARCHAR(40) NOT NULL,
    type                 VARCHAR(10) NOT NULL,
    ddl                  LONGTEXT    NULL,
    rewritten_sql        LONGTEXT    NULL,
    cache_guide          LONGTEXT    NULL,
    rationale            LONGTEXT    NOT NULL,
    expected_improvement LONGTEXT    NOT NULL,
    evidence             LONGTEXT    NOT NULL,
    guard_status         VARCHAR(10) NOT NULL,
    guard_reason         LONGTEXT    NULL,
    superseded           BOOLEAN     NOT NULL,
    created_at           DATETIME(3) NOT NULL,
    KEY idx_suggestion_query (query_id, superseded, id),
    CONSTRAINT fk_suggestion_query FOREIGN KEY (query_id) REFERENCES monitored_query (id)
);

CREATE TABLE verification (
    id                   BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    suggestion_id        BIGINT      NOT NULL,
    status               VARCHAR(20) NOT NULL,
    before_id            BIGINT      NULL,
    after_id             BIGINT      NULL,
    time_improvement_pct DOUBLE      NULL,
    rows_improvement_pct DOUBLE      NULL,
    result_equivalent    BOOLEAN     NULL,
    message              LONGTEXT    NULL,
    created_at           DATETIME(3) NOT NULL,
    finished_at          DATETIME(3) NULL,
    KEY idx_verification_suggestion (suggestion_id, id),
    CONSTRAINT fk_verification_suggestion FOREIGN KEY (suggestion_id) REFERENCES suggestion (id),
    CONSTRAINT fk_verification_before FOREIGN KEY (before_id) REFERENCES measurement (id),
    CONSTRAINT fk_verification_after FOREIGN KEY (after_id) REFERENCES measurement (id)
);
