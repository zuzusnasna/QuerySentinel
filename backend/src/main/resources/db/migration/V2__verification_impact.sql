ALTER TABLE verification
    ADD COLUMN impacts          LONGTEXT NULL,
    ADD COLUMN index_size_bytes BIGINT   NULL;
