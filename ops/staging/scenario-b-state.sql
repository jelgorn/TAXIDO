BEGIN READ ONLY;
SET LOCAL ROLE taxido_app;
WITH original AS (SELECT * FROM taxido.gopay_payment WHERE provider_payment_id IN (3311227842,3311229350)),
original_rows AS (
 SELECT jsonb_build_object('provider',to_jsonb(g),'intent',to_jsonb(i),'booking',to_jsonb(b),
  'operations',(SELECT jsonb_agg(to_jsonb(o) ORDER BY o.id) FROM taxido.gopay_operation o WHERE o.intent_id=g.intent_id),
  'observations',(SELECT jsonb_agg(to_jsonb(o) ORDER BY o.id) FROM taxido.gopay_observation o WHERE o.intent_id=g.intent_id),
  'payment',(SELECT to_jsonb(p) FROM taxido.payment_record p WHERE p.intent_id=g.intent_id),
  'events',(SELECT jsonb_agg(to_jsonb(e) ORDER BY e.id) FROM taxido.payment_event e JOIN taxido.payment_record p ON p.id=e.payment_id WHERE p.intent_id=g.intent_id)) AS value
 FROM original g JOIN taxido.payment_intent i ON i.id=g.intent_id LEFT JOIN taxido.booking b ON b.id=i.booking_id
), current_payment AS (SELECT * FROM taxido.gopay_payment WHERE intent_id=:intent_uuid)
SELECT json_build_object(
 'payments',(SELECT count(*) FROM taxido.gopay_payment),
 'originalFinancialSha256',(SELECT encode(sha256(convert_to(coalesce(jsonb_agg(value ORDER BY value::text)::text,''),'UTF8')),'hex') FROM original_rows),
 'originalResolved',(SELECT count(*) FROM original WHERE provider_state='CANCELED' AND voided_at IS NOT NULL AND captured_at IS NULL AND refunded_cents=0),
 'openPayments',(SELECT count(*) FROM taxido.gopay_payment WHERE provider_payment_id IS NULL OR provider_state IS NULL OR provider_state NOT IN ('PAID','CANCELED','TIMEOUTED')),
 'heldAuthorizations',(SELECT count(*) FROM taxido.gopay_payment WHERE authorized_at IS NOT NULL AND captured_at IS NULL AND voided_at IS NULL),
 'review',(SELECT count(*) FROM taxido.gopay_payment WHERE disposition<>'OPEN'),
 'pendingOperations',(SELECT count(*) FROM taxido.gopay_operation WHERE state<>'FINISHED'),
 'refunds',(SELECT count(*) FROM taxido.gopay_operation WHERE kind='REFUND'),
 'inconsistentPaid',(SELECT count(*) FROM taxido.gopay_payment g WHERE provider_state='PAID' AND (captured_at IS NULL OR voided_at IS NOT NULL OR refunded_cents<>0 OR NOT EXISTS(SELECT 1 FROM taxido.payment_record p WHERE p.intent_id=g.intent_id AND p.status='CAPTURED' AND p.amount*100=g.amount_cents AND p.currency=g.currency AND p.settled_at IS NOT NULL))),
 'providerState',(SELECT provider_state FROM current_payment),
 'creates',(SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=:intent_uuid AND kind='CREATE' AND state='FINISHED'),
 'captures',(SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=:intent_uuid AND kind='CAPTURE' AND state='FINISHED'),
 'voids',(SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=:intent_uuid AND kind='VOID'),
 'capturedReceipts',(SELECT count(*) FROM taxido.payment_record WHERE intent_id=:intent_uuid AND status='CAPTURED'),
 'voidedReceipts',(SELECT count(*) FROM taxido.payment_record WHERE intent_id=:intent_uuid AND status='VOIDED'),
 'cancelledBookings',(SELECT count(*) FROM taxido.booking b JOIN taxido.payment_intent i ON i.booking_id=b.id WHERE i.id=:intent_uuid AND b.status IN ('CANCELLED','EXPIRED','ABORTED')),
 'completedBookings',(SELECT count(*) FROM taxido.booking b JOIN taxido.payment_intent i ON i.booking_id=b.id WHERE i.id=:intent_uuid AND b.status='COMPLETED'),
 'automaticAcceptedOffers',(SELECT count(*) FROM taxido.dispatch_offer o JOIN taxido.payment_intent i ON i.booking_id=o.booking_id WHERE i.id=:intent_uuid AND o.automatic AND o.status='ACCEPTED')
 ,'automaticOffered',(SELECT count(*) FROM taxido.dispatch_offer o JOIN taxido.payment_intent i ON i.booking_id=o.booking_id WHERE i.id=:intent_uuid AND o.automatic AND o.status='OFFERED')
 ,'manualOffers',(SELECT count(*) FROM taxido.dispatch_offer o JOIN taxido.payment_intent i ON i.booking_id=o.booking_id WHERE i.id=:intent_uuid AND NOT o.automatic)
);
COMMIT;
