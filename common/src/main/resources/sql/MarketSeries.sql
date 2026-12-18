CREATE TABLE IF NOT EXISTS MarketSeries (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    series TEXT NOT NULL,
    itemid INTEGER NOT NULL,
    time INTEGER NOT NULL,
    value INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_marketseries_series_item_time ON MarketSeries (series, itemid, time);
