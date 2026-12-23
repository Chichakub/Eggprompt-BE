package com.eggprompt.backend.inventory;

import com.eggprompt.backend.exception.ApiException;
import com.eggprompt.backend.user.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import java.math.*;
import java.time.*;
import java.util.*;
import static com.eggprompt.backend.inventory.InventoryController.*;

@Service @RequiredArgsConstructor @Transactional
public class InventoryService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private static final List<String> CATEGORIES=List.of("อาหารสัตว์","ยาและวัคซีน","วิตามินและอาหารเสริม","น้ำยาฆ่าเชื้อ");
    private record Actor(User user,String farm) {}
    private ApiException bad(String message){return new ApiException(HttpStatus.BAD_REQUEST,message);}
    private ApiException conflict(String message){return new ApiException(HttpStatus.CONFLICT,message);}
    private Actor actor(String username,String scope,boolean manage){
        User u=users.findByUsernameAndDeletedAtIsNull(username).filter(User::isActive).orElseThrow(()->new ApiException(HttpStatus.UNAUTHORIZED,"ไม่พบบัญชีผู้ใช้"));
        if(!List.of("Super Admin","Farm Admin","Farm Staff","Finance Staff").contains(u.getUserRole())||(manage&&"Farm Staff".equals(u.getUserRole())))throw new ApiException(HttpStatus.FORBIDDEN,"ไม่มีสิทธิ์จัดการข้อมูลนี้");
        String farm="Super Admin".equals(u.getUserRole())?scope:u.getFarmId();
        if(farm==null||farm.isBlank())throw bad("กรุณาเลือกฟาร์มก่อนจัดการคลังสินค้า");
        if(scope!=null&&!scope.equals(farm))throw new ApiException(HttpStatus.FORBIDDEN,"ไม่มีสิทธิ์เข้าถึงฟาร์มอื่น");
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.farms WHERE farm_id=? AND deleted_at IS NULL AND is_active)",Boolean.class,farm)))throw new ApiException(HttpStatus.FORBIDDEN,"ฟาร์มไม่พร้อมใช้งาน");
        return new Actor(u,farm);
    }
    private String text(String s){return s==null||s.isBlank()?null:s.strip();}
    private void exists(String table,long id,String farm,boolean lock){
        if(jdbc.queryForList("SELECT id FROM public."+table+" WHERE id=? AND farm_id=?"+(lock?" FOR UPDATE":""),id,farm).isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"ไม่พบรายการในฟาร์มนี้");
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> suppliers(String username,String scope){
        return suppliers(username,scope,"");
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> suppliers(String username,String scope,String search){
        var a=actor(username,scope,true);
        String term=search==null?"":search.strip();
        if(term.length()>100)throw bad("คำค้นหาต้องไม่เกิน 100 ตัวอักษร");
        String sql="""
            SELECT id,name,category,contact,phone,line,address,tax_id AS "taxId",credit,payment,lead_time AS "leadTime",active
            FROM public.inventory_suppliers WHERE farm_id=?
            """;
        List<Object> args=new ArrayList<>();args.add(a.farm());
        if(!term.isEmpty()){
            String pattern="%"+term.toLowerCase(Locale.ROOT).replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%";
            sql+=" AND (lower(name) LIKE ? ESCAPE '\\' OR lower(contact) LIKE ? ESCAPE '\\' OR phone LIKE ? ESCAPE '\\' OR lower(line) LIKE ? ESCAPE '\\' OR tax_id LIKE ? ESCAPE '\\')";
            for(int i=0;i<5;i++)args.add(pattern);
        }
        return jdbc.queryForList(sql+" ORDER BY created_at DESC,id DESC",args.toArray());
    }
    public Object saveSupplier(String username,String scope,Long id,SupplierRequest r){
        var a=actor(username,scope,true);
        if(!List.of("อาหารสัตว์","ยาและวัคซีน","วิตามินและอาหารเสริม","น้ำยาฆ่าเชื้อ","ไก่รุ่น","บรรจุภัณฑ์","อุปกรณ์").contains(r.category()))throw bad("ประเภทซัพพลายเออร์ไม่ถูกต้อง");
        if(id!=null)exists("inventory_suppliers",id,a.farm(),true);
        try{
            if(id==null)id=jdbc.queryForObject("""
                INSERT INTO public.inventory_suppliers(farm_id,name,category,contact,phone,line,address,tax_id,credit,payment,lead_time,active,created_by)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id
                """,Long.class,a.farm(),r.name().strip(),r.category(),text(r.contact()),text(r.phone()),text(r.line()),text(r.address()),text(r.taxId()),text(r.credit()),text(r.payment()),text(r.leadTime()),r.active(),a.user().getUserId());
            else jdbc.update("""
                UPDATE public.inventory_suppliers SET name=?,category=?,contact=?,phone=?,line=?,address=?,tax_id=?,credit=?,payment=?,lead_time=?,active=?,updated_at=now()
                WHERE id=? AND farm_id=?
                """,r.name().strip(),r.category(),text(r.contact()),text(r.phone()),text(r.line()),text(r.address()),text(r.taxId()),text(r.credit()),text(r.payment()),text(r.leadTime()),r.active(),id,a.farm());
        }catch(org.springframework.dao.DuplicateKeyException e){throw conflict("ชื่อซัพพลายเออร์นี้มีอยู่แล้วในฟาร์ม");}
        return Map.of("id",id);
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> items(String username,String scope){
        var a=actor(username,scope,false);
        var rows=jdbc.queryForList("""
            SELECT i.id,i.code,i.name,i.category,i.unit,i.minimum_qty AS min,i.withdrawal_days AS withdrawal,i.location,i.active,
            COALESCE(SUM(l.qty),0) AS qty,COALESCE(SUM(l.qty*l.unit_cost),0) AS value,
            COALESCE(SUM(l.qty) FILTER(WHERE l.expiry < (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Bangkok')::date),0) AS "expiredQty"
            FROM public.inventory_items i LEFT JOIN public.inventory_lots l ON l.item_id=i.id AND l.farm_id=i.farm_id
            WHERE i.farm_id=? GROUP BY i.id ORDER BY i.created_at DESC,i.id DESC
            """,a.farm());
        var lots=jdbc.queryForList("""
            SELECT id,item_id AS "itemId",lot_number AS lot,expiry::text AS expiry,qty,unit_cost AS price FROM public.inventory_lots
            WHERE farm_id=? ORDER BY expiry NULLS LAST,id
            """,a.farm());
        for(var row:rows){
            var own=lots.stream().filter(l->Objects.equals(l.get("itemId"),row.get("id"))).toList();row.put("lots",own);
            var stocked=own.stream().filter(l->((BigDecimal)l.get("qty")).signum()>0).toList();
            row.put("expiry",stocked.isEmpty()?null:stocked.getFirst().get("expiry"));
            row.put("lot",stocked.isEmpty()?null:stocked.getFirst().get("lot"));
        }
        return rows;
    }
    public Object saveItem(String username,String scope,Long id,ItemRequest r){
        var a=actor(username,scope,true);if(!CATEGORIES.contains(r.category()))throw bad("หมวดหมู่สินค้าไม่ถูกต้อง");
        if(id!=null){
            exists("inventory_items",id,a.farm(),true);
            String unit=jdbc.queryForObject("SELECT unit FROM public.inventory_items WHERE id=?",String.class,id);
            if(!unit.equals(r.unit().strip())&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.inventory_movements WHERE item_id=?)",Boolean.class,id)))throw conflict("สินค้าที่มีประวัติแล้วไม่สามารถเปลี่ยนหน่วยได้ กรุณาสร้างสินค้าใหม่");
        }
        try{
            if(id==null)id=jdbc.queryForObject("""
                INSERT INTO public.inventory_items(farm_id,code,name,category,unit,minimum_qty,withdrawal_days,location,active,created_by)
                VALUES(?,?,?,?,?,?,?,?,?,?) RETURNING id
                """,Long.class,a.farm(),r.code().strip(),r.name().strip(),r.category(),r.unit().strip(),r.min(),r.withdrawal(),text(r.location()),r.active(),a.user().getUserId());
            else jdbc.update("""
                UPDATE public.inventory_items SET code=?,name=?,category=?,unit=?,minimum_qty=?,withdrawal_days=?,location=?,active=?,updated_at=now() WHERE id=? AND farm_id=?
                """,r.code().strip(),r.name().strip(),r.category(),r.unit().strip(),r.min(),r.withdrawal(),text(r.location()),r.active(),id,a.farm());
        }catch(org.springframework.dao.DuplicateKeyException e){throw conflict("รหัสสินค้านี้มีอยู่แล้วในฟาร์ม");}
        return Map.of("id",id);
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> movements(String username,String scope){
        var a=actor(username,scope,false);
        return jdbc.queryForList("""
            SELECT m.id,m.item_id AS "itemId",m.lot_id AS "lotId",i.name,i.unit,m.kind,m.qty,m.unit_cost AS price,
            m.balance_after AS "balanceAfter",m.note,m.created_at AS "createdAt",u.username AS recorder,
            l.lot_number AS lot,s.name AS "supplierName",m.supplier_id AS "supplierId"
            FROM public.inventory_movements m JOIN public.inventory_items i ON i.id=m.item_id
            JOIN public.inventory_lots l ON l.id=m.lot_id JOIN public.users u ON u.user_id=m.created_by
            LEFT JOIN public.inventory_suppliers s ON s.id=m.supplier_id
            WHERE m.farm_id=? ORDER BY m.created_at DESC,m.id DESC LIMIT 100
            """,a.farm());
    }
    public Object move(String username,String scope,MovementRequest r){
        boolean receipt="RECEIPT".equals(r.kind());
        if(!receipt&&!"ISSUE".equals(r.kind()))throw bad("ประเภทรายการไม่ถูกต้อง");
        var a=actor(username,scope,receipt);
        // Serializes identical idempotency keys, including requests for different items.
        jdbc.queryForObject("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(?,0))) l",Integer.class,a.farm()+":"+r.requestKey());
        var previous=jdbc.queryForList("SELECT * FROM public.inventory_movements WHERE farm_id=? AND request_key=?",a.farm(),r.requestKey());
        if(!previous.isEmpty()){
            var p=previous.getFirst();
            if(((Number)p.get("created_by")).intValue()!=a.user().getUserId()||((Number)p.get("item_id")).longValue()!=r.itemId()||!r.kind().equals(p.get("kind"))||((BigDecimal)p.get("qty")).compareTo(r.qty())!=0||!Objects.equals(p.get("note"),r.note().strip()))throw conflict("รหัสคำขอนี้ถูกใช้กับรายการอื่นแล้ว");
            if(receipt){
                var lot=jdbc.queryForMap("SELECT lot_number,expiry FROM public.inventory_lots WHERE id=?",p.get("lot_id"));
                if(r.price()==null||((BigDecimal)p.get("unit_cost")).compareTo(r.price())!=0
                    ||!Objects.equals(p.get("supplier_id"),r.supplierId())||!Objects.equals(lot.get("lot_number"),text(r.lot()))
                    ||!Objects.equals(lot.get("expiry"),r.expiry()==null?null:java.sql.Date.valueOf(r.expiry())))throw conflict("รหัสคำขอนี้ถูกใช้กับรายการอื่นแล้ว");
            }else if(!Objects.equals(p.get("lot_id"),r.lotId()))throw conflict("รหัสคำขอนี้ถูกใช้กับรายการอื่นแล้ว");
            return Map.of("id",p.get("id"),"replayed",true);
        }
        exists("inventory_items",r.itemId(),a.farm(),true);
        if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT active FROM public.inventory_items WHERE id=?",Boolean.class,r.itemId())))throw conflict("สินค้านี้ปิดใช้งานอยู่");
        if(r.supplierId()!=null){exists("inventory_suppliers",r.supplierId(),a.farm(),true);if(!Boolean.TRUE.equals(jdbc.queryForObject("SELECT active FROM public.inventory_suppliers WHERE id=?",Boolean.class,r.supplierId())))throw conflict("ซัพพลายเออร์นี้ปิดใช้งานอยู่");}
        Long lotId;BigDecimal cost;
        if(receipt){
            if(text(r.lot())==null||r.price()==null)throw bad("กรอกเลขล็อตและราคาต่อหน่วย");
            if(r.expiry()!=null&&r.expiry().isBefore(LocalDate.now(ZoneId.of("Asia/Bangkok")) ))throw bad("ไม่สามารถรับสินค้าที่หมดอายุแล้ว");
            var lots=jdbc.queryForList("SELECT * FROM public.inventory_lots WHERE farm_id=? AND item_id=? AND lot_number=? FOR UPDATE",a.farm(),r.itemId(),r.lot().strip());
            if(lots.isEmpty()){
                lotId=jdbc.queryForObject("INSERT INTO public.inventory_lots(farm_id,item_id,lot_number,expiry,qty,unit_cost) VALUES(?,?,?,?,?,?) RETURNING id",Long.class,a.farm(),r.itemId(),r.lot().strip(),r.expiry(),r.qty(),r.price());
            }else{
                var lot=lots.getFirst();lotId=((Number)lot.get("id")).longValue();
                if(!Objects.equals(lot.get("expiry"),r.expiry()==null?null:java.sql.Date.valueOf(r.expiry())))throw conflict("ล็อตเดิมมีวันหมดอายุไม่ตรงกัน");
                BigDecimal old=(BigDecimal)lot.get("qty"),total=old.add(r.qty());
                BigDecimal average=old.multiply((BigDecimal)lot.get("unit_cost")).add(r.qty().multiply(r.price())).divide(total,4,RoundingMode.HALF_UP);
                jdbc.update("UPDATE public.inventory_lots SET qty=?,unit_cost=? WHERE id=?",total,average,lotId);
            }
            cost=r.price();
        }else{
            if(r.lotId()==null)throw bad("กรุณาเลือกล็อตที่ต้องการเบิก");
            var lots=jdbc.queryForList("SELECT * FROM public.inventory_lots WHERE id=? AND item_id=? AND farm_id=? FOR UPDATE",r.lotId(),r.itemId(),a.farm());
            if(lots.isEmpty())throw new ApiException(HttpStatus.NOT_FOUND,"ไม่พบล็อตของสินค้านี้");
            var lot=lots.getFirst();lotId=r.lotId();cost=(BigDecimal)lot.get("unit_cost");
            if(lot.get("expiry")!=null&&((java.sql.Date)lot.get("expiry")).toLocalDate().isBefore(LocalDate.now(ZoneId.of("Asia/Bangkok"))))throw conflict("ไม่สามารถเบิกสินค้าที่หมดอายุแล้ว");
            if(((BigDecimal)lot.get("qty")).compareTo(r.qty())<0)throw conflict("ยอดคงเหลือในล็อตไม่เพียงพอ");
            jdbc.update("UPDATE public.inventory_lots SET qty=qty-? WHERE id=?",r.qty(),lotId);
        }
        BigDecimal balance=jdbc.queryForObject("SELECT COALESCE(SUM(qty),0) FROM public.inventory_lots WHERE item_id=? AND farm_id=?",BigDecimal.class,r.itemId(),a.farm());
        Long id=jdbc.queryForObject("""
            INSERT INTO public.inventory_movements(farm_id,item_id,lot_id,supplier_id,kind,qty,unit_cost,balance_after,note,request_key,created_by)
            VALUES(?,?,?,?,?,?,?,?,?,?,?) RETURNING id
            """,Long.class,a.farm(),r.itemId(),lotId,receipt?r.supplierId():null,r.kind(),r.qty(),cost,balance,r.note().strip(),r.requestKey(),a.user().getUserId());
        return Map.of("id",id,"balanceAfter",balance);
    }
}
