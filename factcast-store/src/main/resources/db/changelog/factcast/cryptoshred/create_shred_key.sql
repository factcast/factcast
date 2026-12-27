CREATE TABLE IF NOT EXISTS shred_key
(
    subject_id    UUID    NOT NULL,
    -- Match CryptoKeyId's ASCII ranges independently of the database locale.
    algorithm     TEXT    NOT NULL CHECK (algorithm COLLATE "C" ~ '^[A-Za-z][A-Za-z0-9]{0,63}$'),
    key_size_bits INTEGER NOT NULL CHECK (key_size_bits BETWEEN 1 AND 65536),
    key_bytes     BYTEA   NOT NULL CHECK (octet_length(key_bytes) > 0),
    PRIMARY KEY (subject_id, algorithm, key_size_bits)
);
