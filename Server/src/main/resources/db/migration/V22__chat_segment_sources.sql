-- Keep old snapshots intact. Only the answer-local order is the row identity.
-- Legacy snapshots without a chunk ordinal remain readable (NULL in the derived key).
ALTER TABLE chat_turn_sources
    DROP PRIMARY KEY,
    DROP INDEX uk_chat_source_order,
    ADD PRIMARY KEY (turn_id, ordinal),
    ADD COLUMN chunk_ordinal INT GENERATED ALWAYS AS
        (JSON_VALUE(snapshot, '$.match.chunkOrdinal' RETURNING SIGNED)) VIRTUAL,
    ADD UNIQUE KEY uk_turn_fragment_chunk (turn_id, fragment_id, chunk_ordinal);
