-- Step 15, review: a title that exists when this version starts is never replaced by a generated one. The conversations
-- of the owner's database were named before titles could be generated: the title is cut from the first question, or it
-- was given when the conversation was created or renamed through the API (which V117_1 could not tell from the first
-- case). Only conversations created from now on may have their title generated, and only while it is the one cut from
-- their first question.
UPDATE conversation SET title_source = 'OWNER' WHERE title_source = 'QUESTION';
