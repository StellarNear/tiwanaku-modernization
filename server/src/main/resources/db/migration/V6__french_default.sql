-- French becomes the default interface language. Saved English settings follow it (switchable back in Settings);
-- the revision is unchanged because no client can hold the settings before the server has started.
UPDATE local_settings
SET settings_json = REPLACE(settings_json, '"locale":"en"', '"locale":"fr"')
WHERE singleton_id = 1;
