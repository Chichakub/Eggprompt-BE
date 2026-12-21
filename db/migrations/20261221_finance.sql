BEGIN;
SET LOCAL search_path = public;
CREATE TABLE finance_categories (
 id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL REFERENCES farms(farm_id),
 kind text NOT NULL CHECK(kind IN ('INCOME','EXPENSE')),
 name varchar(80) NOT NULL CHECK(btrim(name) <> ''),
 created_by integer NOT NULL REFERENCES users(user_id),
 UNIQUE(farm_id,id)
);
CREATE UNIQUE INDEX finance_category_name ON finance_categories(farm_id,kind,lower(name));
CREATE TABLE finance_records (
 id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL,
 category_id integer NOT NULL,
 FOREIGN KEY(farm_id,category_id) REFERENCES finance_categories(farm_id,id),
 amount numeric(14,2) NOT NULL CHECK(amount>0),
 record_date date NOT NULL,
 payment text NOT NULL CHECK(payment IN ('CASH','TRANSFER')),
 party varchar(120), reference varchar(120), details varchar(500),
 created_by integer NOT NULL REFERENCES users(user_id),
 created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX finance_by_date ON finance_records(farm_id,record_date DESC,id DESC);
CREATE TABLE finance_requests (
 id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 record_id integer NOT NULL REFERENCES finance_records(id),
 reason varchar(500) NOT NULL,
 requested_by integer NOT NULL REFERENCES users(user_id),
 requested_at timestamptz NOT NULL DEFAULT now(),
 status text NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','APPROVED','REJECTED')),
 reviewed_by integer REFERENCES users(user_id), reviewed_at timestamptz, response varchar(500)
);
CREATE UNIQUE INDEX finance_one_open ON finance_requests(record_id) WHERE status <> 'REJECTED';
CREATE INDEX finance_history ON finance_requests(record_id,id DESC);
-- Access through the Spring backend only.
ALTER TABLE finance_categories ENABLE ROW LEVEL SECURITY;
ALTER TABLE finance_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE finance_requests ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON finance_categories, finance_records, finance_requests FROM PUBLIC, anon, authenticated;
COMMIT;

SELECT tablename, rowsecurity FROM pg_tables
WHERE schemaname = 'public' AND tablename IN ('finance_categories','finance_records','finance_requests')
ORDER BY tablename;
