ALTER TABLE print_jobs ADD COLUMN IF NOT EXISTS actual_printed_pages INTEGER;
ALTER TABLE print_jobs ADD COLUMN IF NOT EXISTS pre_release_life_count BIGINT;
ALTER TABLE print_jobs ADD COLUMN IF NOT EXISTS post_release_life_count BIGINT;
