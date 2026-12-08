CREATE TABLE IF NOT EXISTS InvestmentFill (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    accountid INTEGER NOT NULL,
    itemid INTEGER NOT NULL,
    time INTEGER NOT NULL,
    volume INTEGER NOT NULL,
    price INTEGER NOT NULL,
    realized INTEGER NOT NULL,
    cause INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_investment_fill_account ON InvestmentFill (accountid, id);

CREATE TABLE IF NOT EXISTS InvestmentClosedPosition (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    accountid INTEGER NOT NULL,
    itemid INTEGER NOT NULL,
    opened_time INTEGER NOT NULL,
    closed_time INTEGER NOT NULL,
    largest_size INTEGER NOT NULL,
    entry_price INTEGER NOT NULL,
    exit_price INTEGER NOT NULL,
    profit INTEGER NOT NULL,
    fraction REAL,
    ended_by INTEGER NOT NULL,
    shortfall INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_investment_closed_account ON InvestmentClosedPosition (accountid, id);

CREATE TABLE IF NOT EXISTS InvestmentEvent (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    accountid INTEGER NOT NULL,
    event_id INTEGER NOT NULL,
    time INTEGER NOT NULL,
    kind INTEGER NOT NULL,
    itemid INTEGER NOT NULL,
    volume INTEGER NOT NULL,
    price INTEGER NOT NULL,
    amount INTEGER NOT NULL,
    fraction REAL,
    extra INTEGER NOT NULL,
    text TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_investment_event_account ON InvestmentEvent (accountid, id);

CREATE TABLE IF NOT EXISTS InvestmentProfit (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    accountid INTEGER NOT NULL,
    itemid INTEGER NOT NULL,
    time INTEGER NOT NULL,
    realized INTEGER NOT NULL,
    unrealized INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_investment_profit_account ON InvestmentProfit (accountid, itemid, time);

-- SM-450: open interest per market, one row per change (at most one per candle period, the last value wins)
CREATE TABLE IF NOT EXISTS InvestmentOpenInterest (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    itemid INTEGER NOT NULL,
    time INTEGER NOT NULL,
    open_long INTEGER NOT NULL,
    open_short INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_investment_oi_item ON InvestmentOpenInterest (itemid, time);
