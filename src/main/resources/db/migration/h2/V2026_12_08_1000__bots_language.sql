-- V2026_12_08_1000: Add the optional per-bot response language (#680).
-- The code of a supported UI language (pl, zh_CN, ...). NULL (the default) means "not set": nothing is
-- appended to the system prompt and fixed texts stay English, so existing bots keep their current behaviour.
ALTER TABLE bots ADD COLUMN IF NOT EXISTS language VARCHAR(16);
