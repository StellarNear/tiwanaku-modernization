ALTER TABLE history_entries ADD COLUMN initial_clue_count INT CHECK (initial_clue_count BETWEEN 0 AND 240);
ALTER TABLE history_entries ADD COLUMN share_code VARCHAR(8192);
