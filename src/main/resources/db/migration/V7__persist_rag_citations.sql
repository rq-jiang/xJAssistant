ALTER TABLE chat_message
    ADD COLUMN citations_json TEXT NOT NULL DEFAULT '[]';
