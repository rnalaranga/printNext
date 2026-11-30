-- Migration V23: Add configurable Two-Stage Native Screen Unlock & Auto-Lock Timings
ALTER TABLE system_settings ADD COLUMN IF NOT EXISTS walkup_setup_timeout_secs INT DEFAULT 45;
ALTER TABLE system_settings ADD COLUMN IF NOT EXISTS post_job_lock_delay_secs INT DEFAULT 15;
ALTER TABLE system_settings ADD COLUMN IF NOT EXISTS native_switch_pulse_secs INT DEFAULT 1;
