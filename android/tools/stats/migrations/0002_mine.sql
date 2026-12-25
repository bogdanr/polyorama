-- Marked as ours on the dashboard, never by a report. A development build counts as ours without it.
ALTER TABLE install ADD COLUMN mine INTEGER NOT NULL DEFAULT 0;
