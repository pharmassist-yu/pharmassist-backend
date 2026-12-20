-- SCRUM-150 S01-S03: storage inspection of TCKN tables on a DISPOSABLE local MySQL only.
-- Prints counts, lengths and booleans. It never selects ciphertext, hashes, nonces or identifiers.
-- Usage: mysql -u <test user> -p <pharmassist_test_* schema> < scripts/tckn-storage-inspection.sql
-- Raw-value grep of a dump is separate (see the report): mysqldump <schema> | grep -c "<value>" (prints a count only).

SELECT 'patient_tckn rows' AS check_name, COUNT(*) AS result FROM patient_tckn;

SELECT 'bad ciphertext length (expect 0)' AS check_name, COUNT(*) AS result
FROM patient_tckn WHERE OCTET_LENGTH(tckn_encrypted) <> 27;
SELECT 'bad nonce length (expect 0)', COUNT(*) FROM patient_tckn WHERE OCTET_LENGTH(encryption_nonce) <> 12;
SELECT 'bad lookup hash length (expect 0)', COUNT(*) FROM patient_tckn WHERE OCTET_LENGTH(tckn_lookup_hash) <> 32;
SELECT 'bad key version (expect 0)', COUNT(*) FROM patient_tckn WHERE key_version <= 0;

-- Uniqueness: one row per account and per identifier, inactive accounts included.
SELECT 'duplicate lookup hashes (expect 0)', COUNT(*) FROM (
  SELECT tckn_lookup_hash FROM patient_tckn GROUP BY tckn_lookup_hash HAVING COUNT(*) > 1) d;
SELECT 'duplicate nonces (expect 0)', COUNT(*) FROM (
  SELECT encryption_nonce FROM patient_tckn GROUP BY encryption_nonce HAVING COUNT(*) > 1) d;
SELECT 'duplicate ciphertexts (expect 0)', COUNT(*) FROM (
  SELECT tckn_encrypted FROM patient_tckn GROUP BY tckn_encrypted HAVING COUNT(*) > 1) d;

-- Plaintext heuristics on the stored bytes (hex form, so non-printable bytes are safe to match).
-- Exact: the whole column is 11 ASCII digits (0x30-0x39 each). Verified on a temporary MySQL 8.4:
-- matches '12345678901', does not match the same value with one more character.
SELECT 'ciphertext that is exactly 11 ASCII digits (expect 0)', COUNT(*) FROM patient_tckn
WHERE HEX(tckn_encrypted) REGEXP '^(3[0-9]){11}$';
-- Prefix: the column starts with 11 ASCII digits (would catch plaintext followed by other bytes).
SELECT 'ciphertext that starts with 11 ASCII digits (expect 0)', COUNT(*) FROM patient_tckn
WHERE HEX(tckn_encrypted) REGEXP '^(3[0-9]){11}';
SELECT 'user_account columns mentioning tckn (expect 0)', COUNT(*) FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'user_account' AND LOWER(column_name) LIKE '%tckn%';

-- Retained ownership for inactive accounts.
SELECT 'TCKN rows owned by inactive accounts', COUNT(*) FROM patient_tckn t
JOIN user_account u ON u.account_id = t.account_id WHERE u.account_status <> 'ACTIVE';
SELECT 'TCKN rows without an account (expect 0)', COUNT(*) FROM patient_tckn t
LEFT JOIN user_account u ON u.account_id = t.account_id WHERE u.account_id IS NULL;

-- Rate-limit table holds counters only.
SELECT 'tckn_rate_limit columns', GROUP_CONCAT(column_name ORDER BY ordinal_position) FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'tckn_rate_limit';
