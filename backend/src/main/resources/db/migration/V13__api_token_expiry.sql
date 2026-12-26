-- NULL은 발급할 때 무기한을 명시적으로 고른 토큰이다
ALTER TABLE api_token ADD COLUMN expires_at DATETIME(3) NULL;

-- 만료 없이 발급했던 토큰은 무기한을 고른 적이 없으므로 기본 기간을 준다
UPDATE api_token SET expires_at = DATE_ADD(NOW(3), INTERVAL 90 DAY);
