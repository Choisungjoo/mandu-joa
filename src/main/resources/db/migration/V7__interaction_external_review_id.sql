-- ADR 0005 amendment: remember which provider review an interaction belongs to, so an
-- interaction stored before its review is linked when the review arrives later.
ALTER TABLE interactions ADD COLUMN external_review_id varchar(512);

-- Interactions still waiting for their review, looked up whenever a review is stored.
CREATE INDEX ix_interactions_waiting_for_review
    ON interactions (location_id, external_review_id)
    WHERE review_id IS NULL AND external_review_id IS NOT NULL;
