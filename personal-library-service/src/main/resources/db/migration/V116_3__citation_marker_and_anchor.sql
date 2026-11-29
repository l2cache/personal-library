-- Where the citation's marker stands in the answer text (UTF-16 index of "[Pn]" in message.content, the way a browser
-- counts), so a reader draws a chip exactly where the service put the citation instead of counting markers itself.
-- And an anchor: the exact span text with a little context and its hash, kept whatever the book's excerpt policy
-- shows, so that the span can be found again in a later text generation of the book.
ALTER TABLE citation ADD COLUMN marker_start integer NOT NULL DEFAULT -1;
ALTER TABLE citation ADD COLUMN anchor jsonb;
