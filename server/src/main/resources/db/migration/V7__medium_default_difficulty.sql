-- Normal (MEDIUM) becomes the default difficulty. Only settings never saved by the player (revision 0)
-- are updated, so an explicit choice of Easy is kept.
UPDATE local_settings
SET settings_json = REPLACE(settings_json, '"difficulty":"EASY"', '"difficulty":"MEDIUM"')
WHERE singleton_id = 1 AND revision = 0;
