-- Supabase Dashboard > SQL Editor > New query > paste the ENTIRE file > Run.
-- Change only v_farm below if demonstrating another farm.
-- Demo only: no purchase orders, finance postings, or automatic feeding deductions.
-- Re-running skips seeded lots; it never resets stock changed through the application.
BEGIN;
DO $demo$
DECLARE
    v_farm varchar(20) := 'FARM-001';
    v_user integer;
    v_supplier bigint;
    v_item bigint;
    v_lot bigint;
    v_key uuid;
    v_day date := (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Bangkok')::date;
    v_when timestamptz;
    v_balance numeric;
    r record;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM public.farms WHERE farm_id=v_farm AND deleted_at IS NULL AND is_active) THEN
        RAISE EXCEPTION 'Active farm % does not exist. Change v_farm to your farm ID.',v_farm;
    END IF;
    SELECT user_id INTO v_user FROM public.users
    WHERE deleted_at IS NULL AND is_active
      AND ((farm_id=v_farm AND user_role IN ('Farm Admin','Finance Staff')) OR user_role='Super Admin')
    ORDER BY CASE WHEN farm_id=v_farm THEN 0 ELSE 1 END,user_id LIMIT 1;
    IF v_user IS NULL THEN RAISE EXCEPTION 'No active administrator/finance account available for farm %',v_farm; END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended('eggprompt-inventory-demo-v1|'||v_farm,0));

    FOR r IN SELECT * FROM (VALUES
      ('เกษตรรุ่งเรือง อาหารสัตว์ (สาธิต)','อาหารสัตว์','คุณสมชาย','0800000001','@demo-feed','คลังอาหารสัตว์ จ.ราชบุรี','30 วัน','2 วัน'),
      ('ฟาร์มดี เวชภัณฑ์ (สาธิต)','ยาและวัคซีน','คุณนิดา','0800000002','@demo-vet','ร้านเวชภัณฑ์ จ.นครปฐม','15 วัน','1 วัน'),
      ('กรีนฟาร์ม วิตามิน (สาธิต)','วิตามินและอาหารเสริม','คุณพิม','0800000003','@demo-vitamin','ร้านอาหารเสริม จ.สุพรรณบุรี','เงินสด','3 วัน'),
      ('สะอาดฟาร์ม ซัพพลาย (สาธิต)','น้ำยาฆ่าเชื้อ','คุณธนา','0800000004','@demo-clean','ร้านอุปกรณ์ จ.ราชบุรี','7 วัน','2 วัน')
    ) AS s(name,category,contact,phone,line,address,credit,lead_time) LOOP
        INSERT INTO public.inventory_suppliers(farm_id,name,category,contact,phone,line,address,credit,payment,lead_time,created_by)
        VALUES(v_farm,r.name,r.category,r.contact,r.phone,r.line,r.address,r.credit,'โอนเงิน',r.lead_time,v_user)
        ON CONFLICT (farm_id,lower(btrim(name))) DO NOTHING;
    END LOOP;

    FOR r IN SELECT * FROM (VALUES
      ('DEMO-FD-001','อาหารไก่ไข่ระยะที่ 1 (18–45 สัปดาห์)','อาหารสัตว์','กก.',5000,NULL::integer,'คลังอาหาร','เกษตรรุ่งเรือง อาหารสัตว์ (สาธิต)','DEMO-FEED-A',20000,600,16.40,150,12),
      ('DEMO-FD-002','อาหารไก่ไข่ระยะที่ 2 (46 สัปดาห์ขึ้นไป)','อาหารสัตว์','กก.',10000,NULL,'คลังอาหาร','เกษตรรุ่งเรือง อาหารสัตว์ (สาธิต)','DEMO-FEED-B1',7000,1000,15.90,65,11),
      ('DEMO-FD-002','อาหารไก่ไข่ระยะที่ 2 (46 สัปดาห์ขึ้นไป)','อาหารสัตว์','กก.',10000,NULL,'คลังอาหาร','เกษตรรุ่งเรือง อาหารสัตว์ (สาธิต)','DEMO-FEED-B2',2000,0,16.10,100,9),
      ('DEMO-FD-003','อาหารไก่รุ่น (7–17 สัปดาห์)','อาหารสัตว์','กก.',3000,NULL,'คลังอาหาร','เกษตรรุ่งเรือง อาหารสัตว์ (สาธิต)','DEMO-FEED-C',7000,600,17.20,120,8),
      ('DEMO-MD-001','วัคซีน ND+IB ชนิดเป็น (1,000 โดส)','ยาและวัคซีน','ขวด',10,0,'ห้องยา','ฟาร์มดี เวชภัณฑ์ (สาธิต)','DEMO-VAC-A',18,0,650.00,90,7),
      ('DEMO-MD-002','วัคซีนฝีดาษไก่ (1,000 โดส)','ยาและวัคซีน','ขวด',5,0,'ห้องยา','ฟาร์มดี เวชภัณฑ์ (สาธิต)','DEMO-VAC-B',12,6,580.00,14,6),
      ('DEMO-MD-003','อะม็อกซิซิลลิน ผงละลายน้ำ (1 กก.)','ยาและวัคซีน','ถุง',5,7,'ห้องยา','ฟาร์มดี เวชภัณฑ์ (สาธิต)','DEMO-MED-A',6,3,900.00,120,5),
      ('DEMO-VT-001','โพรไบโอติกผสมน้ำ','วิตามินและอาหารเสริม','ถุง',15,NULL,'ห้องยา','กรีนฟาร์ม วิตามิน (สาธิต)','DEMO-VIT-A',20,10,450.00,20,4),
      ('DEMO-CL-001','น้ำยาฆ่าเชื้อสำหรับโรงเรือน (1 ลิตร)','น้ำยาฆ่าเชื้อ','ขวด',3,NULL,'คลังอุปกรณ์','สะอาดฟาร์ม ซัพพลาย (สาธิต)','DEMO-CLEAN-A',8,8,180.00,180,3)
    ) AS d(code,name,category,unit,min_qty,withdrawal_days,location,supplier,lot,received,issued,price,expiry_days,days_ago) LOOP
        SELECT id INTO STRICT v_supplier FROM public.inventory_suppliers
        WHERE farm_id=v_farm AND lower(btrim(name))=lower(btrim(r.supplier));

        INSERT INTO public.inventory_items(farm_id,code,name,category,unit,minimum_qty,withdrawal_days,location,created_by)
        VALUES(v_farm,r.code,r.name,r.category,r.unit,r.min_qty,r.withdrawal_days,r.location,v_user)
        ON CONFLICT (farm_id,lower(btrim(code))) DO NOTHING;
        SELECT id INTO STRICT v_item FROM public.inventory_items WHERE farm_id=v_farm AND lower(btrim(code))=lower(btrim(r.code)) FOR UPDATE;
        IF NOT EXISTS (SELECT 1 FROM public.inventory_items WHERE id=v_item AND name=r.name AND unit=r.unit AND category=r.category) THEN
            RAISE EXCEPTION 'Code % already belongs to another product. Seed cancelled.',r.code;
        END IF;
        v_key := md5('eggprompt-demo-v1|'||v_farm||'|'||r.code||'|'||r.lot||'|receipt')::uuid;
        IF EXISTS (SELECT 1 FROM public.inventory_movements WHERE farm_id=v_farm AND request_key=v_key) THEN
            CONTINUE;
        END IF;
        IF EXISTS (SELECT 1 FROM public.inventory_lots WHERE farm_id=v_farm AND item_id=v_item AND lot_number=r.lot) THEN
            RAISE EXCEPTION 'Lot % exists without the demo receipt. Seed cancelled to preserve stock.',r.lot;
        END IF;
        v_when := CURRENT_TIMESTAMP - make_interval(days=>r.days_ago);
        INSERT INTO public.inventory_lots(farm_id,item_id,lot_number,expiry,qty,unit_cost,created_at)
        VALUES(v_farm,v_item,r.lot,v_day+r.expiry_days,r.received,r.price,v_when) RETURNING id INTO v_lot;
        SELECT COALESCE(SUM(qty),0) INTO v_balance FROM public.inventory_lots WHERE farm_id=v_farm AND item_id=v_item;
        INSERT INTO public.inventory_movements(farm_id,item_id,lot_id,supplier_id,kind,qty,unit_cost,balance_after,note,request_key,created_by,created_at)
        VALUES(v_farm,v_item,v_lot,v_supplier,'RECEIPT',r.received,r.price,v_balance,'ข้อมูลสาธิต: รับสินค้าจากผู้จำหน่าย',v_key,v_user,v_when);
        IF r.issued>0 THEN
            UPDATE public.inventory_lots SET qty=qty-r.issued WHERE id=v_lot;
            v_balance:=v_balance-r.issued;
            INSERT INTO public.inventory_movements(farm_id,item_id,lot_id,kind,qty,unit_cost,balance_after,note,request_key,created_by,created_at)
            VALUES(v_farm,v_item,v_lot,'ISSUE',r.issued,r.price,v_balance,'ข้อมูลสาธิต: เบิกใช้โรงเรือน 1',
              md5('eggprompt-demo-v1|'||v_farm||'|'||r.code||'|'||r.lot||'|issue')::uuid,v_user,v_when+interval '2 hours');
        END IF;
    END LOOP;
    RAISE NOTICE 'Demo inventory is ready for farm %. Existing records were preserved.',v_farm;
END;
$demo$;
COMMIT;

-- Verification: includes demo records in all farms, identifies each farm explicitly.
SELECT i.farm_id,i.code,i.name,i.unit,i.minimum_qty AS reorder_point,
       COALESCE(SUM(l.qty),0) AS remaining_qty,COUNT(l.id) AS lots
FROM public.inventory_items i
LEFT JOIN public.inventory_lots l ON l.item_id=i.id AND l.farm_id=i.farm_id
WHERE i.code LIKE 'DEMO-%'
GROUP BY i.id ORDER BY i.farm_id,i.code;
