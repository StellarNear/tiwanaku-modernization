CREATE TABLE assisted_games (
    game_id VARCHAR(36) PRIMARY KEY
);

ALTER TABLE history_entries ADD assisted BOOLEAN NOT NULL DEFAULT FALSE;
