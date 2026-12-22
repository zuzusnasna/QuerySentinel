-- 쿼리마다 정하는 시간 기준과 담당자. NULL이면 기준 대비 배율로 판정한다
ALTER TABLE monitored_query
    ADD COLUMN warn_ms DOUBLE      NULL,
    ADD COLUMN fail_ms DOUBLE      NULL,
    ADD COLUMN owner   VARCHAR(50) NULL;

-- 확인한 문제의 알림을 잠시 끈다. status보다 나빠지면 끈 동안에도 알린다
CREATE TABLE alert_mute (
    query_id    BIGINT       NOT NULL PRIMARY KEY,
    status      VARCHAR(10)  NOT NULL,
    muted_until DATETIME(3)  NOT NULL,
    muted_by    VARCHAR(100) NOT NULL,
    CONSTRAINT fk_alert_mute_query FOREIGN KEY (query_id) REFERENCES monitored_query (id)
);

-- 수정안을 만들 때의 측정값. 측정 기록이 정리돼도 적용한 뒤와 비교할 수 있게 값으로 남긴다
ALTER TABLE suggestion
    ADD COLUMN source_ms   DOUBLE NULL,
    ADD COLUMN source_rows BIGINT NULL;

CREATE TABLE applied_fix (
    suggestion_id BIGINT       NOT NULL PRIMARY KEY,
    applied_at    DATETIME(3)  NOT NULL,
    applied_by    VARCHAR(100) NOT NULL,
    before_ms     DOUBLE       NULL,
    before_rows   BIGINT       NULL,
    after_ms      DOUBLE       NOT NULL,
    after_rows    BIGINT       NULL,
    CONSTRAINT fk_applied_fix_suggestion FOREIGN KEY (suggestion_id) REFERENCES suggestion (id)
);
