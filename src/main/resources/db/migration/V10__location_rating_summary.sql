-- ADR 0008: each location's average rating and total review count, as the provider reports them
-- for the whole location (Google: `averageRating` and `totalReviewCount` on every reviews page).
-- Never computed from stored reviews. Provider content: the retention run clears all three columns
-- once `review_summary_fetched_at` is older than the provider's content_retention_days (30 for Google).
ALTER TABLE business_locations
    ADD COLUMN average_rating            numeric(3,2) CHECK (average_rating >= 0 AND average_rating <= 5),
    ADD COLUMN total_review_count        integer      CHECK (total_review_count >= 0),
    ADD COLUMN review_summary_fetched_at timestamptz;
