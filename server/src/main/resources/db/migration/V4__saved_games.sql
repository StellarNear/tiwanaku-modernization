ALTER TABLE attempts ADD player_tag VARCHAR(3);
ALTER TABLE attempts ADD game_id VARCHAR(36);
ALTER TABLE attempts ADD wheel_notes CLOB;
UPDATE attempts SET game_id=attempt_id;

CREATE TABLE current_game (
    singleton_id INT PRIMARY KEY CHECK (singleton_id=1),
    attempt_id VARCHAR(36) REFERENCES attempts(attempt_id)
);
INSERT INTO current_game(singleton_id, attempt_id)
SELECT 1, (SELECT attempt_id FROM attempts WHERE status <> 'COMPLETED'
           ORDER BY updated_at DESC FETCH FIRST 1 ROW ONLY);

CREATE TABLE saved_games (
    game_id VARCHAR(36) PRIMARY KEY,
    puzzle_id VARCHAR(36) NOT NULL REFERENCES puzzles(puzzle_id),
    values_snapshot CLOB NOT NULL,
    progress_json CLOB NOT NULL,
    move_count INT NOT NULL,
    player_tag VARCHAR(3) NOT NULL,
    wheel_notes CLOB,
    saved_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
