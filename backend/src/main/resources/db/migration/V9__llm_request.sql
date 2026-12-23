-- 규칙이 고치지 못한 쿼리를 로컬 LLM에 물은 상태. 쿼리마다 마지막 요청 하나만 둔다
CREATE TABLE llm_request (
    query_id    BIGINT      NOT NULL PRIMARY KEY,
    status      VARCHAR(10) NOT NULL,
    message     TEXT        NULL,
    instance_id CHAR(36)    NOT NULL,
    CONSTRAINT fk_llm_request_query FOREIGN KEY (query_id) REFERENCES monitored_query (id)
);
