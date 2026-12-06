-- V58. Použiť účet s oprávnením SELECT v schválenej DB.
-- Výstup obsahuje iba počty. Jeden snapshot aj pri súbežnom spracovaní.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL search_path = taxido, pg_catalog;
SELECT max(version::int) AS last_version, count(*) FILTER (WHERE NOT success) AS failed
FROM flyway_schema_history WHERE version ~ '^[0-9]+$';

SELECT count(*) AS missing_quote_or_provider
FROM payment_intent i LEFT JOIN pricing_quote q ON q.id=i.quote_id
LEFT JOIN gopay_payment p ON p.intent_id=i.id
WHERE i.mode='GOPAY' AND (q.id IS NULL OR p.intent_id IS NULL);
SELECT status, count(*) FROM payment_intent WHERE mode='GOPAY' GROUP BY status;
SELECT o.kind,o.state,count(*) AS missing_provider_id
FROM gopay_operation o JOIN gopay_payment p USING(intent_id)
WHERE p.provider_payment_id IS NULL GROUP BY o.kind,o.state;
-- READY pred CREATE je normálny. Vypršaný lease má vlastnú hranicu uloženú workerom.
SELECT kind,state,count(*),min(next_attempt_at) AS oldest_due
FROM gopay_operation WHERE (state='IN_FLIGHT' AND lease_until<=now())
 OR (state='READY' AND next_attempt_at<=now()) OR state IN ('UNKNOWN','REVIEW')
GROUP BY kind,state;
SELECT count(*) AS bad_booking_link FROM payment_intent i LEFT JOIN booking b ON b.id=i.booking_id
WHERE (i.status='BOOKING_CREATED') IS DISTINCT FROM (b.id IS NOT NULL)
 OR (b.id IS NOT NULL AND b.quote_id IS DISTINCT FROM i.quote_id);
SELECT count(*) AS duplicate_identity_groups FROM
 (SELECT 1 FROM gopay_payment WHERE provider_payment_id IS NOT NULL
  GROUP BY environment,merchant_goid,provider_payment_id HAVING count(*)>1) d;
SELECT count(*) AS inconsistent_terms FROM payment_intent i JOIN pricing_quote q ON q.id=i.quote_id
JOIN gopay_payment p ON p.intent_id=i.id LEFT JOIN booking b ON b.id=i.booking_id
WHERE (i.amount,i.currency,i.tariff_version_id) IS DISTINCT FROM (q.gross_total,q.currency,q.tariff_version_id)
 OR p.amount_cents<>100*q.gross_total OR p.currency<>q.currency
 OR (b.id IS NOT NULL AND (b.gross_total,b.currency) IS DISTINCT FROM (i.amount,i.currency));
SELECT count(*) AS captured_without_completed FROM gopay_payment p JOIN payment_intent i ON i.id=p.intent_id
LEFT JOIN booking b ON b.id=i.booking_id WHERE p.captured_at IS NOT NULL AND b.status IS DISTINCT FROM 'COMPLETED';
SELECT count(*) AS completed_awaiting_verified_capture FROM booking b JOIN payment_intent i ON i.booking_id=b.id
JOIN gopay_payment p ON p.intent_id=i.id WHERE b.status='COMPLETED' AND p.captured_at IS NULL;
SELECT count(*) AS projection_conflicts FROM sandbox_earning_read e JOIN payment_intent i USING(booking_id)
JOIN gopay_payment p ON p.intent_id=i.id WHERE (e.status='CONFIRMED' AND
 (p.captured_at IS NULL OR p.provider_state IN ('REFUNDED','PARTIALLY_REFUNDED')))
 OR e.platform_commission+e.driver_earning<>e.gross_amount;
SELECT count(*) AS tariff_snapshot_conflicts FROM pricing_quote q LEFT JOIN pricing_tariff_version t
 ON t.id=q.tariff_version_id WHERE t.id IS NULL OR q.snapshot#>>'{tariff,id}' IS DISTINCT FROM t.id::text;
-- Starý neuzavretý pokus vyžaduje kontrolu vlastníka a PSP. Vek sám nepovoľuje novú platbu.
SELECT i.status,p.disposition,count(*) FROM payment_intent i JOIN gopay_payment p ON p.intent_id=i.id
WHERE i.expires_at<=now() AND i.booking_id IS NULL AND (i.status='UNKNOWN' OR p.disposition='REVIEW')
GROUP BY i.status,p.disposition;
-- V46 dovoľuje iba jeden neuzavretý budget na merchant aj po konci okna.
SELECT count(*) AS elapsed_but_unclosed_budgets FROM sandbox_financial_budget
WHERE closes_at<=now() AND closed_at IS NULL;
ROLLBACK;
