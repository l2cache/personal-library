-- Step 15: conversation history.
--
-- Where a conversation's title came from, so that the title made from the first question can be replaced by a generated
-- one while a title the owner typed is never touched: QUESTION (cut from the first question), GENERATED (named by the
-- model after the first answer), OWNER (renamed by the owner).
ALTER TABLE conversation ADD COLUMN title_source text NOT NULL DEFAULT 'QUESTION';
ALTER TABLE conversation ADD CONSTRAINT conversation_title_source_check
    CHECK (title_source IN ('QUESTION', 'GENERATED', 'OWNER'));

-- Searching the conversation list looks for a piece of text in titles and in questions and answers.
CREATE INDEX conversation_title_trgm_idx ON conversation USING gin (title gin_trgm_ops);
CREATE INDEX message_content_trgm_idx ON message USING gin (content gin_trgm_ops);
