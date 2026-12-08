-- V16: split expenses and paybacks.
--
-- When you pay a whole bill for a group, the expense keeps the full amount (that's what
-- left your account) and my_share holds your part, which is what spending reports count.
-- split_people is how many shared it, you included.
--
-- The rest is owed to you: split_debts has one row per friend you named, or a single
-- unnamed row for the total. A friend paying you back is a transaction of type PAYBACK
-- pointing at their debt row: money into an account that isn't income.

ALTER TABLE transactions ADD COLUMN my_share numeric(12,2);
ALTER TABLE transactions ADD COLUMN split_people integer;
ALTER TABLE transactions ADD COLUMN debt_id uuid;

CREATE TABLE split_debts (
    debt_id        uuid          NOT NULL,
    transaction_id uuid          NOT NULL,
    user_id        uuid          NOT NULL,
    name           varchar(60),
    amount         numeric(12,2) NOT NULL,
    position       integer       NOT NULL,
    CONSTRAINT split_debts_pkey PRIMARY KEY (debt_id),
    CONSTRAINT fk_split_debts_transaction FOREIGN KEY (transaction_id)
        REFERENCES transactions (transaction_id) ON DELETE CASCADE,
    CONSTRAINT ck_split_debts_amount CHECK (amount > 0)
);
CREATE INDEX idx_split_debts_transaction ON split_debts (transaction_id);
CREATE INDEX idx_split_debts_user ON split_debts (user_id);

-- A debt with paybacks can't disappear: the app asks you to delete the paybacks first
ALTER TABLE transactions ADD CONSTRAINT fk_transactions_debt FOREIGN KEY (debt_id)
    REFERENCES split_debts (debt_id) ON DELETE RESTRICT;
CREATE INDEX idx_transactions_debt ON transactions (debt_id);

ALTER TABLE transactions ADD CONSTRAINT ck_transactions_split CHECK (
    (my_share IS NULL AND split_people IS NULL)
    OR (type = 'EXPENSE' AND my_share >= 0 AND my_share < amount AND split_people BETWEEN 2 AND 50));
