-- Access is through the existing Spring backend, never direct browser Data API.
CREATE TABLE public.inventory_suppliers (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL REFERENCES public.farms(farm_id),
 name varchar(255) NOT NULL CHECK (btrim(name) <> ''),
 category varchar(60) NOT NULL,
 contact varchar(255), phone varchar(40), line varchar(100), address varchar(500),
 tax_id varchar(30), credit varchar(100), payment varchar(100), lead_time varchar(100),
 active boolean NOT NULL DEFAULT true,
 created_by integer NOT NULL REFERENCES public.users(user_id),
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(farm_id,id)
);
CREATE UNIQUE INDEX inventory_suppliers_name ON public.inventory_suppliers(farm_id,lower(btrim(name)));
CREATE TABLE public.inventory_items (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL REFERENCES public.farms(farm_id),
 code varchar(50) NOT NULL CHECK(btrim(code) <> ''), name varchar(255) NOT NULL CHECK(btrim(name) <> ''),
 category varchar(60) NOT NULL CHECK(category IN ('อาหารสัตว์','ยาและวัคซีน','วิตามินและอาหารเสริม','น้ำยาฆ่าเชื้อ')),
 unit varchar(30) NOT NULL CHECK(btrim(unit) <> ''),
 minimum_qty numeric(18,3) NOT NULL DEFAULT 0 CHECK(minimum_qty >= 0 AND minimum_qty <> 'NaN'::numeric),
 withdrawal_days integer CHECK(withdrawal_days >= 0), location varchar(100), active boolean NOT NULL DEFAULT true,
 created_by integer NOT NULL REFERENCES public.users(user_id),
 created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(farm_id,id)
);
CREATE UNIQUE INDEX inventory_items_code ON public.inventory_items(farm_id,lower(btrim(code)));
CREATE TABLE public.inventory_lots (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL, item_id bigint NOT NULL,
 lot_number varchar(50) NOT NULL CHECK(btrim(lot_number) <> ''), expiry date,
 qty numeric(18,3) NOT NULL DEFAULT 0 CHECK(qty >= 0 AND qty <> 'NaN'::numeric),
 unit_cost numeric(18,4) NOT NULL DEFAULT 0 CHECK(unit_cost >= 0 AND unit_cost <> 'NaN'::numeric),
 created_at timestamptz NOT NULL DEFAULT now(),
 FOREIGN KEY(farm_id,item_id) REFERENCES public.inventory_items(farm_id,id),
 UNIQUE(farm_id,item_id,lot_number), UNIQUE(farm_id,item_id,id)
);
CREATE TABLE public.inventory_movements (
 id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 farm_id varchar(20) NOT NULL, item_id bigint NOT NULL, lot_id bigint NOT NULL,
 supplier_id bigint, kind varchar(10) NOT NULL CHECK(kind IN ('RECEIPT','ISSUE')),
 qty numeric(18,3) NOT NULL CHECK(qty > 0 AND qty <> 'NaN'::numeric),
 unit_cost numeric(18,4) NOT NULL CHECK(unit_cost >= 0 AND unit_cost <> 'NaN'::numeric),
 balance_after numeric(18,3) NOT NULL CHECK(balance_after >= 0),
 note varchar(500), request_key uuid NOT NULL,
 created_by integer NOT NULL REFERENCES public.users(user_id), created_at timestamptz NOT NULL DEFAULT now(),
 FOREIGN KEY(farm_id,item_id,lot_id) REFERENCES public.inventory_lots(farm_id,item_id,id),
 FOREIGN KEY(farm_id,supplier_id) REFERENCES public.inventory_suppliers(farm_id,id),
 UNIQUE(farm_id,request_key)
);
CREATE INDEX inventory_lots_item ON public.inventory_lots(farm_id,item_id);
CREATE INDEX inventory_movements_history ON public.inventory_movements(farm_id,created_at DESC,id DESC);
CREATE INDEX inventory_movements_lot ON public.inventory_movements(lot_id);
CREATE INDEX inventory_movements_supplier ON public.inventory_movements(farm_id,supplier_id);
CREATE INDEX inventory_items_creator ON public.inventory_items(created_by);
CREATE INDEX inventory_suppliers_creator ON public.inventory_suppliers(created_by);
CREATE INDEX inventory_movements_creator ON public.inventory_movements(created_by);
ALTER TABLE public.inventory_suppliers ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.inventory_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.inventory_lots ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.inventory_movements ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.inventory_suppliers,public.inventory_items,public.inventory_lots,public.inventory_movements FROM anon,authenticated;
