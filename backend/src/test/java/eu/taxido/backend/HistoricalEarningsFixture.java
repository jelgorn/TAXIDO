package eu.taxido.backend;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.repository.BookingRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Genuine pre-V36 synthetic ledger import; no application mock, provider call or live financial claim. */
final class HistoricalEarningsFixture {
    record Driver(UUID account,UUID id,UUID vehicle,String email) { }
    record Entry(UUID booking,UUID driver,String method,String paymentStatus) { }
    final UUID admin=UUID.randomUUID(),customer=UUID.randomUUID(),profile=UUID.randomUUID(),tariff=UUID.randomUUID();
    final Driver driver=driver("one"),foreign=driver("foreign");
    final List<Entry> entries=new ArrayList<>();
    String beforeUpgrade;
    private static final Instant CREATED=Instant.parse("2026-10-24T10:00:00Z");
    private Driver driver(String name) {UUID account=UUID.randomUUID();return new Driver(account,UUID.randomUUID(),UUID.randomUUID(),"historical-"+name+"-"+account+"@example.test");}
    private static Timestamp stamp(Instant at) {return Timestamp.from(at);}
    private static byte[] key() {byte[] result=new byte[32];new java.security.SecureRandom().nextBytes(result);return result;}
    void seed(JdbcTemplate db) {
        seed(db,()->{
            for(String status:List.of("UNSETTLED","DEMO_SUCCEEDED","DEMO_REJECTED","UNKNOWN"))ride(db,driver,"CASH",status);
            ride(db,driver,"CARD","DEMO_AUTHORIZED");ride(db,foreign,"CASH","DEMO_SUCCEEDED");
        });
        beforeUpgrade=fingerprint(db);
    }
    void seedSettledRides(JdbcTemplate db,int count) {
        seed(db,()->{});
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        for (int offset=0;offset<count;offset+=50) {
            int batch=Math.min(50,count-offset);
            tx.executeWithoutResult(ignored->{
                for (int i=0;i<batch;i++) ride(db,driver,"CASH","DEMO_SUCCEEDED",CREATED.plusSeconds(6L*(entries.size()+1)));
            });
        }
    }
    private void seed(JdbcTemplate db,Runnable rides) {
        new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource())).executeWithoutResult(tx->{
            account(db,admin,"historical-admin-"+admin+"@example.test","ADMIN");account(db,customer,"historical-customer-"+customer+"@example.test","CUSTOMER");
            db.update("INSERT INTO taxido.customer_profile(id,account_id,first_name,last_name,phone_number,created_at,updated_at) VALUES (?,?,'Historical','Fixture','+421900000000',?,?)",profile,customer,stamp(CREATED),stamp(CREATED));
            for(var d:List.of(driver,foreign)) {
                account(db,d.account(),d.email(),"DRIVER");
                db.update("INSERT INTO taxido.driver_profile(id,account_id,approval_status,online,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'APPROVED',true,?,?,?,?)",d.id(),d.account(),admin,stamp(CREATED),stamp(CREATED),stamp(CREATED));
                db.update("INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,active,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'Historical','Fixture',4,'ECONOMY','APPROVED',true,?,?,?,?)",d.vehicle(),"HIST"+d.vehicle().toString().substring(0,6).toUpperCase(java.util.Locale.ROOT),admin,stamp(CREATED),stamp(CREATED),stamp(CREATED));
                db.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),d.id(),d.vehicle(),admin,stamp(CREATED));
                db.update("INSERT INTO taxido.earning_account(id,driver_id,account_id,created_at) VALUES (?,?,?,?)",UUID.randomUUID(),d.id(),d.account(),stamp(CREATED));
            }
            db.update("INSERT INTO taxido.pricing_tariff_version(id,version_number,service_type,vehicle_category,currency,algorithm,entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,valid_from,valid_until,status,created_by,created_at,activated_by,activated_at,retired_by,retired_at) VALUES (?,991,'TAXI','ECONOMY','EUR','LEGACY_KM_MIN_V1',0,0,0,1,1,0,23,?,?,'RETIRED',?,?,?,?,?,?)",tariff,stamp(CREATED),stamp(CREATED.plusSeconds(86400)),admin,stamp(CREATED),admin,stamp(CREATED),admin,stamp(CREATED.plusSeconds(86400)));
            db.update("INSERT INTO taxido.earning_commission_policy(version,rate,currency,rounding,created_at) VALUES ('SYNTHETIC_HISTORY_V1',.12345678,'EUR','HALF_UP',?)",stamp(CREATED));
            rides.run();
        });
    }
    private void account(JdbcTemplate db,UUID id,String email,String role) {
        db.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",id,email,stamp(CREATED),stamp(CREATED));
        db.update("INSERT INTO taxido.identity_credentials VALUES (?,'{pbkdf2@SpringSecurity_v5_8}SQL_FIXTURE_NOT_AUTHENTICATABLE')",id);db.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
    }
    private void ride(JdbcTemplate db,Driver d,String method,String status) {
        ride(db,d,method,status,CREATED.plusSeconds(60L*(entries.size()+1)));
    }
    private void ride(JdbcTemplate db,Driver d,String method,String status,Instant at) {
        UUID booking=UUID.randomUUID(),quote=UUID.randomUUID(),payment=UUID.randomUUID(),reference=UUID.randomUUID(),intent=method.equals("CARD")?UUID.randomUUID():null;
        Instant completed=at.plusSeconds(4);
        String snapshot="{\"quoteId\":\""+quote+"\",\"ownerAccountId\":\""+customer+"\",\"tariff\":{\"id\":\""+tariff+"\",\"vehicleCategory\":\"ECONOMY\",\"serviceType\":\"TAXI\"},\"currency\":\"EUR\",\"createdAt\":\""+at+"\",\"expiresAt\":\""+at.plusSeconds(300)+"\",\"breakdown\":{\"netTotal\":6,\"vatTotal\":1.38,\"grossTotal\":7.38}}";
        db.update("INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',6,1.38,7.38,?::jsonb)",quote,customer,tariff,stamp(at),stamp(at.plusSeconds(300)),snapshot);
        if(intent!=null) {
            db.update("INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) VALUES (?,?,?,?,7.38,'EUR','PENDING_AUTHORIZATION',?,?,?,?)",intent,customer,quote,tariff,stamp(at),stamp(at.plusSeconds(300)),key(),reference);
            intentEvent(db,intent,"CREATE",null,at);
            db.update("UPDATE taxido.payment_intent SET status='UNKNOWN',revision=1 WHERE id=?",intent);intentEvent(db,intent,"AUTHORIZE_STARTED",null,at);
            db.update("UPDATE taxido.payment_intent SET status='AUTHORIZED',authorized_at=?,revision=2 WHERE id=?",stamp(at),intent);intentEvent(db,intent,"AUTHORIZE_RESULT","SUCCESS",at);
        }
        db.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline,payment_intent_id) VALUES (?,?,?,?,'SEARCHING',?,?,'Historical Fixture','+421900000000',?,'ECONOMY','EUR',6,1.38,7.38,?::jsonb,?,?)",booking,profile,customer,quote,method,stamp(at),tariff,snapshot,stamp(at.plusSeconds(600)),intent);
        var bookings=new BookingRepository(db,new ObjectMapper());bookings.audit(booking,customer,at);
        for(int n=0;n<2;n++)db.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),booking,n,n==0?"PICKUP":"DROPOFF",48.1+n*.1,17.1+n*.1);
        db.update("INSERT INTO taxido.payment_record(id,booking_id,method,mode,quote_id,tariff_version_id,amount,currency,status,created_at,intent_id) VALUES (?,?,?,'DEMO',?,?,7.38,'EUR','UNSETTLED',?,?)",payment,booking,method,quote,tariff,stamp(at),intent);
        paymentEvent(db,payment,"CREATE","UNSETTLED","INTERNAL_UAT",reference,at);
        if(intent!=null) {
            db.update("UPDATE taxido.payment_record SET status='DEMO_AUTHORIZED',authorized_at=?,revision=1 WHERE id=?",stamp(at),payment);paymentEvent(db,payment,"AUTHORIZE","DEMO_AUTHORIZED","INTENT_BINDING",reference,at);
            db.update("UPDATE taxido.payment_intent SET status='BOOKING_CREATED',booking_id=?,revision=3 WHERE id=?",booking,intent);intentEvent(db,intent,"BOOKING_CREATED",null,at);
        }
        UUID offer=UUID.randomUUID(),reservation=UUID.randomUUID();UUID assignment=db.queryForObject("SELECT id FROM taxido.driver_vehicle_assignment WHERE driver_id=?",UUID.class,d.id());
        db.update("INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,route_preview,vehicle_category) VALUES (?,?,?,?,?,'OFFERED',?,?,'[{\"position\":0,\"kind\":\"PICKUP\",\"latitude\":48.1,\"longitude\":17.1},{\"position\":1,\"kind\":\"DROPOFF\",\"latitude\":48.2,\"longitude\":17.2}]','ECONOMY')",offer,booking,d.id(),d.vehicle(),assignment,stamp(at),stamp(at.plusSeconds(120)));
        offerAudit(db,offer,d.id(),null,"OFFERED","SYSTEM",at);
        db.update("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",reservation,booking,d.id(),d.vehicle(),offer,stamp(at.plusSeconds(1)));
        db.update("UPDATE taxido.dispatch_offer SET status='ACCEPTED',responded_at=?,closed_at=?,reason_code='DRIVER_ACCEPTED' WHERE id=?",stamp(at.plusSeconds(1)),stamp(at.plusSeconds(1)),offer);offerAudit(db,offer,d.id(),"OFFERED","ACCEPTED","DRIVER",at.plusSeconds(1));
        db.update("UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",booking);bookings.assignmentAudit(booking,d.account(),d.id(),reservation,at.plusSeconds(1));
        db.update("UPDATE taxido.booking SET status='ARRIVED',arrived_at=? WHERE id=?",stamp(at.plusSeconds(2)),booking);ArrivalFixture.historicalAudit(db,booking,d.account(),d.id(),reservation,at.plusSeconds(2));
        db.update("UPDATE taxido.booking SET status='IN_PROGRESS',started_at=? WHERE id=?",stamp(at.plusSeconds(3)),booking);bookings.startAudit(booking,d.account(),d.id(),reservation,at.plusSeconds(3));
        db.update("UPDATE taxido.booking SET status='COMPLETED',completed_at=? WHERE id=?",stamp(completed),booking);bookings.completionAudit(booking,d.account(),d.id(),reservation,completed);
        db.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason='RIDE_COMPLETED' WHERE id=?",stamp(completed),reservation);
        db.update("INSERT INTO taxido.dispatch_capacity_release_audit(id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code) VALUES (?,?,?,?,?,?,'RIDE_COMPLETED')",UUID.randomUUID(),reservation,booking,d.id(),d.account(),stamp(completed));
        UUID earning=UUID.randomUUID();
        db.update("INSERT INTO taxido.driver_earning(id,earning_account_id,booking_id,reservation_id,driver_id,vehicle_id,accepted_offer_id,quote_id,tariff_version_id,payment_method,gross_amount,currency,policy_version,commission_rate,rounding,platform_commission,driver_earning,completed_at,created_at) SELECT ?,a.id,b.id,r.id,r.driver_id,r.vehicle_id,r.accepted_offer_id,b.quote_id,b.tariff_version_id,b.payment_method,b.gross_total,b.currency,'SYNTHETIC_HISTORY_V1',.12345678,'HALF_UP',round(b.gross_total*.12345678,2),b.gross_total-round(b.gross_total*.12345678,2),b.completed_at,b.completed_at FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id JOIN taxido.earning_account a ON a.driver_id=r.driver_id WHERE b.id=?",earning,booking);
        db.update("INSERT INTO taxido.earning_event VALUES (?,?,1,'EARNING_RECORDED',?,NULL,NULL)",UUID.randomUUID(),earning,stamp(completed));
        if(!status.equals("UNSETTLED") && !status.equals("DEMO_AUTHORIZED")) {
            db.update("UPDATE taxido.payment_record SET status=?,settled_at=?,revision=revision+1 WHERE id=?",status,status.equals("DEMO_SUCCEEDED")?stamp(completed):null,payment);
            UUID event=paymentEvent(db,payment,"SETTLE",status,"DEMO_ADAPTER",reference,completed);
            if(status.equals("DEMO_SUCCEEDED"))new eu.taxido.backend.earnings.repository.EarningsRepository(db).confirm(booking,payment,event,completed);
        }
        entries.add(new Entry(booking,d.id(),method,status));
    }
    private void intentEvent(JdbcTemplate db,UUID intent,String operation,String outcome,Instant at) {db.update("INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,outcome,actor_account_id,occurred_at,key_hash,adapter_reference) SELECT ?,id,revision,?,status,?,owner_account_id,?,?,adapter_reference FROM taxido.payment_intent WHERE id=?",UUID.randomUUID(),operation,outcome,stamp(at),key(),intent);}
    private UUID paymentEvent(JdbcTemplate db,UUID payment,String operation,String status,String source,UUID reference,Instant at) {UUID id=UUID.randomUUID();db.update("INSERT INTO taxido.payment_event(id,payment_id,revision,operation,status,actor_account_id,source,key_hash,occurred_at,adapter_reference) SELECT ?,id,revision,?,?,?, ?,?,?,? FROM taxido.payment_record WHERE id=?",id,operation,status,customer,source,key(),stamp(at),reference,payment);return id;}
    private void offerAudit(JdbcTemplate db,UUID offer,UUID driver,String previous,String next,String actor,Instant at) {db.update("INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code) VALUES (?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),offer,driver,previous,next,actor,actor.equals("DRIVER")?driver:null,stamp(at),previous==null?"OFFER_CREATED":"DRIVER_ACCEPTED");}
    String fingerprint(JdbcTemplate db) {return List.of("driver_earning","earning_event","earning_commission_policy","payment_record","payment_event").stream().map(table->db.queryForObject("SELECT md5(coalesce(jsonb_agg(to_jsonb(t) ORDER BY "+(table.equals("earning_commission_policy")?"version":"id")+")::text,'')) FROM taxido."+table+" t WHERE "+(table.equals("earning_commission_policy")?"version='SYNTHETIC_HISTORY_V1'":table.equals("driver_earning")?"policy_version='SYNTHETIC_HISTORY_V1'":table.equals("earning_event")?"earning_id IN(SELECT id FROM taxido.driver_earning WHERE policy_version='SYNTHETIC_HISTORY_V1')":table.equals("payment_record")?"mode='DEMO'":"payment_id IN(SELECT id FROM taxido.payment_record WHERE mode='DEMO')"),String.class)).toList().toString();}
}
