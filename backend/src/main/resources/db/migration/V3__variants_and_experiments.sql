-- 쿼리 하나를 여러 파라미터 세트로 잰다. variant 0은 처음 등록한 세트다
ALTER TABLE monitored_query ADD COLUMN extra_variants LONGTEXT NULL;
ALTER TABLE measurement ADD COLUMN variant INT NOT NULL DEFAULT 0;
ALTER TABLE check_result ADD COLUMN variant INT NOT NULL DEFAULT 0, ADD COLUMN variants LONGTEXT NULL;
ALTER TABLE suggestion ADD COLUMN variant INT NOT NULL DEFAULT 0;

-- 인덱스를 더하기 전후의 1,000행 쓰기 시간
ALTER TABLE verification ADD COLUMN write_before_ms DOUBLE NULL, ADD COLUMN write_after_ms DOUBLE NULL;

CREATE TABLE experiment (
    id               BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    kind             VARCHAR(10) NOT NULL,
    ddl              LONGTEXT    NULL,
    factor           INT         NULL,
    status           VARCHAR(10) NOT NULL,
    impacts          LONGTEXT    NULL,
    notes            LONGTEXT    NOT NULL,
    index_size_bytes BIGINT      NULL,
    write_before_ms  DOUBLE      NULL,
    write_after_ms   DOUBLE      NULL,
    message          LONGTEXT    NULL,
    created_at       DATETIME(3) NOT NULL,
    finished_at      DATETIME(3) NULL,
    KEY idx_experiment_kind (kind, id)
);

-- 설명에 쓰는 값: 반복 측정의 흔들림과, 수정안을 만들 때 예상한 조회 행 수
ALTER TABLE measurement ADD COLUMN min_time_ms DOUBLE NULL, ADD COLUMN max_time_ms DOUBLE NULL;
ALTER TABLE suggestion ADD COLUMN predicted_rows BIGINT NULL;
