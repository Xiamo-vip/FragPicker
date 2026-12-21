-- Keep the ledger if a conversation is deleted. One admission per durable turn/model round.
ALTER TABLE model_usage ADD COLUMN chat_turn_id BIGINT NULL AFTER digest_id,
    ADD COLUMN chat_round INT NULL AFTER chat_turn_id,
    ADD UNIQUE KEY uk_model_usage_chat_round(user_id,chat_turn_id,chat_round),
    ADD CONSTRAINT fk_model_usage_chat_turn FOREIGN KEY(chat_turn_id) REFERENCES chat_turns(id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_model_usage_chat_round CHECK (
        chat_round IS NULL OR (purpose='CHAT' AND chat_round BETWEEN 0 AND 3));
