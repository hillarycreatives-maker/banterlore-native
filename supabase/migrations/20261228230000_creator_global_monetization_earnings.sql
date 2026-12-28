BEGIN;

CREATE TABLE IF NOT EXISTS public.bl_currency_catalog (
  currency_code text PRIMARY KEY CHECK (currency_code ~ '^[A-Z]{3}$'),
  currency_name text NOT NULL,
  symbol text NOT NULL,
  minor_units smallint NOT NULL DEFAULT 2 CHECK (minor_units BETWEEN 0 AND 4),
  is_active boolean NOT NULL DEFAULT true,
  rate_status text NOT NULL DEFAULT 'requires_review' CHECK (rate_status IN ('active','requires_review','inactive')),
  updated_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
VALUES('USD','US Dollar','
  country_code text PRIMARY KEY CHECK (country_code ~ '^[A-Z]{2}$'),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  is_supported boolean NOT NULL DEFAULT true
);

CREATE TABLE IF NOT EXISTS public.bl_exchange_rates (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  base_currency text NOT NULL DEFAULT 'USD' CHECK (base_currency='USD'),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  reference_rate numeric(24,10) NOT NULL CHECK (reference_rate > 0),
  configured_rate numeric(24,10) NOT NULL CHECK (configured_rate > 0),
  adjustment_percent numeric(12,8) NOT NULL DEFAULT 0,
  source text NOT NULL,
  source_updated_at timestamptz,
  effective_at timestamptz NOT NULL DEFAULT now(),
  created_at timestamptz NOT NULL DEFAULT now(),
  created_by uuid REFERENCES auth.users(id),
  change_reason text NOT NULL,
  is_active boolean NOT NULL DEFAULT true
);
CREATE INDEX IF NOT EXISTS bl_exchange_rates_current_idx
  ON public.bl_exchange_rates(currency_code,effective_at DESC)
  WHERE is_active;

CREATE TABLE IF NOT EXISTS public.bl_withdrawal_country_settings (
  country_code text PRIMARY KEY REFERENCES public.bl_country_currency(country_code),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  minimum_withdrawal numeric(24,8) NOT NULL CHECK (minimum_withdrawal > 0),
  payout_enabled boolean NOT NULL DEFAULT false,
  updated_at timestamptz NOT NULL DEFAULT now(),
  updated_by uuid REFERENCES auth.users(id),
  change_reason text NOT NULL DEFAULT 'Initial configuration'
);

CREATE TABLE IF NOT EXISTS public.bl_financial_policy (
  singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
  universal_withdrawal_lock boolean NOT NULL DEFAULT true,
  minimum_withdrawal_usd numeric(24,8) NOT NULL DEFAULT 10 CHECK (minimum_withdrawal_usd > 0),
  default_currency text NOT NULL DEFAULT 'USD' REFERENCES public.bl_currency_catalog(currency_code),
  updated_at timestamptz NOT NULL DEFAULT now(),
  updated_by uuid REFERENCES auth.users(id)
);
INSERT INTO public.bl_financial_policy(singleton) VALUES(true)
ON CONFLICT(singleton) DO NOTHING;

CREATE TABLE IF NOT EXISTS public.creator_wallet_preferences (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  display_country_code text REFERENCES public.bl_country_currency(country_code),
  display_currency_code text NOT NULL DEFAULT 'USD' REFERENCES public.bl_currency_catalog(currency_code),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.creator_payout_accounts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  country_code text NOT NULL REFERENCES public.bl_country_currency(country_code),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  provider text NOT NULL,
  provider_account_token text NOT NULL,
  masked_destination text NOT NULL,
  verification_status text NOT NULL DEFAULT 'pending' CHECK (verification_status IN ('pending','verified','rejected','disabled')),
  verified_by uuid REFERENCES auth.users(id),
  verified_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(user_id,provider,provider_account_token)
);
CREATE INDEX IF NOT EXISTS creator_payout_accounts_owner_idx ON public.creator_payout_accounts(user_id,verification_status);

CREATE TABLE IF NOT EXISTS public.creator_earnings_ledger (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  creator_id uuid NOT NULL REFERENCES auth.users(id),
  earning_category text NOT NULL CHECK (earning_category IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')),
  source_type text NOT NULL,
  source_transaction_id text NOT NULL,
  original_amount numeric(24,8) NOT NULL CHECK (original_amount > 0),
  original_currency text NOT NULL,
  usd_amount numeric(24,8) NOT NULL CHECK (usd_amount > 0),
  display_currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  display_amount numeric(24,8) NOT NULL CHECK (display_amount > 0),
  exchange_rate_id uuid REFERENCES public.bl_exchange_rates(id),
  transaction_status text NOT NULL DEFAULT 'confirmed' CHECK (transaction_status IN ('pending','confirmed','reversed')),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(source_type,source_transaction_id,earning_category)
);
CREATE INDEX IF NOT EXISTS creator_earnings_ledger_owner_idx ON public.creator_earnings_ledger(creator_id,created_at DESC);
CREATE INDEX IF NOT EXISTS creator_earnings_ledger_status_idx ON public.creator_earnings_ledger(creator_id,transaction_status);

CREATE TABLE IF NOT EXISTS public.creator_monetization_entitlements (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  pathway text NOT NULL CHECK (pathway IN ('permanent_verification','standard_eligibility')),
  starts_at timestamptz NOT NULL,
  unlocks_at timestamptz NOT NULL,
  unlocked_at timestamptz,
  status text NOT NULL DEFAULT 'waiting' CHECK (status IN ('waiting','unlocked','revoked')),
  source_badge_id uuid REFERENCES public.verification_badges(id),
  identity_application_id uuid REFERENCES public.badge_identity_applications(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK (unlocks_at >= starts_at)
);

CREATE TABLE IF NOT EXISTS public.withdrawal_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id),
  payout_account_id uuid NOT NULL REFERENCES public.creator_payout_accounts(id),
  amount_usd numeric(24,8) NOT NULL CHECK (amount_usd > 0),
  amount_local numeric(24,8) NOT NULL CHECK (amount_local > 0),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  exchange_rate_id uuid NOT NULL REFERENCES public.bl_exchange_rates(id),
  idempotency_key uuid NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','completed','failed','reversed','cancelled')),
  provider_reference text,
  failure_reason text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  completed_at timestamptz,
  UNIQUE(user_id,idempotency_key)
);
CREATE INDEX IF NOT EXISTS withdrawal_requests_owner_idx ON public.withdrawal_requests(user_id,created_at DESC);

-- Currency reference snapshot: ExchangeRate-API, USD base, 2026-12-28 00:02:31 UTC.
-- KES is deliberately configured at 131.00 (creator-favourable) against the 130.020044 reference.
WITH rates AS (
  SELECT * FROM jsonb_each_text('{
    "USD":1,"AED":3.6725,"AFN":66.740382,"ALL":83.598156,"AMD":357.134755,"ANG":1.79,"AOA":924.792223,
    "ARS":1629.9277,"AUD":1.536095,"AWG":1.79,"AZN":1.700042,"BAM":1.828077,"BBD":2,"BDT":125.192794,
    "BGN":1.828077,"BHD":0.376,"BIF":3010.986861,"BMD":1,"BND":1.299299,"BOB":11.670941,"BRL":5.648619,
    "BSD":1,"BTN":93.000236,"BWP":14.479168,"BYN":3.006863,"BZD":2,"CAD":1.434428,"CDF":2304.259345,
    "CHF":0.86279,"CLF":0.025643,"CLP":1013.561413,"CNY":6.685703,"COP":3402.657497,"CRC":443.14939,
    "CUP":24,"CVE":103.062583,"CZK":22.856829,"DJF":177.721,"DKK":6.983568,"DOP":60.792451,"DZD":140.089661,
    "EGP":53.881528,"ERN":15,"ETB":161.347847,"EUR":0.934731,"FJD":2.318275,"FKP":0.781959,"GBP":0.782006,
    "GEL":2.585038,"GHS":12.029993,"GIP":0.781959,"GMD":74.798276,"GNF":8882.116923,"GTQ":7.656123,
    "GYD":209.528485,"HKD":7.838242,"HNL":26.84034,"HTG":131.242137,"HUF":341.675913,"IDR":18438.856186,
    "ILS":3.291817,"INR":92.997585,"IQD":1512.890194,"IRR":2006076.688435,"ISK":126.885208,"JMD":158.598282,
    "JOD":0.709,"JPY":161.920312,"KES":130.020044,"KGS":87.466434,"KHR":4079.839067,"KMF":459.83283,
    "KRW":1333.804212,"KWD":0.311233,"KYD":0.833333,"KZT":456.20175,"LAK":22485.055042,"LBP":89500,
    "LKR":333.355399,"LRD":161.003606,"LSL":17.743993,"LYD":6.527727,"MAD":10.292844,"MDL":18.738572,
    "MGA":4627.289422,"MKD":57.357338,"MMK":2098.320629,"MNT":3610.885386,"MOP":8.073363,"MRU":41.078366,
    "MUR":47.439661,"MVR":15.437012,"MWK":1735.024287,"MXN":19.861326,"MYR":4.159219,"MZN":63.915772,
    "NAD":17.743993,"NGN":1395.698493,"NIO":36.79456,"NOK":9.954334,"NPR":148.800377,"NZD":1.854924,
    "OMR":0.384497,"PAB":1,"PEN":3.491443,"PGK":4.5255,"PHP":64.118744,"PKR":276.637937,"PLN":4.136778,
    "PYG":6190.234617,"QAR":3.64,"RON":4.998266,"RSD":110.008105,"RUB":82.017339,"RWF":1478.554212,
    "SAR":3.75,"SBD":8.126458,"SCR":14.560142,"SDG":458.581316,"SEK":10.496325,"SGD":1.299353,"SLE":23.458501,
    "SOS":571.108392,"SRD":37.413878,"SSP":6171.488572,"STN":22.899681,"SZL":17.743993,"THB":34.003827,
    "TJS":9.252711,"TMT":3.499797,"TND":3.119462,"TOP":2.428387,"TRY":51.650732,"TTD":6.791689,
    "TWD":33.04747,"TZS":2810.083143,"UAH":44.89187,"UGX":4294.275263,"UYU":41.416988,"UZS":12303.855735,
    "VES":949.2226,"VND":25920.443186,"VUV":122.775017,"WST":2.824657,"XAF":613.11044,"XCD":2.7,
    "XOF":613.11044,"XPF":111.537334,"YER":236.489844,"ZAR":17.74423,"ZMW":22.712557,"ZWG":26.3563
  }'::jsonb)
), currency_rows AS (
  SELECT key AS code, value::numeric AS rate FROM rates
)
INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
SELECT code, code,
  CASE code WHEN 'USD' THEN '$' WHEN 'KES' THEN 'KSh' WHEN 'UGX' THEN 'USh' WHEN 'TZS' THEN 'TSh'
    WHEN 'NGN' THEN '₦' WHEN 'GHS' THEN 'GH₵' WHEN 'GBP' THEN '£' WHEN 'ZAR' THEN 'R'
    WHEN 'RWF' THEN 'FRw' WHEN 'ETB' THEN 'Br' WHEN 'CAD' THEN 'C$' WHEN 'AUD' THEN 'A$'
    WHEN 'INR' THEN '₹' WHEN 'JPY' THEN '¥' WHEN 'EUR' THEN '€' WHEN 'AED' THEN 'د.إ'
    WHEN 'GEL' THEN '₾' WHEN 'TRY' THEN '₺' WHEN 'BRL' THEN 'R$' WHEN 'CNY' THEN '¥'
    WHEN 'CHF' THEN 'CHF' WHEN 'XAF' THEN 'FCFA' WHEN 'XOF' THEN 'CFA' WHEN 'XPF' THEN '₣'
    ELSE code END,
  CASE WHEN code IN ('BIF','CLP','DJF','GNF','ISK','JPY','KMF','KRW','PYG','RWF','UGX','VND','VUV','XAF','XOF','XPF') THEN 0
       WHEN code IN ('BHD','IQD','JOD','KWD','LYD','OMR','TND') THEN 3 ELSE 2 END,
  true,'active'
FROM currency_rows
ON CONFLICT(currency_code) DO UPDATE SET
  symbol=EXCLUDED.symbol,minor_units=EXCLUDED.minor_units,is_active=true,rate_status='active',updated_at=now();

-- Add country-to-currency mappings from the ISO 3166 / ISO 4217 country-to-currency dataset.
WITH country_map(country_code,currency_code) AS (VALUES
('AD','EUR'),('AE','AED'),('AF','AFN'),('AG','XCD'),('AI','XCD'),('AL','ALL'),('AM','AMD'),('AN','ANG'),
('AO','AOA'),('AQ','USD'),('AR','ARS'),('AS','USD'),('AT','EUR'),('AU','AUD'),('AW','AWG'),('AX','EUR'),
('AZ','AZN'),('BA','BAM'),('BB','BBD'),('BD','BDT'),('BE','EUR'),('BF','XOF'),('BG','EUR'),('BH','BHD'),
('BI','BIF'),('BJ','XOF'),('BL','EUR'),('BM','BMD'),('BN','BND'),('BO','BOB'),('BQ','USD'),('BR','BRL'),
('BS','BSD'),('BT','BTN'),('BV','NOK'),('BW','BWP'),('BY','BYN'),('BZ','BZD'),('CA','CAD'),('CC','AUD'),
('CD','CDF'),('CF','XAF'),('CG','XAF'),('CH','CHF'),('CI','XOF'),('CK','NZD'),('CL','CLP'),('CM','XAF'),
('CN','CNY'),('CO','COP'),('CR','CRC'),('CU','CUP'),('CV','CVE'),('CW','XCG'),('CX','AUD'),('CY','EUR'),
('CZ','CZK'),('DE','EUR'),('DJ','DJF'),('DK','DKK'),('DM','XCD'),('DO','DOP'),('DZ','DZD'),('EC','USD'),
('EE','EUR'),('EG','EGP'),('EH','MAD'),('ER','ERN'),('ES','EUR'),('ET','ETB'),('FI','EUR'),('FJ','FJD'),
('FK','FKP'),('FM','USD'),('FO','DKK'),('FR','EUR'),('GA','XAF'),('GB','GBP'),('GD','XCD'),('GE','GEL'),
('GF','EUR'),('GG','GBP'),('GH','GHS'),('GI','GIP'),('GL','DKK'),('GM','GMD'),('GN','GNF'),('GP','EUR'),
('GQ','XAF'),('GR','EUR'),('GS','FKP'),('GT','GTQ'),('GU','USD'),('GW','XOF'),('GY','GYD'),('HK','HKD'),
('HM','AUD'),('HN','HNL'),('HR','EUR'),('HT','HTG'),('HU','HUF'),('ID','IDR'),('IE','EUR'),('IL','ILS'),
('IM','GBP'),('IN','INR'),('IO','USD'),('IQ','IQD'),('IR','IRR'),('IS','ISK'),('IT','EUR'),('JE','GBP'),
('JM','JMD'),('JO','JOD'),('JP','JPY'),('KE','KES'),('KG','KGS'),('KH','KHR'),('KI','AUD'),('KM','KMF'),
('KN','XCD'),('KP','KPW'),('KR','KRW'),('KW','KWD'),('KY','KYD'),('KZ','KZT'),('LA','LAK'),('LB','LBP'),
('LC','XCD'),('LI','CHF'),('LK','LKR'),('LR','LRD'),('LS','LSL'),('LT','EUR'),('LU','EUR'),('LV','EUR'),
('LY','LYD'),('MA','MAD'),('MC','EUR'),('MD','MDL'),('ME','EUR'),('MF','EUR'),('MG','MGA'),('MH','USD'),
('MK','MKD'),('ML','XOF'),('MM','MMK'),('MN','MNT'),('MO','MOP'),('MP','USD'),('MQ','EUR'),('MR','MRU'),
('MS','XCD'),('MT','EUR'),('MU','MUR'),('MV','MVR'),('MW','MWK'),('MX','MXN'),('MY','MYR'),('MZ','MZN'),
('NA','NAD'),('NC','XPF'),('NE','XOF'),('NF','AUD'),('NG','NGN'),('NI','NIO'),('NL','EUR'),('NO','NOK'),
('NP','NPR'),('NR','AUD'),('NU','NZD'),('NZ','NZD'),('OM','OMR'),('PA','PAB'),('PE','PEN'),('PF','XPF'),
('PG','PGK'),('PH','PHP'),('PK','PKR'),('PL','PLN'),('PM','EUR'),('PN','NZD'),('PR','USD'),('PS','ILS'),
('PT','EUR'),('PW','USD'),('PY','PYG'),('QA','QAR'),('RE','EUR'),('RO','RON'),('RS','RSD'),('RU','RUB'),
('RW','RWF'),('SA','SAR'),('SB','SBD'),('SC','SCR'),('SD','SDG'),('SE','SEK'),('SG','SGD'),('SH','SHP'),
('SI','EUR'),('SJ','NOK'),('SK','EUR'),('SL','SLE'),('SM','EUR'),('SN','XOF'),('SO','SOS'),('SR','SRD'),
('SS','SSP'),('ST','STN'),('SV','USD'),('SX','XCG'),('SY','SYP'),('SZ','SZL'),('TC','USD'),('TD','XAF'),
('TF','EUR'),('TG','XOF'),('TH','THB'),('TJ','TJS'),('TK','NZD'),('TL','USD'),('TM','TMT'),('TN','TND'),
('TO','TOP'),('TR','TRY'),('TT','TTD'),('TV','AUD'),('TW','TWD'),('TZ','TZS'),('UA','UAH'),('UG','UGX'),
('UM','USD'),('US','USD'),('UY','UYU'),('UZ','UZS'),('VA','EUR'),('VC','XCD'),('VE','VES'),('VG','USD'),
('VI','USD'),('VN','VND'),('VU','VUV'),('WF','XPF'),('WS','WST'),('XK','EUR'),('YE','YER'),('YT','EUR'),
('ZA','ZAR'),('ZM','ZMW'),('ZW','ZWG')
)
INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
SELECT DISTINCT cm.currency_code,cm.currency_code,cm.currency_code,2,true,'requires_review'
FROM country_map cm
ON CONFLICT(currency_code) DO NOTHING;
WITH country_map(country_code,currency_code) AS (VALUES
('AD','EUR'),('AE','AED'),('AF','AFN'),('AG','XCD'),('AI','XCD'),('AL','ALL'),('AM','AMD'),('AN','ANG'),
('AO','AOA'),('AQ','USD'),('AR','ARS'),('AS','USD'),('AT','EUR'),('AU','AUD'),('AW','AWG'),('AX','EUR'),
('AZ','AZN'),('BA','BAM'),('BB','BBD'),('BD','BDT'),('BE','EUR'),('BF','XOF'),('BG','EUR'),('BH','BHD'),
('BI','BIF'),('BJ','XOF'),('BL','EUR'),('BM','BMD'),('BN','BND'),('BO','BOB'),('BQ','USD'),('BR','BRL'),
('BS','BSD'),('BT','BTN'),('BV','NOK'),('BW','BWP'),('BY','BYN'),('BZ','BZD'),('CA','CAD'),('CC','AUD'),
('CD','CDF'),('CF','XAF'),('CG','XAF'),('CH','CHF'),('CI','XOF'),('CK','NZD'),('CL','CLP'),('CM','XAF'),
('CN','CNY'),('CO','COP'),('CR','CRC'),('CU','CUP'),('CV','CVE'),('CW','XCG'),('CX','AUD'),('CY','EUR'),
('CZ','CZK'),('DE','EUR'),('DJ','DJF'),('DK','DKK'),('DM','XCD'),('DO','DOP'),('DZ','DZD'),('EC','USD'),
('EE','EUR'),('EG','EGP'),('EH','MAD'),('ER','ERN'),('ES','EUR'),('ET','ETB'),('FI','EUR'),('FJ','FJD'),
('FK','FKP'),('FM','USD'),('FO','DKK'),('FR','EUR'),('GA','XAF'),('GB','GBP'),('GD','XCD'),('GE','GEL'),
('GF','EUR'),('GG','GBP'),('GH','GHS'),('GI','GIP'),('GL','DKK'),('GM','GMD'),('GN','GNF'),('GP','EUR'),
('GQ','XAF'),('GR','EUR'),('GS','FKP'),('GT','GTQ'),('GU','USD'),('GW','XOF'),('GY','GYD'),('HK','HKD'),
('HM','AUD'),('HN','HNL'),('HR','EUR'),('HT','HTG'),('HU','HUF'),('ID','IDR'),('IE','EUR'),('IL','ILS'),
('IM','GBP'),('IN','INR'),('IO','USD'),('IQ','IQD'),('IR','IRR'),('IS','ISK'),('IT','EUR'),('JE','GBP'),
('JM','JMD'),('JO','JOD'),('JP','JPY'),('KE','KES'),('KG','KGS'),('KH','KHR'),('KI','AUD'),('KM','KMF'),
('KN','XCD'),('KP','KPW'),('KR','KRW'),('KW','KWD'),('KY','KYD'),('KZ','KZT'),('LA','LAK'),('LB','LBP'),
('LC','XCD'),('LI','CHF'),('LK','LKR'),('LR','LRD'),('LS','LSL'),('LT','EUR'),('LU','EUR'),('LV','EUR'),
('LY','LYD'),('MA','MAD'),('MC','EUR'),('MD','MDL'),('ME','EUR'),('MF','EUR'),('MG','MGA'),('MH','USD'),
('MK','MKD'),('ML','XOF'),('MM','MMK'),('MN','MNT'),('MO','MOP'),('MP','USD'),('MQ','EUR'),('MR','MRU'),
('MS','XCD'),('MT','EUR'),('MU','MUR'),('MV','MVR'),('MW','MWK'),('MX','MXN'),('MY','MYR'),('MZ','MZN'),
('NA','NAD'),('NC','XPF'),('NE','XOF'),('NF','AUD'),('NG','NGN'),('NI','NIO'),('NL','EUR'),('NO','NOK'),
('NP','NPR'),('NR','AUD'),('NU','NZD'),('NZ','NZD'),('OM','OMR'),('PA','PAB'),('PE','PEN'),('PF','XPF'),
('PG','PGK'),('PH','PHP'),('PK','PKR'),('PL','PLN'),('PM','EUR'),('PN','NZD'),('PR','USD'),('PS','ILS'),
('PT','EUR'),('PW','USD'),('PY','PYG'),('QA','QAR'),('RE','EUR'),('RO','RON'),('RS','RSD'),('RU','RUB'),
('RW','RWF'),('SA','SAR'),('SB','SBD'),('SC','SCR'),('SD','SDG'),('SE','SEK'),('SG','SGD'),('SH','SHP'),
('SI','EUR'),('SJ','NOK'),('SK','EUR'),('SL','SLE'),('SM','EUR'),('SN','XOF'),('SO','SOS'),('SR','SRD'),
('SS','SSP'),('ST','STN'),('SV','USD'),('SX','XCG'),('SY','SYP'),('SZ','SZL'),('TC','USD'),('TD','XAF'),
('TF','EUR'),('TG','XOF'),('TH','THB'),('TJ','TJS'),('TK','NZD'),('TL','USD'),('TM','TMT'),('TN','TND'),
('TO','TOP'),('TR','TRY'),('TT','TTD'),('TV','AUD'),('TW','TWD'),('TZ','TZS'),('UA','UAH'),('UG','UGX'),
('UM','USD'),('US','USD'),('UY','UYU'),('UZ','UZS'),('VA','EUR'),('VC','XCD'),('VE','VES'),('VG','USD'),
('VI','USD'),('VN','VND'),('VU','VUV'),('WF','XPF'),('WS','WST'),('XK','EUR'),('YE','YER'),('YT','EUR'),
('ZA','ZAR'),('ZM','ZMW'),('ZW','ZWG')
)
INSERT INTO public.bl_country_currency(country_code,currency_code)
SELECT country_code,currency_code FROM country_map
ON CONFLICT(country_code) DO UPDATE SET currency_code=EXCLUDED.currency_code;

WITH rates AS (
  SELECT * FROM jsonb_each_text('{"USD":1,"AED":3.6725,"AFN":66.740382,"ALL":83.598156,"AMD":357.134755,"ANG":1.79,"AOA":924.792223,"ARS":1629.9277,"AUD":1.536095,"AWG":1.79,"AZN":1.700042,"BAM":1.828077,"BBD":2,"BDT":125.192794,"BGN":1.828077,"BHD":0.376,"BIF":3010.986861,"BMD":1,"BND":1.299299,"BOB":11.670941,"BRL":5.648619,"BSD":1,"BTN":93.000236,"BWP":14.479168,"BYN":3.006863,"BZD":2,"CAD":1.434428,"CDF":2304.259345,"CHF":0.86279,"CLF":0.025643,"CLP":1013.561413,"CNY":6.685703,"COP":3402.657497,"CRC":443.14939,"CUP":24,"CVE":103.062583,"CZK":22.856829,"DJF":177.721,"DKK":6.983568,"DOP":60.792451,"DZD":140.089661,"EGP":53.881528,"ERN":15,"ETB":161.347847,"EUR":0.934731,"FJD":2.318275,"FKP":0.781959,"GBP":0.782006,"GEL":2.585038,"GHS":12.029993,"GIP":0.781959,"GMD":74.798276,"GNF":8882.116923,"GTQ":7.656123,"GYD":209.528485,"HKD":7.838242,"HNL":26.84034,"HTG":131.242137,"HUF":341.675913,"IDR":18438.856186,"ILS":3.291817,"INR":92.997585,"IQD":1512.890194,"IRR":2006076.688435,"ISK":126.885208,"JMD":158.598282,"JOD":0.709,"JPY":161.920312,"KES":130.020044,"KGS":87.466434,"KHR":4079.839067,"KMF":459.83283,"KRW":1333.804212,"KWD":0.311233,"KYD":0.833333,"KZT":456.20175,"LAK":22485.055042,"LBP":89500,"LKR":333.355399,"LRD":161.003606,"LSL":17.743993,"LYD":6.527727,"MAD":10.292844,"MDL":18.738572,"MGA":4627.289422,"MKD":57.357338,"MMK":2098.320629,"MNT":3610.885386,"MOP":8.073363,"MRU":41.078366,"MUR":47.439661,"MVR":15.437012,"MWK":1735.024287,"MXN":19.861326,"MYR":4.159219,"MZN":63.915772,"NAD":17.743993,"NGN":1395.698493,"NIO":36.79456,"NOK":9.954334,"NPR":148.800377,"NZD":1.854924,"OMR":0.384497,"PAB":1,"PEN":3.491443,"PGK":4.5255,"PHP":64.118744,"PKR":276.637937,"PLN":4.136778,"PYG":6190.234617,"QAR":3.64,"RON":4.998266,"RSD":110.008105,"RUB":82.017339,"RWF":1478.554212,"SAR":3.75,"SBD":8.126458,"SCR":14.560142,"SDG":458.581316,"SEK":10.496325,"SGD":1.299353,"SLE":23.458501,"SOS":571.108392,"SRD":37.413878,"SSP":6171.488572,"STN":22.899681,"SZL":17.743993,"THB":34.003827,"TJS":9.252711,"TMT":3.499797,"TND":3.119462,"TOP":2.428387,"TRY":51.650732,"TTD":6.791689,"TWD":33.04747,"TZS":2810.083143,"UAH":44.89187,"UGX":4294.275263,"UYU":41.416988,"UZS":12303.855735,"VES":949.2226,"VND":25920.443186,"VUV":122.775017,"WST":2.824657,"XAF":613.11044,"XCD":2.7,"XOF":613.11044,"XPF":111.537334,"YER":236.489844,"ZAR":17.74423,"ZMW":22.712557,"ZWG":26.3563}'::jsonb)
)
INSERT INTO public.bl_exchange_rates(base_currency,currency_code,reference_rate,configured_rate,adjustment_percent,source,source_updated_at,effective_at,change_reason,is_active)
SELECT 'USD',key,value::numeric,
  CASE WHEN key='KES' THEN 131.0000000000 ELSE value::numeric END,
  CASE WHEN key='KES' THEN ((131.0000000000/value::numeric)-1)*100 ELSE 0 END,
  'ExchangeRate-API open.er-api.com/v6/latest/USD',
  '2026-12-28T00:02:31Z'::timestamptz,
  '2026-12-28T00:02:31Z'::timestamptz,
  CASE WHEN key='KES' THEN 'Creator-favourable initial rate: configured at KSh 131.00 vs verified reference rate' ELSE 'Initial verified reference rate import' END,
  true
FROM rates
WHERE NOT EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=key AND r.is_active);
UPDATE public.bl_currency_catalog c
SET rate_status=CASE WHEN EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=c.currency_code AND r.is_active) THEN 'active' ELSE 'requires_review' END;
INSERT INTO public.bl_withdrawal_country_settings(country_code,currency_code,minimum_withdrawal,payout_enabled,change_reason)
SELECT cc.country_code,cc.currency_code,
  CASE WHEN cc.country_code='KE' THEN 1300::numeric
       WHEN er.configured_rate IS NOT NULL THEN 10*er.configured_rate
       ELSE 10 END,
  false,'Initial minimum: USD 10 equivalent; payout provider setup required'
FROM public.bl_country_currency cc
LEFT JOIN LATERAL (SELECT configured_rate FROM public.bl_exchange_rates x
  WHERE x.currency_code=cc.currency_code AND x.is_active ORDER BY effective_at DESC LIMIT 1) er ON true
ON CONFLICT(country_code) DO NOTHING;

ALTER TABLE public.bl_currency_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_country_currency ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_exchange_rates ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_withdrawal_country_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_financial_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_wallet_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_payout_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_earnings_ledger ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_monetization_entitlements ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.withdrawal_requests ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS bl_currency_catalog_read ON public.bl_currency_catalog;
CREATE POLICY bl_currency_catalog_read ON public.bl_currency_catalog FOR SELECT TO authenticated USING (is_active);
DROP POLICY IF EXISTS bl_country_currency_read ON public.bl_country_currency;
CREATE POLICY bl_country_currency_read ON public.bl_country_currency FOR SELECT TO authenticated USING (is_supported);
DROP POLICY IF EXISTS bl_exchange_rates_read ON public.bl_exchange_rates;
CREATE POLICY bl_exchange_rates_read ON public.bl_exchange_rates FOR SELECT TO authenticated USING (is_active AND effective_at<=now());
DROP POLICY IF EXISTS bl_withdrawal_settings_read ON public.bl_withdrawal_country_settings;
CREATE POLICY bl_withdrawal_settings_read ON public.bl_withdrawal_country_settings FOR SELECT TO authenticated USING (true);
DROP POLICY IF EXISTS creator_wallet_preferences_read ON public.creator_wallet_preferences;
CREATE POLICY creator_wallet_preferences_read ON public.creator_wallet_preferences FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_payout_accounts_read ON public.creator_payout_accounts;
CREATE POLICY creator_payout_accounts_read ON public.creator_payout_accounts FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_earnings_ledger_read ON public.creator_earnings_ledger;
CREATE POLICY creator_earnings_ledger_read ON public.creator_earnings_ledger FOR SELECT TO authenticated USING (creator_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_monetization_entitlements_read ON public.creator_monetization_entitlements;
CREATE POLICY creator_monetization_entitlements_read ON public.creator_monetization_entitlements FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS withdrawal_requests_read ON public.withdrawal_requests;
CREATE POLICY withdrawal_requests_read ON public.withdrawal_requests FOR SELECT TO authenticated USING (user_id=(select auth.uid()));

REVOKE INSERT,UPDATE,DELETE ON public.creator_earnings_ledger FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.creator_monetization_entitlements FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.bl_currency_catalog,public.bl_country_currency,public.bl_exchange_rates,
  public.bl_withdrawal_country_settings,public.bl_financial_policy FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.withdrawal_requests FROM anon,authenticated;
GRANT SELECT ON public.bl_currency_catalog,public.bl_country_currency,public.bl_exchange_rates,
  public.bl_withdrawal_country_settings TO authenticated;
GRANT SELECT ON public.creator_wallet_preferences,public.creator_payout_accounts,
  public.creator_earnings_ledger,public.creator_monetization_entitlements,public.withdrawal_requests TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_is_finance_admin()
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path=''
AS $$
  SELECT auth.uid() IS NOT NULL AND (
    COALESCE(public.is_platform_admin(),false)
    OR EXISTS(SELECT 1 FROM public.user_roles ur WHERE ur.user_id=auth.uid() AND ur.role::text='finance_admin')
  );
$$;
REVOKE ALL ON FUNCTION public.bl_is_finance_admin() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.bl_is_finance_admin() TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_monetization_entitlement(p_user_id uuid)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_badge public.verification_badges%ROWTYPE; v_identity public.badge_identity_applications%ROWTYPE; v_start timestamptz;
BEGIN
  SELECT * INTO v_badge FROM public.verification_badges b
  WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
  ORDER BY b.granted_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_identity FROM public.badge_identity_applications a
  WHERE a.user_id=p_user_id AND a.requested_plan='permanent' AND a.status='approved'
    AND a.payment_identity_verified_by_admin IS TRUE
  ORDER BY a.reviewed_at DESC NULLS LAST LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  v_start:=GREATEST(COALESCE(v_badge.granted_at,now()),COALESCE(v_identity.reviewed_at,v_identity.submitted_at,now()));
  INSERT INTO public.creator_monetization_entitlements(user_id,pathway,starts_at,unlocks_at,status,source_badge_id,identity_application_id)
  VALUES(p_user_id,'permanent_verification',v_start,v_start+interval '30 days','waiting',v_badge.id,v_identity.id)
  ON CONFLICT(user_id) DO UPDATE SET
    pathway='permanent_verification',starts_at=EXCLUDED.starts_at,unlocks_at=EXCLUDED.unlocks_at,
    source_badge_id=EXCLUDED.source_badge_id,identity_application_id=EXCLUDED.identity_application_id,
    status=CASE WHEN public.creator_monetization_entitlements.status='revoked' THEN 'revoked'
                WHEN now()>=EXCLUDED.unlocks_at THEN 'unlocked' ELSE 'waiting' END,
    unlocked_at=CASE WHEN now()>=EXCLUDED.unlocks_at THEN EXCLUDED.unlocks_at ELSE NULL END,
    updated_at=now();
END;
$$;
REVOKE ALL ON FUNCTION public.bl_sync_permanent_monetization_entitlement(uuid) FROM PUBLIC,anon,authenticated;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_badge()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.entitlement_type='permanent' THEN PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id); END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_badge ON public.verification_badges;
CREATE TRIGGER bl_sync_permanent_entitlement_badge
AFTER INSERT OR UPDATE OF entitlement_type,granted_at ON public.verification_badges
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_badge();

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_identity()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.status='approved' AND NEW.requested_plan='permanent' AND NEW.payment_identity_verified_by_admin IS TRUE THEN
    PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_identity ON public.badge_identity_applications;
CREATE TRIGGER bl_sync_permanent_entitlement_identity
AFTER INSERT OR UPDATE OF status,requested_plan,payment_identity_verified_by_admin,reviewed_at
ON public.badge_identity_applications
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_identity();

-- Backfill entitlements from already verified permanent badge owners.
DO $$
DECLARE r record;
BEGIN
  FOR r IN SELECT DISTINCT user_id FROM public.verification_badges WHERE entitlement_type='permanent'
  LOOP PERFORM public.bl_sync_permanent_monetization_entitlement(r.user_id); END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.creator_is_monetized(p_user_id uuid DEFAULT auth.uid())
RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_ent public.creator_monetization_entitlements%ROWTYPE;
BEGIN
  IF p_user_id IS NULL OR (auth.uid() IS NULL AND COALESCE(auth.role(),'')<>'service_role')
     OR (auth.uid() IS NOT NULL AND p_user_id<>auth.uid() AND NOT public.bl_is_finance_admin()) THEN
    RAISE EXCEPTION 'Not authorized to inspect this creator monetization status' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_ent FROM public.creator_monetization_entitlements e WHERE e.user_id=p_user_id;
  IF FOUND AND v_ent.status<>'revoked' AND now()>=v_ent.unlocks_at THEN
    IF v_ent.pathway='permanent_verification' THEN
      RETURN EXISTS(SELECT 1 FROM public.verification_badges b
        JOIN public.badge_identity_applications a ON a.user_id=b.user_id
        WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
          AND a.requested_plan='permanent' AND a.status='approved' AND a.payment_identity_verified_by_admin IS TRUE)
        AND NOT EXISTS(SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned');
    END IF;
  END IF;
  RETURN EXISTS(SELECT 1 FROM public.creator_monetization_applications m
    WHERE m.user_id=p_user_id AND m.pathway='standard_eligibility' AND m.status='approved')
    AND NOT EXISTS(SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_is_monetized(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_is_monetized(uuid) TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.creator_set_display_country(p_country_code text)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_uid uuid:=auth.uid(); v_currency text;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF NULLIF(trim(p_country_code),'') IS NULL THEN
    INSERT INTO public.creator_wallet_preferences(user_id,display_country_code,display_currency_code)
    VALUES(v_uid,NULL,'USD')
    ON CONFLICT(user_id) DO UPDATE SET display_country_code=NULL,display_currency_code='USD',updated_at=now();
    RETURN jsonb_build_object('success',true,'country_code',NULL,'currency_code','USD');
  END IF;
  SELECT currency_code INTO v_currency FROM public.bl_country_currency
  WHERE country_code=upper(trim(p_country_code)) AND is_supported;
  IF v_currency IS NULL THEN RAISE EXCEPTION 'Country currency is not configured' USING ERRCODE='22023'; END IF;
  INSERT INTO public.creator_wallet_preferences(user_id,display_country_code,display_currency_code)
  VALUES(v_uid,upper(trim(p_country_code)),v_currency)
  ON CONFLICT(user_id) DO UPDATE SET display_country_code=EXCLUDED.display_country_code,
    display_currency_code=EXCLUDED.display_currency_code,updated_at=now();
  RETURN jsonb_build_object('success',true,'country_code',upper(trim(p_country_code)),'currency_code',v_currency);
END;
$$;
REVOKE ALL ON FUNCTION public.creator_set_display_country(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_set_display_country(text) TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_record_creator_earning(
  p_creator_id uuid,p_category text,p_source_type text,p_source_id text,
  p_original_amount numeric,p_original_currency text,p_usd_amount numeric
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_currency text; v_rate numeric; v_rate_id uuid; v_id uuid;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted server recording required' USING ERRCODE='42501';
  END IF;
  IF p_category NOT IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')
     OR p_original_amount<=0 OR p_usd_amount<=0 THEN
    RAISE EXCEPTION 'Invalid earning transaction' USING ERRCODE='22023';
  END IF;
  SELECT COALESCE(w.display_currency_code,'USD') INTO v_currency
  FROM public.creator_wallet_preferences w WHERE w.user_id=p_creator_id;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates
  WHERE currency_code=v_currency AND is_active AND effective_at<=now()
  ORDER BY effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NULL THEN RAISE EXCEPTION 'No verified active exchange rate for %',v_currency USING ERRCODE='22023'; END IF;
  INSERT INTO public.creator_earnings_ledger(creator_id,earning_category,source_type,source_transaction_id,
    original_amount,original_currency,usd_amount,display_currency_code,display_amount,exchange_rate_id)
  VALUES(p_creator_id,p_category,p_source_type,p_source_id,p_original_amount,upper(p_original_currency),
    p_usd_amount,v_currency,round(p_usd_amount*v_rate,8),v_rate_id)
  ON CONFLICT(source_type,source_transaction_id,earning_category) DO NOTHING
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) TO service_role;

CREATE OR REPLACE FUNCTION public.bl_ledger_gift_transaction()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_percent numeric; v_coin_kes numeric; v_kes numeric; v_usd numeric; v_kes_rate numeric;
BEGIN
  SELECT gift_receiver_percent,coin_to_ksh INTO v_percent,v_coin_kes
  FROM public.platform_economy_settings ORDER BY id LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF v_kes_rate IS NULL OR v_coin_kes IS NULL OR v_percent IS NULL OR NEW.coin_value<=0 THEN RETURN NEW; END IF;
  v_kes:=NEW.coin_value*v_coin_kes*(v_percent/100);
  v_usd:=v_kes/v_kes_rate;
  PERFORM public.bl_record_creator_earning(NEW.recipient_id,
    CASE WHEN lower(COALESCE(NEW.content_type,'')) LIKE '%live%' THEN 'livestream_gift' ELSE 'post_video_gift' END,
    'gift_transactions',NEW.id::text,NEW.coin_value*(v_percent/100),'COIN',v_usd);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_gift_transaction ON public.gift_transactions;
CREATE TRIGGER bl_ledger_gift_transaction AFTER INSERT ON public.gift_transactions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_gift_transaction();

CREATE OR REPLACE FUNCTION public.bl_ledger_coin_earning()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_kes_rate numeric; v_coin_kes numeric; v_kes numeric; v_usd numeric;
BEGIN
  IF NEW.transaction_type<>'song_unlock_earning' OR NEW.amount<=0 THEN RETURN NEW; END IF;
  SELECT coin_to_ksh INTO v_coin_kes FROM public.platform_economy_settings ORDER BY id LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF v_kes_rate IS NULL OR v_coin_kes IS NULL THEN RETURN NEW; END IF;
  v_kes:=NEW.amount*v_coin_kes;
  v_usd:=v_kes/v_kes_rate;
  PERFORM public.bl_record_creator_earning(NEW.user_id,'song_unlock','coin_transactions',NEW.id::text,
    NEW.amount,'COIN',v_usd);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_coin_earning ON public.coin_transactions;
CREATE TRIGGER bl_ledger_coin_earning AFTER INSERT ON public.coin_transactions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_coin_earning();

CREATE OR REPLACE FUNCTION public.bl_ledger_creator_subscription()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_price numeric; v_kes_rate numeric;
BEGIN
  IF NULLIF(NEW.paystack_reference,'') IS NULL THEN RETURN NEW; END IF;
  SELECT subscription_price_ksh INTO v_price FROM public.profiles
  WHERE user_id=NEW.subscribed_to_id OR id=NEW.subscribed_to_id
  ORDER BY CASE WHEN user_id=NEW.subscribed_to_id THEN 0 ELSE 1 END LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF COALESCE(v_price,0)<=0 OR v_kes_rate IS NULL THEN RETURN NEW; END IF;
  PERFORM public.bl_record_creator_earning(NEW.subscribed_to_id,'creator_subscription',
    'subscriptions',NEW.id::text,v_price,'KES',v_price/v_kes_rate);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_creator_subscription ON public.subscriptions;
CREATE TRIGGER bl_ledger_creator_subscription AFTER INSERT ON public.subscriptions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_creator_subscription();

CREATE OR REPLACE FUNCTION public.creator_get_earnings_summary()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_uid uuid:=auth.uid(); v_country text; v_currency text:='USD'; v_symbol text:='$';
  v_rate numeric:=1; v_rate_id uuid; v_unlocked boolean:=false; v_minimum numeric:=10;
  v_total numeric:=0; v_post numeric:=0; v_live numeric:=0; v_sub numeric:=0; v_song numeric:=0; v_content numeric:=0;
  v_pending numeric:=0; v_completed numeric:=0; v_withdrawable numeric:=0; v_locked numeric:=0;
  v_artist_claimed boolean:=false; v_entitlement jsonb:='{}'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT COALESCE(w.display_country_code,p.country_code),COALESCE(w.display_currency_code,cc.currency_code,'USD')
  INTO v_country,v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=p.user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_uid OR p.id=v_uid ORDER BY CASE WHEN p.user_id=v_uid THEN 0 ELSE 1 END LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT symbol INTO v_symbol FROM public.bl_currency_catalog WHERE currency_code=v_currency;
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates
  WHERE currency_code=v_currency AND is_active AND effective_at<=now()
  ORDER BY effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NULL THEN v_rate:=1; v_currency:='USD'; v_symbol:='$'; v_rate_id:=NULL; END IF;
  v_unlocked:=public.creator_is_monetized(v_uid);
  SELECT EXISTS(SELECT 1 FROM public.profiles p WHERE p.user_id=v_uid AND NULLIF(p.apple_music_artist_id,'') IS NOT NULL)
  INTO v_artist_claimed;
  SELECT jsonb_build_object('pathway',e.pathway,'starts_at',e.starts_at,'unlocks_at',e.unlocks_at,
    'status',CASE WHEN e.status='revoked' THEN 'revoked' WHEN now()>=e.unlocks_at THEN 'unlocked' ELSE 'waiting' END)
  INTO v_entitlement FROM public.creator_monetization_entitlements e WHERE e.user_id=v_uid;
  SELECT
    COALESCE(SUM(usd_amount),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='post_video_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='livestream_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='creator_subscription'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='song_unlock'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='content_monetization'),0)
  INTO v_total,v_post,v_live,v_sub,v_song,v_content
  FROM public.creator_earnings_ledger WHERE creator_id=v_uid AND transaction_status='confirmed';
  SELECT COALESCE(SUM(amount_usd),0) FILTER(WHERE status IN ('pending','processing')),
    COALESCE(SUM(amount_usd),0) FILTER(WHERE status='completed')
  INTO v_pending,v_completed FROM public.withdrawal_requests WHERE user_id=v_uid;
  v_locked:=CASE WHEN v_unlocked THEN 0 ELSE v_total END;
  v_withdrawable:=CASE WHEN v_unlocked THEN GREATEST(v_total-v_pending-v_completed,0) ELSE 0 END;
  SELECT COALESCE(minimum_withdrawal,10*v_rate) INTO v_minimum
  FROM public.bl_withdrawal_country_settings WHERE country_code=v_country;
  IF v_minimum IS NULL THEN v_minimum:=10*v_rate; END IF;
  RETURN jsonb_build_object(
    'currency_code',v_currency,'currency_symbol',COALESCE(v_symbol,v_currency),'country_code',v_country,
    'exchange_rate',v_rate,'exchange_rate_id',v_rate_id,'minimum_withdrawal',v_minimum,
    'total_earned',round(v_total*v_rate,8),'locked_balance',round(v_locked*v_rate,8),
    'withdrawable_balance',round(v_withdrawable*v_rate,8),'pending_withdrawal',round(v_pending*v_rate,8),
    'completed_withdrawals',round(v_completed*v_rate,8),
    'post_video_gifts',round(v_post*v_rate,8),'livestream_gifts',round(v_live*v_rate,8),
    'creator_subscriptions',round(v_sub*v_rate,8),
    'song_unlocks',CASE WHEN v_artist_claimed THEN round(v_song*v_rate,8) ELSE NULL END,
    'content_monetization',round(v_content*v_rate,8),
    'artist_profile_claimed',v_artist_claimed,'monetization_unlocked',v_unlocked,
    'withdrawals_locked',NOT v_unlocked,'entitlement',COALESCE(v_entitlement,'{}'::jsonb)
  );
END;
$$;
REVOKE ALL ON FUNCTION public.creator_get_earnings_summary() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_get_earnings_summary() TO authenticated;

CREATE OR REPLACE FUNCTION public.creator_request_withdrawal(
  p_amount_local numeric,p_payout_account_id uuid,p_idempotency_key uuid
)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_uid uuid:=auth.uid(); v_account public.creator_payout_accounts%ROWTYPE;
  v_summary jsonb; v_currency text; v_rate numeric; v_rate_id uuid; v_usd numeric;
  v_min numeric; v_available numeric; v_pending numeric; v_completed numeric; v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_idempotency_key IS NULL OR p_amount_local<=0 THEN RAISE EXCEPTION 'Invalid withdrawal request' USING ERRCODE='22023'; END IF;
  IF EXISTS(SELECT 1 FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key) THEN
    RETURN (SELECT jsonb_build_object('success',true,'withdrawal_id',id,'status',status)
      FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key);
  END IF;
  IF NOT public.creator_is_monetized(v_uid) THEN
    RAISE EXCEPTION 'Your earnings are safely stored until you unlock your monetization after finishing your monetization criteria.' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_account FROM public.creator_payout_accounts
  WHERE id=p_payout_account_id AND user_id=v_uid AND verification_status='verified' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'A verified payout account is required' USING ERRCODE='42501'; END IF;
  v_summary:=public.creator_get_earnings_summary();
  v_currency:=v_summary->>'currency_code';
  v_rate:=(v_summary->>'exchange_rate')::numeric;
  v_rate_id:=(v_summary->>'exchange_rate_id')::uuid;
  IF v_currency<>v_account.currency_code OR v_account.country_code IS DISTINCT FROM v_summary->>'country_code' THEN
    RAISE EXCEPTION 'Payout country and currency must match your verified payout account' USING ERRCODE='22023';
  END IF;
  v_usd:=p_amount_local/v_rate;
  v_min:=(v_summary->>'minimum_withdrawal')::numeric;
  v_available:=(v_summary->>'withdrawable_balance')::numeric;
  IF p_amount_local<v_min THEN RAISE EXCEPTION 'Minimum withdrawal is % %',v_summary->>'currency_symbol',v_min USING ERRCODE='22023'; END IF;
  IF p_amount_local>v_available THEN RAISE EXCEPTION 'Insufficient withdrawable balance' USING ERRCODE='22023'; END IF;
  SELECT COALESCE(SUM(amount_usd),0) INTO v_pending FROM public.withdrawal_requests
  WHERE user_id=v_uid AND status IN ('pending','processing');
  IF v_usd>GREATEST((v_available/v_rate)-v_pending,0) THEN RAISE EXCEPTION 'Insufficient available balance' USING ERRCODE='22023'; END IF;
  INSERT INTO public.withdrawal_requests(user_id,payout_account_id,amount_usd,amount_local,currency_code,exchange_rate_id,idempotency_key)
  VALUES(v_uid,p_payout_account_id,v_usd,p_amount_local,v_currency,v_rate_id,p_idempotency_key)
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'withdrawal_id',v_id,'status','pending');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_get_currency_configuration()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN jsonb_build_object(
    'currencies',(SELECT COALESCE(jsonb_agg(jsonb_build_object('currency_code',c.currency_code,'symbol',c.symbol,
      'active',c.is_active,'rate_status',c.rate_status,'reference_rate',r.reference_rate,
      'configured_rate',r.configured_rate,'adjustment_percent',r.adjustment_percent,
      'effective_at',r.effective_at,'source',r.source,'reason',r.change_reason,'updated_by',r.created_by)
      ORDER BY c.currency_code),'[]'::jsonb)
      FROM public.bl_currency_catalog c LEFT JOIN LATERAL
      (SELECT * FROM public.bl_exchange_rates x WHERE x.currency_code=c.currency_code AND x.is_active AND x.effective_at<=now()
       ORDER BY effective_at DESC LIMIT 1) r ON true),
    'withdrawal_minimums',(SELECT COALESCE(jsonb_agg(to_jsonb(w) ORDER BY country_code),'[]'::jsonb)
      FROM public.bl_withdrawal_country_settings w),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c WHERE c.is_active AND c.rate_status='requires_review')
  );
END;
$$;
REVOKE ALL ON FUNCTION public.admin_get_currency_configuration() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_get_currency_configuration() TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_upsert_exchange_rate(
  p_currency_code text,p_reference_rate numeric,p_configured_rate numeric,p_source text,
  p_effective_at timestamptz,p_reason text,p_finance_confirmation boolean
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_id uuid; v_code text:=upper(trim(p_currency_code)); v_adjust numeric;
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_reference_rate<=0 OR p_configured_rate<=0 OR length(trim(COALESCE(p_reason,'')))<8
     OR NULLIF(trim(p_source),'') IS NULL THEN RAISE EXCEPTION 'Valid rates, source and change reason are required' USING ERRCODE='22023'; END IF;
  IF NOT EXISTS(SELECT 1 FROM public.bl_currency_catalog WHERE currency_code=v_code) THEN
    INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,is_active,rate_status)
    VALUES(v_code,v_code,v_code,true,'requires_review');
  END IF;
  UPDATE public.bl_exchange_rates SET is_active=false
  WHERE currency_code=v_code AND is_active AND effective_at<=COALESCE(p_effective_at,now());
  v_adjust:=((p_configured_rate/p_reference_rate)-1)*100;
  INSERT INTO public.bl_exchange_rates(currency_code,reference_rate,configured_rate,adjustment_percent,
    source,effective_at,created_by,change_reason,is_active)
  VALUES(v_code,p_reference_rate,p_configured_rate,v_adjust,p_source,COALESCE(p_effective_at,now()),
    auth.uid(),trim(p_reason),true) RETURNING id INTO v_id;
  UPDATE public.bl_currency_catalog SET rate_status='active',updated_at=now() WHERE currency_code=v_code;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.exchange_rate.updated','currency',1,
    'Exchange rate updated',jsonb_build_object('currency',v_code,'reference_rate',p_reference_rate,
    'configured_rate',p_configured_rate,'adjustment_percent',v_adjust,'effective_at',p_effective_at,'reason',p_reason));
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_set_withdrawal_minimum(
  p_country_code text,p_currency_code text,p_minimum numeric,p_payout_enabled boolean,p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_minimum<=0 OR length(trim(COALESCE(p_reason,'')))<8 THEN RAISE EXCEPTION 'Valid minimum and reason required' USING ERRCODE='22023'; END IF;
  INSERT INTO public.bl_withdrawal_country_settings(country_code,currency_code,minimum_withdrawal,payout_enabled,updated_by,change_reason)
  VALUES(upper(p_country_code),upper(p_currency_code),p_minimum,p_payout_enabled,auth.uid(),trim(p_reason))
  ON CONFLICT(country_code) DO UPDATE SET currency_code=EXCLUDED.currency_code,
    minimum_withdrawal=EXCLUDED.minimum_withdrawal,payout_enabled=EXCLUDED.payout_enabled,
    updated_by=auth.uid(),change_reason=EXCLUDED.change_reason,updated_at=now();
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.withdrawal_minimum.updated','country',1,
    'Country withdrawal minimum updated',jsonb_build_object('country',upper(p_country_code),
    'currency',upper(p_currency_code),'minimum',p_minimum,'payout_enabled',p_payout_enabled,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_set_withdrawal_minimum(text,text,numeric,boolean,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_withdrawal_minimum(text,text,numeric,boolean,text,boolean) TO authenticated;

COMMIT;
,2,true,'active')
ON CONFLICT(currency_code) DO NOTHING;

CREATE TABLE IF NOT EXISTS public.bl_country_currency (
  country_code text PRIMARY KEY CHECK (country_code ~ '^[A-Z]{2}$'),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  is_supported boolean NOT NULL DEFAULT true
);

CREATE TABLE IF NOT EXISTS public.bl_exchange_rates (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  base_currency text NOT NULL DEFAULT 'USD' CHECK (base_currency='USD'),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  reference_rate numeric(24,10) NOT NULL CHECK (reference_rate > 0),
  configured_rate numeric(24,10) NOT NULL CHECK (configured_rate > 0),
  adjustment_percent numeric(12,8) NOT NULL DEFAULT 0,
  source text NOT NULL,
  source_updated_at timestamptz,
  effective_at timestamptz NOT NULL DEFAULT now(),
  created_at timestamptz NOT NULL DEFAULT now(),
  created_by uuid REFERENCES auth.users(id),
  change_reason text NOT NULL,
  is_active boolean NOT NULL DEFAULT true
);
CREATE INDEX IF NOT EXISTS bl_exchange_rates_current_idx
  ON public.bl_exchange_rates(currency_code,effective_at DESC)
  WHERE is_active;

CREATE TABLE IF NOT EXISTS public.bl_withdrawal_country_settings (
  country_code text PRIMARY KEY REFERENCES public.bl_country_currency(country_code),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  minimum_withdrawal numeric(24,8) NOT NULL CHECK (minimum_withdrawal > 0),
  payout_enabled boolean NOT NULL DEFAULT false,
  updated_at timestamptz NOT NULL DEFAULT now(),
  updated_by uuid REFERENCES auth.users(id),
  change_reason text NOT NULL DEFAULT 'Initial configuration'
);

CREATE TABLE IF NOT EXISTS public.bl_financial_policy (
  singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
  universal_withdrawal_lock boolean NOT NULL DEFAULT true,
  minimum_withdrawal_usd numeric(24,8) NOT NULL DEFAULT 10 CHECK (minimum_withdrawal_usd > 0),
  default_currency text NOT NULL DEFAULT 'USD' REFERENCES public.bl_currency_catalog(currency_code),
  updated_at timestamptz NOT NULL DEFAULT now(),
  updated_by uuid REFERENCES auth.users(id)
);
INSERT INTO public.bl_financial_policy(singleton) VALUES(true)
ON CONFLICT(singleton) DO NOTHING;

CREATE TABLE IF NOT EXISTS public.creator_wallet_preferences (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  display_country_code text REFERENCES public.bl_country_currency(country_code),
  display_currency_code text NOT NULL DEFAULT 'USD' REFERENCES public.bl_currency_catalog(currency_code),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS public.creator_payout_accounts (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  country_code text NOT NULL REFERENCES public.bl_country_currency(country_code),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  provider text NOT NULL,
  provider_account_token text NOT NULL,
  masked_destination text NOT NULL,
  verification_status text NOT NULL DEFAULT 'pending' CHECK (verification_status IN ('pending','verified','rejected','disabled')),
  verified_by uuid REFERENCES auth.users(id),
  verified_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(user_id,provider,provider_account_token)
);
CREATE INDEX IF NOT EXISTS creator_payout_accounts_owner_idx ON public.creator_payout_accounts(user_id,verification_status);

CREATE TABLE IF NOT EXISTS public.creator_earnings_ledger (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  creator_id uuid NOT NULL REFERENCES auth.users(id),
  earning_category text NOT NULL CHECK (earning_category IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')),
  source_type text NOT NULL,
  source_transaction_id text NOT NULL,
  original_amount numeric(24,8) NOT NULL CHECK (original_amount > 0),
  original_currency text NOT NULL,
  usd_amount numeric(24,8) NOT NULL CHECK (usd_amount > 0),
  display_currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  display_amount numeric(24,8) NOT NULL CHECK (display_amount > 0),
  exchange_rate_id uuid REFERENCES public.bl_exchange_rates(id),
  transaction_status text NOT NULL DEFAULT 'confirmed' CHECK (transaction_status IN ('pending','confirmed','reversed')),
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(source_type,source_transaction_id,earning_category)
);
CREATE INDEX IF NOT EXISTS creator_earnings_ledger_owner_idx ON public.creator_earnings_ledger(creator_id,created_at DESC);
CREATE INDEX IF NOT EXISTS creator_earnings_ledger_status_idx ON public.creator_earnings_ledger(creator_id,transaction_status);

CREATE TABLE IF NOT EXISTS public.creator_monetization_entitlements (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  pathway text NOT NULL CHECK (pathway IN ('permanent_verification','standard_eligibility')),
  starts_at timestamptz NOT NULL,
  unlocks_at timestamptz NOT NULL,
  unlocked_at timestamptz,
  status text NOT NULL DEFAULT 'waiting' CHECK (status IN ('waiting','unlocked','revoked')),
  source_badge_id uuid REFERENCES public.verification_badges(id),
  identity_application_id uuid REFERENCES public.badge_identity_applications(id),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CHECK (unlocks_at >= starts_at)
);

CREATE TABLE IF NOT EXISTS public.withdrawal_requests (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES auth.users(id),
  payout_account_id uuid NOT NULL REFERENCES public.creator_payout_accounts(id),
  amount_usd numeric(24,8) NOT NULL CHECK (amount_usd > 0),
  amount_local numeric(24,8) NOT NULL CHECK (amount_local > 0),
  currency_code text NOT NULL REFERENCES public.bl_currency_catalog(currency_code),
  exchange_rate_id uuid NOT NULL REFERENCES public.bl_exchange_rates(id),
  idempotency_key uuid NOT NULL,
  status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','completed','failed','reversed','cancelled')),
  provider_reference text,
  failure_reason text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  completed_at timestamptz,
  UNIQUE(user_id,idempotency_key)
);
CREATE INDEX IF NOT EXISTS withdrawal_requests_owner_idx ON public.withdrawal_requests(user_id,created_at DESC);

-- Currency reference snapshot: ExchangeRate-API, USD base, 2026-12-28 00:02:31 UTC.
-- KES is deliberately configured at 131.00 (creator-favourable) against the 130.020044 reference.
WITH rates AS (
  SELECT * FROM jsonb_each_text('{
    "USD":1,"AED":3.6725,"AFN":66.740382,"ALL":83.598156,"AMD":357.134755,"ANG":1.79,"AOA":924.792223,
    "ARS":1629.9277,"AUD":1.536095,"AWG":1.79,"AZN":1.700042,"BAM":1.828077,"BBD":2,"BDT":125.192794,
    "BGN":1.828077,"BHD":0.376,"BIF":3010.986861,"BMD":1,"BND":1.299299,"BOB":11.670941,"BRL":5.648619,
    "BSD":1,"BTN":93.000236,"BWP":14.479168,"BYN":3.006863,"BZD":2,"CAD":1.434428,"CDF":2304.259345,
    "CHF":0.86279,"CLF":0.025643,"CLP":1013.561413,"CNY":6.685703,"COP":3402.657497,"CRC":443.14939,
    "CUP":24,"CVE":103.062583,"CZK":22.856829,"DJF":177.721,"DKK":6.983568,"DOP":60.792451,"DZD":140.089661,
    "EGP":53.881528,"ERN":15,"ETB":161.347847,"EUR":0.934731,"FJD":2.318275,"FKP":0.781959,"GBP":0.782006,
    "GEL":2.585038,"GHS":12.029993,"GIP":0.781959,"GMD":74.798276,"GNF":8882.116923,"GTQ":7.656123,
    "GYD":209.528485,"HKD":7.838242,"HNL":26.84034,"HTG":131.242137,"HUF":341.675913,"IDR":18438.856186,
    "ILS":3.291817,"INR":92.997585,"IQD":1512.890194,"IRR":2006076.688435,"ISK":126.885208,"JMD":158.598282,
    "JOD":0.709,"JPY":161.920312,"KES":130.020044,"KGS":87.466434,"KHR":4079.839067,"KMF":459.83283,
    "KRW":1333.804212,"KWD":0.311233,"KYD":0.833333,"KZT":456.20175,"LAK":22485.055042,"LBP":89500,
    "LKR":333.355399,"LRD":161.003606,"LSL":17.743993,"LYD":6.527727,"MAD":10.292844,"MDL":18.738572,
    "MGA":4627.289422,"MKD":57.357338,"MMK":2098.320629,"MNT":3610.885386,"MOP":8.073363,"MRU":41.078366,
    "MUR":47.439661,"MVR":15.437012,"MWK":1735.024287,"MXN":19.861326,"MYR":4.159219,"MZN":63.915772,
    "NAD":17.743993,"NGN":1395.698493,"NIO":36.79456,"NOK":9.954334,"NPR":148.800377,"NZD":1.854924,
    "OMR":0.384497,"PAB":1,"PEN":3.491443,"PGK":4.5255,"PHP":64.118744,"PKR":276.637937,"PLN":4.136778,
    "PYG":6190.234617,"QAR":3.64,"RON":4.998266,"RSD":110.008105,"RUB":82.017339,"RWF":1478.554212,
    "SAR":3.75,"SBD":8.126458,"SCR":14.560142,"SDG":458.581316,"SEK":10.496325,"SGD":1.299353,"SLE":23.458501,
    "SOS":571.108392,"SRD":37.413878,"SSP":6171.488572,"STN":22.899681,"SZL":17.743993,"THB":34.003827,
    "TJS":9.252711,"TMT":3.499797,"TND":3.119462,"TOP":2.428387,"TRY":51.650732,"TTD":6.791689,
    "TWD":33.04747,"TZS":2810.083143,"UAH":44.89187,"UGX":4294.275263,"UYU":41.416988,"UZS":12303.855735,
    "VES":949.2226,"VND":25920.443186,"VUV":122.775017,"WST":2.824657,"XAF":613.11044,"XCD":2.7,
    "XOF":613.11044,"XPF":111.537334,"YER":236.489844,"ZAR":17.74423,"ZMW":22.712557,"ZWG":26.3563
  }'::jsonb)
), currency_rows AS (
  SELECT key AS code, value::numeric AS rate FROM rates
)
INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
SELECT code, code,
  CASE code WHEN 'USD' THEN '$' WHEN 'KES' THEN 'KSh' WHEN 'UGX' THEN 'USh' WHEN 'TZS' THEN 'TSh'
    WHEN 'NGN' THEN '₦' WHEN 'GHS' THEN 'GH₵' WHEN 'GBP' THEN '£' WHEN 'ZAR' THEN 'R'
    WHEN 'RWF' THEN 'FRw' WHEN 'ETB' THEN 'Br' WHEN 'CAD' THEN 'C$' WHEN 'AUD' THEN 'A$'
    WHEN 'INR' THEN '₹' WHEN 'JPY' THEN '¥' WHEN 'EUR' THEN '€' WHEN 'AED' THEN 'د.إ'
    WHEN 'GEL' THEN '₾' WHEN 'TRY' THEN '₺' WHEN 'BRL' THEN 'R$' WHEN 'CNY' THEN '¥'
    WHEN 'CHF' THEN 'CHF' WHEN 'XAF' THEN 'FCFA' WHEN 'XOF' THEN 'CFA' WHEN 'XPF' THEN '₣'
    ELSE code END,
  CASE WHEN code IN ('BIF','CLP','DJF','GNF','ISK','JPY','KMF','KRW','PYG','RWF','UGX','VND','VUV','XAF','XOF','XPF') THEN 0
       WHEN code IN ('BHD','IQD','JOD','KWD','LYD','OMR','TND') THEN 3 ELSE 2 END,
  true,'active'
FROM currency_rows
ON CONFLICT(currency_code) DO UPDATE SET
  symbol=EXCLUDED.symbol,minor_units=EXCLUDED.minor_units,is_active=true,rate_status='active',updated_at=now();

-- Add country-to-currency mappings from the ISO 3166 / ISO 4217 country-to-currency dataset.
WITH country_map(country_code,currency_code) AS (VALUES
('AD','EUR'),('AE','AED'),('AF','AFN'),('AG','XCD'),('AI','XCD'),('AL','ALL'),('AM','AMD'),('AN','ANG'),
('AO','AOA'),('AQ','USD'),('AR','ARS'),('AS','USD'),('AT','EUR'),('AU','AUD'),('AW','AWG'),('AX','EUR'),
('AZ','AZN'),('BA','BAM'),('BB','BBD'),('BD','BDT'),('BE','EUR'),('BF','XOF'),('BG','EUR'),('BH','BHD'),
('BI','BIF'),('BJ','XOF'),('BL','EUR'),('BM','BMD'),('BN','BND'),('BO','BOB'),('BQ','USD'),('BR','BRL'),
('BS','BSD'),('BT','BTN'),('BV','NOK'),('BW','BWP'),('BY','BYN'),('BZ','BZD'),('CA','CAD'),('CC','AUD'),
('CD','CDF'),('CF','XAF'),('CG','XAF'),('CH','CHF'),('CI','XOF'),('CK','NZD'),('CL','CLP'),('CM','XAF'),
('CN','CNY'),('CO','COP'),('CR','CRC'),('CU','CUP'),('CV','CVE'),('CW','XCG'),('CX','AUD'),('CY','EUR'),
('CZ','CZK'),('DE','EUR'),('DJ','DJF'),('DK','DKK'),('DM','XCD'),('DO','DOP'),('DZ','DZD'),('EC','USD'),
('EE','EUR'),('EG','EGP'),('EH','MAD'),('ER','ERN'),('ES','EUR'),('ET','ETB'),('FI','EUR'),('FJ','FJD'),
('FK','FKP'),('FM','USD'),('FO','DKK'),('FR','EUR'),('GA','XAF'),('GB','GBP'),('GD','XCD'),('GE','GEL'),
('GF','EUR'),('GG','GBP'),('GH','GHS'),('GI','GIP'),('GL','DKK'),('GM','GMD'),('GN','GNF'),('GP','EUR'),
('GQ','XAF'),('GR','EUR'),('GS','FKP'),('GT','GTQ'),('GU','USD'),('GW','XOF'),('GY','GYD'),('HK','HKD'),
('HM','AUD'),('HN','HNL'),('HR','EUR'),('HT','HTG'),('HU','HUF'),('ID','IDR'),('IE','EUR'),('IL','ILS'),
('IM','GBP'),('IN','INR'),('IO','USD'),('IQ','IQD'),('IR','IRR'),('IS','ISK'),('IT','EUR'),('JE','GBP'),
('JM','JMD'),('JO','JOD'),('JP','JPY'),('KE','KES'),('KG','KGS'),('KH','KHR'),('KI','AUD'),('KM','KMF'),
('KN','XCD'),('KP','KPW'),('KR','KRW'),('KW','KWD'),('KY','KYD'),('KZ','KZT'),('LA','LAK'),('LB','LBP'),
('LC','XCD'),('LI','CHF'),('LK','LKR'),('LR','LRD'),('LS','LSL'),('LT','EUR'),('LU','EUR'),('LV','EUR'),
('LY','LYD'),('MA','MAD'),('MC','EUR'),('MD','MDL'),('ME','EUR'),('MF','EUR'),('MG','MGA'),('MH','USD'),
('MK','MKD'),('ML','XOF'),('MM','MMK'),('MN','MNT'),('MO','MOP'),('MP','USD'),('MQ','EUR'),('MR','MRU'),
('MS','XCD'),('MT','EUR'),('MU','MUR'),('MV','MVR'),('MW','MWK'),('MX','MXN'),('MY','MYR'),('MZ','MZN'),
('NA','NAD'),('NC','XPF'),('NE','XOF'),('NF','AUD'),('NG','NGN'),('NI','NIO'),('NL','EUR'),('NO','NOK'),
('NP','NPR'),('NR','AUD'),('NU','NZD'),('NZ','NZD'),('OM','OMR'),('PA','PAB'),('PE','PEN'),('PF','XPF'),
('PG','PGK'),('PH','PHP'),('PK','PKR'),('PL','PLN'),('PM','EUR'),('PN','NZD'),('PR','USD'),('PS','ILS'),
('PT','EUR'),('PW','USD'),('PY','PYG'),('QA','QAR'),('RE','EUR'),('RO','RON'),('RS','RSD'),('RU','RUB'),
('RW','RWF'),('SA','SAR'),('SB','SBD'),('SC','SCR'),('SD','SDG'),('SE','SEK'),('SG','SGD'),('SH','SHP'),
('SI','EUR'),('SJ','NOK'),('SK','EUR'),('SL','SLE'),('SM','EUR'),('SN','XOF'),('SO','SOS'),('SR','SRD'),
('SS','SSP'),('ST','STN'),('SV','USD'),('SX','XCG'),('SY','SYP'),('SZ','SZL'),('TC','USD'),('TD','XAF'),
('TF','EUR'),('TG','XOF'),('TH','THB'),('TJ','TJS'),('TK','NZD'),('TL','USD'),('TM','TMT'),('TN','TND'),
('TO','TOP'),('TR','TRY'),('TT','TTD'),('TV','AUD'),('TW','TWD'),('TZ','TZS'),('UA','UAH'),('UG','UGX'),
('UM','USD'),('US','USD'),('UY','UYU'),('UZ','UZS'),('VA','EUR'),('VC','XCD'),('VE','VES'),('VG','USD'),
('VI','USD'),('VN','VND'),('VU','VUV'),('WF','XPF'),('WS','WST'),('XK','EUR'),('YE','YER'),('YT','EUR'),
('ZA','ZAR'),('ZM','ZMW'),('ZW','ZWG')
)
INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,minor_units,is_active,rate_status)
SELECT DISTINCT cm.currency_code,cm.currency_code,cm.currency_code,2,true,'requires_review'
FROM country_map cm
ON CONFLICT(currency_code) DO NOTHING;
WITH country_map(country_code,currency_code) AS (VALUES
('AD','EUR'),('AE','AED'),('AF','AFN'),('AG','XCD'),('AI','XCD'),('AL','ALL'),('AM','AMD'),('AN','ANG'),
('AO','AOA'),('AQ','USD'),('AR','ARS'),('AS','USD'),('AT','EUR'),('AU','AUD'),('AW','AWG'),('AX','EUR'),
('AZ','AZN'),('BA','BAM'),('BB','BBD'),('BD','BDT'),('BE','EUR'),('BF','XOF'),('BG','EUR'),('BH','BHD'),
('BI','BIF'),('BJ','XOF'),('BL','EUR'),('BM','BMD'),('BN','BND'),('BO','BOB'),('BQ','USD'),('BR','BRL'),
('BS','BSD'),('BT','BTN'),('BV','NOK'),('BW','BWP'),('BY','BYN'),('BZ','BZD'),('CA','CAD'),('CC','AUD'),
('CD','CDF'),('CF','XAF'),('CG','XAF'),('CH','CHF'),('CI','XOF'),('CK','NZD'),('CL','CLP'),('CM','XAF'),
('CN','CNY'),('CO','COP'),('CR','CRC'),('CU','CUP'),('CV','CVE'),('CW','XCG'),('CX','AUD'),('CY','EUR'),
('CZ','CZK'),('DE','EUR'),('DJ','DJF'),('DK','DKK'),('DM','XCD'),('DO','DOP'),('DZ','DZD'),('EC','USD'),
('EE','EUR'),('EG','EGP'),('EH','MAD'),('ER','ERN'),('ES','EUR'),('ET','ETB'),('FI','EUR'),('FJ','FJD'),
('FK','FKP'),('FM','USD'),('FO','DKK'),('FR','EUR'),('GA','XAF'),('GB','GBP'),('GD','XCD'),('GE','GEL'),
('GF','EUR'),('GG','GBP'),('GH','GHS'),('GI','GIP'),('GL','DKK'),('GM','GMD'),('GN','GNF'),('GP','EUR'),
('GQ','XAF'),('GR','EUR'),('GS','FKP'),('GT','GTQ'),('GU','USD'),('GW','XOF'),('GY','GYD'),('HK','HKD'),
('HM','AUD'),('HN','HNL'),('HR','EUR'),('HT','HTG'),('HU','HUF'),('ID','IDR'),('IE','EUR'),('IL','ILS'),
('IM','GBP'),('IN','INR'),('IO','USD'),('IQ','IQD'),('IR','IRR'),('IS','ISK'),('IT','EUR'),('JE','GBP'),
('JM','JMD'),('JO','JOD'),('JP','JPY'),('KE','KES'),('KG','KGS'),('KH','KHR'),('KI','AUD'),('KM','KMF'),
('KN','XCD'),('KP','KPW'),('KR','KRW'),('KW','KWD'),('KY','KYD'),('KZ','KZT'),('LA','LAK'),('LB','LBP'),
('LC','XCD'),('LI','CHF'),('LK','LKR'),('LR','LRD'),('LS','LSL'),('LT','EUR'),('LU','EUR'),('LV','EUR'),
('LY','LYD'),('MA','MAD'),('MC','EUR'),('MD','MDL'),('ME','EUR'),('MF','EUR'),('MG','MGA'),('MH','USD'),
('MK','MKD'),('ML','XOF'),('MM','MMK'),('MN','MNT'),('MO','MOP'),('MP','USD'),('MQ','EUR'),('MR','MRU'),
('MS','XCD'),('MT','EUR'),('MU','MUR'),('MV','MVR'),('MW','MWK'),('MX','MXN'),('MY','MYR'),('MZ','MZN'),
('NA','NAD'),('NC','XPF'),('NE','XOF'),('NF','AUD'),('NG','NGN'),('NI','NIO'),('NL','EUR'),('NO','NOK'),
('NP','NPR'),('NR','AUD'),('NU','NZD'),('NZ','NZD'),('OM','OMR'),('PA','PAB'),('PE','PEN'),('PF','XPF'),
('PG','PGK'),('PH','PHP'),('PK','PKR'),('PL','PLN'),('PM','EUR'),('PN','NZD'),('PR','USD'),('PS','ILS'),
('PT','EUR'),('PW','USD'),('PY','PYG'),('QA','QAR'),('RE','EUR'),('RO','RON'),('RS','RSD'),('RU','RUB'),
('RW','RWF'),('SA','SAR'),('SB','SBD'),('SC','SCR'),('SD','SDG'),('SE','SEK'),('SG','SGD'),('SH','SHP'),
('SI','EUR'),('SJ','NOK'),('SK','EUR'),('SL','SLE'),('SM','EUR'),('SN','XOF'),('SO','SOS'),('SR','SRD'),
('SS','SSP'),('ST','STN'),('SV','USD'),('SX','XCG'),('SY','SYP'),('SZ','SZL'),('TC','USD'),('TD','XAF'),
('TF','EUR'),('TG','XOF'),('TH','THB'),('TJ','TJS'),('TK','NZD'),('TL','USD'),('TM','TMT'),('TN','TND'),
('TO','TOP'),('TR','TRY'),('TT','TTD'),('TV','AUD'),('TW','TWD'),('TZ','TZS'),('UA','UAH'),('UG','UGX'),
('UM','USD'),('US','USD'),('UY','UYU'),('UZ','UZS'),('VA','EUR'),('VC','XCD'),('VE','VES'),('VG','USD'),
('VI','USD'),('VN','VND'),('VU','VUV'),('WF','XPF'),('WS','WST'),('XK','EUR'),('YE','YER'),('YT','EUR'),
('ZA','ZAR'),('ZM','ZMW'),('ZW','ZWG')
)
INSERT INTO public.bl_country_currency(country_code,currency_code)
SELECT country_code,currency_code FROM country_map
ON CONFLICT(country_code) DO UPDATE SET currency_code=EXCLUDED.currency_code;

WITH rates AS (
  SELECT * FROM jsonb_each_text('{"USD":1,"AED":3.6725,"AFN":66.740382,"ALL":83.598156,"AMD":357.134755,"ANG":1.79,"AOA":924.792223,"ARS":1629.9277,"AUD":1.536095,"AWG":1.79,"AZN":1.700042,"BAM":1.828077,"BBD":2,"BDT":125.192794,"BGN":1.828077,"BHD":0.376,"BIF":3010.986861,"BMD":1,"BND":1.299299,"BOB":11.670941,"BRL":5.648619,"BSD":1,"BTN":93.000236,"BWP":14.479168,"BYN":3.006863,"BZD":2,"CAD":1.434428,"CDF":2304.259345,"CHF":0.86279,"CLF":0.025643,"CLP":1013.561413,"CNY":6.685703,"COP":3402.657497,"CRC":443.14939,"CUP":24,"CVE":103.062583,"CZK":22.856829,"DJF":177.721,"DKK":6.983568,"DOP":60.792451,"DZD":140.089661,"EGP":53.881528,"ERN":15,"ETB":161.347847,"EUR":0.934731,"FJD":2.318275,"FKP":0.781959,"GBP":0.782006,"GEL":2.585038,"GHS":12.029993,"GIP":0.781959,"GMD":74.798276,"GNF":8882.116923,"GTQ":7.656123,"GYD":209.528485,"HKD":7.838242,"HNL":26.84034,"HTG":131.242137,"HUF":341.675913,"IDR":18438.856186,"ILS":3.291817,"INR":92.997585,"IQD":1512.890194,"IRR":2006076.688435,"ISK":126.885208,"JMD":158.598282,"JOD":0.709,"JPY":161.920312,"KES":130.020044,"KGS":87.466434,"KHR":4079.839067,"KMF":459.83283,"KRW":1333.804212,"KWD":0.311233,"KYD":0.833333,"KZT":456.20175,"LAK":22485.055042,"LBP":89500,"LKR":333.355399,"LRD":161.003606,"LSL":17.743993,"LYD":6.527727,"MAD":10.292844,"MDL":18.738572,"MGA":4627.289422,"MKD":57.357338,"MMK":2098.320629,"MNT":3610.885386,"MOP":8.073363,"MRU":41.078366,"MUR":47.439661,"MVR":15.437012,"MWK":1735.024287,"MXN":19.861326,"MYR":4.159219,"MZN":63.915772,"NAD":17.743993,"NGN":1395.698493,"NIO":36.79456,"NOK":9.954334,"NPR":148.800377,"NZD":1.854924,"OMR":0.384497,"PAB":1,"PEN":3.491443,"PGK":4.5255,"PHP":64.118744,"PKR":276.637937,"PLN":4.136778,"PYG":6190.234617,"QAR":3.64,"RON":4.998266,"RSD":110.008105,"RUB":82.017339,"RWF":1478.554212,"SAR":3.75,"SBD":8.126458,"SCR":14.560142,"SDG":458.581316,"SEK":10.496325,"SGD":1.299353,"SLE":23.458501,"SOS":571.108392,"SRD":37.413878,"SSP":6171.488572,"STN":22.899681,"SZL":17.743993,"THB":34.003827,"TJS":9.252711,"TMT":3.499797,"TND":3.119462,"TOP":2.428387,"TRY":51.650732,"TTD":6.791689,"TWD":33.04747,"TZS":2810.083143,"UAH":44.89187,"UGX":4294.275263,"UYU":41.416988,"UZS":12303.855735,"VES":949.2226,"VND":25920.443186,"VUV":122.775017,"WST":2.824657,"XAF":613.11044,"XCD":2.7,"XOF":613.11044,"XPF":111.537334,"YER":236.489844,"ZAR":17.74423,"ZMW":22.712557,"ZWG":26.3563}'::jsonb)
)
INSERT INTO public.bl_exchange_rates(base_currency,currency_code,reference_rate,configured_rate,adjustment_percent,source,source_updated_at,effective_at,change_reason,is_active)
SELECT 'USD',key,value::numeric,
  CASE WHEN key='KES' THEN 131.0000000000 ELSE value::numeric END,
  CASE WHEN key='KES' THEN ((131.0000000000/value::numeric)-1)*100 ELSE 0 END,
  'ExchangeRate-API open.er-api.com/v6/latest/USD',
  '2026-12-28T00:02:31Z'::timestamptz,
  '2026-12-28T00:02:31Z'::timestamptz,
  CASE WHEN key='KES' THEN 'Creator-favourable initial rate: configured at KSh 131.00 vs verified reference rate' ELSE 'Initial verified reference rate import' END,
  true
FROM rates
WHERE NOT EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=key AND r.is_active);
UPDATE public.bl_currency_catalog c
SET rate_status=CASE WHEN EXISTS(SELECT 1 FROM public.bl_exchange_rates r WHERE r.currency_code=c.currency_code AND r.is_active) THEN 'active' ELSE 'requires_review' END;
INSERT INTO public.bl_withdrawal_country_settings(country_code,currency_code,minimum_withdrawal,payout_enabled,change_reason)
SELECT cc.country_code,cc.currency_code,
  CASE WHEN cc.country_code='KE' THEN 1300::numeric
       WHEN er.configured_rate IS NOT NULL THEN 10*er.configured_rate
       ELSE 10 END,
  false,'Initial minimum: USD 10 equivalent; payout provider setup required'
FROM public.bl_country_currency cc
LEFT JOIN LATERAL (SELECT configured_rate FROM public.bl_exchange_rates x
  WHERE x.currency_code=cc.currency_code AND x.is_active ORDER BY effective_at DESC LIMIT 1) er ON true
ON CONFLICT(country_code) DO NOTHING;

ALTER TABLE public.bl_currency_catalog ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_country_currency ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_exchange_rates ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_withdrawal_country_settings ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.bl_financial_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_wallet_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_payout_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_earnings_ledger ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.creator_monetization_entitlements ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.withdrawal_requests ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS bl_currency_catalog_read ON public.bl_currency_catalog;
CREATE POLICY bl_currency_catalog_read ON public.bl_currency_catalog FOR SELECT TO authenticated USING (is_active);
DROP POLICY IF EXISTS bl_country_currency_read ON public.bl_country_currency;
CREATE POLICY bl_country_currency_read ON public.bl_country_currency FOR SELECT TO authenticated USING (is_supported);
DROP POLICY IF EXISTS bl_exchange_rates_read ON public.bl_exchange_rates;
CREATE POLICY bl_exchange_rates_read ON public.bl_exchange_rates FOR SELECT TO authenticated USING (is_active AND effective_at<=now());
DROP POLICY IF EXISTS bl_withdrawal_settings_read ON public.bl_withdrawal_country_settings;
CREATE POLICY bl_withdrawal_settings_read ON public.bl_withdrawal_country_settings FOR SELECT TO authenticated USING (true);
DROP POLICY IF EXISTS creator_wallet_preferences_read ON public.creator_wallet_preferences;
CREATE POLICY creator_wallet_preferences_read ON public.creator_wallet_preferences FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_payout_accounts_read ON public.creator_payout_accounts;
CREATE POLICY creator_payout_accounts_read ON public.creator_payout_accounts FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_earnings_ledger_read ON public.creator_earnings_ledger;
CREATE POLICY creator_earnings_ledger_read ON public.creator_earnings_ledger FOR SELECT TO authenticated USING (creator_id=(select auth.uid()));
DROP POLICY IF EXISTS creator_monetization_entitlements_read ON public.creator_monetization_entitlements;
CREATE POLICY creator_monetization_entitlements_read ON public.creator_monetization_entitlements FOR SELECT TO authenticated USING (user_id=(select auth.uid()));
DROP POLICY IF EXISTS withdrawal_requests_read ON public.withdrawal_requests;
CREATE POLICY withdrawal_requests_read ON public.withdrawal_requests FOR SELECT TO authenticated USING (user_id=(select auth.uid()));

REVOKE INSERT,UPDATE,DELETE ON public.creator_earnings_ledger FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.creator_monetization_entitlements FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.bl_currency_catalog,public.bl_country_currency,public.bl_exchange_rates,
  public.bl_withdrawal_country_settings,public.bl_financial_policy FROM anon,authenticated;
REVOKE INSERT,UPDATE,DELETE ON public.withdrawal_requests FROM anon,authenticated;
GRANT SELECT ON public.bl_currency_catalog,public.bl_country_currency,public.bl_exchange_rates,
  public.bl_withdrawal_country_settings TO authenticated;
GRANT SELECT ON public.creator_wallet_preferences,public.creator_payout_accounts,
  public.creator_earnings_ledger,public.creator_monetization_entitlements,public.withdrawal_requests TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_is_finance_admin()
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path=''
AS $$
  SELECT auth.uid() IS NOT NULL AND (
    COALESCE(public.is_platform_admin(),false)
    OR EXISTS(SELECT 1 FROM public.user_roles ur WHERE ur.user_id=auth.uid() AND ur.role::text='finance_admin')
  );
$$;
REVOKE ALL ON FUNCTION public.bl_is_finance_admin() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.bl_is_finance_admin() TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_monetization_entitlement(p_user_id uuid)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_badge public.verification_badges%ROWTYPE; v_identity public.badge_identity_applications%ROWTYPE; v_start timestamptz;
BEGIN
  SELECT * INTO v_badge FROM public.verification_badges b
  WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
  ORDER BY b.granted_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_identity FROM public.badge_identity_applications a
  WHERE a.user_id=p_user_id AND a.requested_plan='permanent' AND a.status='approved'
    AND a.payment_identity_verified_by_admin IS TRUE
  ORDER BY a.reviewed_at DESC NULLS LAST LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  v_start:=GREATEST(COALESCE(v_badge.granted_at,now()),COALESCE(v_identity.reviewed_at,v_identity.submitted_at,now()));
  INSERT INTO public.creator_monetization_entitlements(user_id,pathway,starts_at,unlocks_at,status,source_badge_id,identity_application_id)
  VALUES(p_user_id,'permanent_verification',v_start,v_start+interval '30 days','waiting',v_badge.id,v_identity.id)
  ON CONFLICT(user_id) DO UPDATE SET
    pathway='permanent_verification',starts_at=EXCLUDED.starts_at,unlocks_at=EXCLUDED.unlocks_at,
    source_badge_id=EXCLUDED.source_badge_id,identity_application_id=EXCLUDED.identity_application_id,
    status=CASE WHEN public.creator_monetization_entitlements.status='revoked' THEN 'revoked'
                WHEN now()>=EXCLUDED.unlocks_at THEN 'unlocked' ELSE 'waiting' END,
    unlocked_at=CASE WHEN now()>=EXCLUDED.unlocks_at THEN EXCLUDED.unlocks_at ELSE NULL END,
    updated_at=now();
END;
$$;
REVOKE ALL ON FUNCTION public.bl_sync_permanent_monetization_entitlement(uuid) FROM PUBLIC,anon,authenticated;

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_badge()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.entitlement_type='permanent' THEN PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id); END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_badge ON public.verification_badges;
CREATE TRIGGER bl_sync_permanent_entitlement_badge
AFTER INSERT OR UPDATE OF entitlement_type,granted_at ON public.verification_badges
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_badge();

CREATE OR REPLACE FUNCTION public.bl_sync_permanent_entitlement_from_identity()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NEW.status='approved' AND NEW.requested_plan='permanent' AND NEW.payment_identity_verified_by_admin IS TRUE THEN
    PERFORM public.bl_sync_permanent_monetization_entitlement(NEW.user_id);
  END IF;
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_sync_permanent_entitlement_identity ON public.badge_identity_applications;
CREATE TRIGGER bl_sync_permanent_entitlement_identity
AFTER INSERT OR UPDATE OF status,requested_plan,payment_identity_verified_by_admin,reviewed_at
ON public.badge_identity_applications
FOR EACH ROW EXECUTE FUNCTION public.bl_sync_permanent_entitlement_from_identity();

-- Backfill entitlements from already verified permanent badge owners.
DO $$
DECLARE r record;
BEGIN
  FOR r IN SELECT DISTINCT user_id FROM public.verification_badges WHERE entitlement_type='permanent'
  LOOP PERFORM public.bl_sync_permanent_monetization_entitlement(r.user_id); END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.creator_is_monetized(p_user_id uuid DEFAULT auth.uid())
RETURNS boolean LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_ent public.creator_monetization_entitlements%ROWTYPE;
BEGIN
  IF p_user_id IS NULL OR (auth.uid() IS NULL AND COALESCE(auth.role(),'')<>'service_role')
     OR (auth.uid() IS NOT NULL AND p_user_id<>auth.uid() AND NOT public.bl_is_finance_admin()) THEN
    RAISE EXCEPTION 'Not authorized to inspect this creator monetization status' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_ent FROM public.creator_monetization_entitlements e WHERE e.user_id=p_user_id;
  IF FOUND AND v_ent.status<>'revoked' AND now()>=v_ent.unlocks_at THEN
    IF v_ent.pathway='permanent_verification' THEN
      RETURN EXISTS(SELECT 1 FROM public.verification_badges b
        JOIN public.badge_identity_applications a ON a.user_id=b.user_id
        WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
          AND a.requested_plan='permanent' AND a.status='approved' AND a.payment_identity_verified_by_admin IS TRUE)
        AND NOT EXISTS(SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned');
    END IF;
  END IF;
  RETURN EXISTS(SELECT 1 FROM public.creator_monetization_applications m
    WHERE m.user_id=p_user_id AND m.pathway='standard_eligibility' AND m.status='approved')
    AND NOT EXISTS(SELECT 1 FROM public.burned_users bu WHERE bu.user_id=p_user_id AND bu.status='burned');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_is_monetized(uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_is_monetized(uuid) TO authenticated,service_role;

CREATE OR REPLACE FUNCTION public.creator_set_display_country(p_country_code text)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_uid uuid:=auth.uid(); v_currency text;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF NULLIF(trim(p_country_code),'') IS NULL THEN
    INSERT INTO public.creator_wallet_preferences(user_id,display_country_code,display_currency_code)
    VALUES(v_uid,NULL,'USD')
    ON CONFLICT(user_id) DO UPDATE SET display_country_code=NULL,display_currency_code='USD',updated_at=now();
    RETURN jsonb_build_object('success',true,'country_code',NULL,'currency_code','USD');
  END IF;
  SELECT currency_code INTO v_currency FROM public.bl_country_currency
  WHERE country_code=upper(trim(p_country_code)) AND is_supported;
  IF v_currency IS NULL THEN RAISE EXCEPTION 'Country currency is not configured' USING ERRCODE='22023'; END IF;
  INSERT INTO public.creator_wallet_preferences(user_id,display_country_code,display_currency_code)
  VALUES(v_uid,upper(trim(p_country_code)),v_currency)
  ON CONFLICT(user_id) DO UPDATE SET display_country_code=EXCLUDED.display_country_code,
    display_currency_code=EXCLUDED.display_currency_code,updated_at=now();
  RETURN jsonb_build_object('success',true,'country_code',upper(trim(p_country_code)),'currency_code',v_currency);
END;
$$;
REVOKE ALL ON FUNCTION public.creator_set_display_country(text) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_set_display_country(text) TO authenticated;

CREATE OR REPLACE FUNCTION public.bl_record_creator_earning(
  p_creator_id uuid,p_category text,p_source_type text,p_source_id text,
  p_original_amount numeric,p_original_currency text,p_usd_amount numeric
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_currency text; v_rate numeric; v_rate_id uuid; v_id uuid;
BEGIN
  IF COALESCE(auth.role(),'')<>'service_role' AND current_user NOT IN ('postgres','supabase_admin') THEN
    RAISE EXCEPTION 'Trusted server recording required' USING ERRCODE='42501';
  END IF;
  IF p_category NOT IN ('post_video_gift','livestream_gift','creator_subscription','song_unlock','content_monetization')
     OR p_original_amount<=0 OR p_usd_amount<=0 THEN
    RAISE EXCEPTION 'Invalid earning transaction' USING ERRCODE='22023';
  END IF;
  SELECT COALESCE(w.display_currency_code,'USD') INTO v_currency
  FROM public.creator_wallet_preferences w WHERE w.user_id=p_creator_id;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates
  WHERE currency_code=v_currency AND is_active AND effective_at<=now()
  ORDER BY effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NULL THEN RAISE EXCEPTION 'No verified active exchange rate for %',v_currency USING ERRCODE='22023'; END IF;
  INSERT INTO public.creator_earnings_ledger(creator_id,earning_category,source_type,source_transaction_id,
    original_amount,original_currency,usd_amount,display_currency_code,display_amount,exchange_rate_id)
  VALUES(p_creator_id,p_category,p_source_type,p_source_id,p_original_amount,upper(p_original_currency),
    p_usd_amount,v_currency,round(p_usd_amount*v_rate,8),v_rate_id)
  ON CONFLICT(source_type,source_transaction_id,earning_category) DO NOTHING
  RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.bl_record_creator_earning(uuid,text,text,text,numeric,text,numeric) TO service_role;

CREATE OR REPLACE FUNCTION public.bl_ledger_gift_transaction()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_percent numeric; v_coin_kes numeric; v_kes numeric; v_usd numeric; v_kes_rate numeric;
BEGIN
  SELECT gift_receiver_percent,coin_to_ksh INTO v_percent,v_coin_kes
  FROM public.platform_economy_settings ORDER BY id LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF v_kes_rate IS NULL OR v_coin_kes IS NULL OR v_percent IS NULL OR NEW.coin_value<=0 THEN RETURN NEW; END IF;
  v_kes:=NEW.coin_value*v_coin_kes*(v_percent/100);
  v_usd:=v_kes/v_kes_rate;
  PERFORM public.bl_record_creator_earning(NEW.recipient_id,
    CASE WHEN lower(COALESCE(NEW.content_type,'')) LIKE '%live%' THEN 'livestream_gift' ELSE 'post_video_gift' END,
    'gift_transactions',NEW.id::text,NEW.coin_value*(v_percent/100),'COIN',v_usd);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_gift_transaction ON public.gift_transactions;
CREATE TRIGGER bl_ledger_gift_transaction AFTER INSERT ON public.gift_transactions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_gift_transaction();

CREATE OR REPLACE FUNCTION public.bl_ledger_coin_earning()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_kes_rate numeric; v_coin_kes numeric; v_kes numeric; v_usd numeric;
BEGIN
  IF NEW.transaction_type<>'song_unlock_earning' OR NEW.amount<=0 THEN RETURN NEW; END IF;
  SELECT coin_to_ksh INTO v_coin_kes FROM public.platform_economy_settings ORDER BY id LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF v_kes_rate IS NULL OR v_coin_kes IS NULL THEN RETURN NEW; END IF;
  v_kes:=NEW.amount*v_coin_kes;
  v_usd:=v_kes/v_kes_rate;
  PERFORM public.bl_record_creator_earning(NEW.user_id,'song_unlock','coin_transactions',NEW.id::text,
    NEW.amount,'COIN',v_usd);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_coin_earning ON public.coin_transactions;
CREATE TRIGGER bl_ledger_coin_earning AFTER INSERT ON public.coin_transactions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_coin_earning();

CREATE OR REPLACE FUNCTION public.bl_ledger_creator_subscription()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_price numeric; v_kes_rate numeric;
BEGIN
  IF NULLIF(NEW.paystack_reference,'') IS NULL THEN RETURN NEW; END IF;
  SELECT subscription_price_ksh INTO v_price FROM public.profiles
  WHERE user_id=NEW.subscribed_to_id OR id=NEW.subscribed_to_id
  ORDER BY CASE WHEN user_id=NEW.subscribed_to_id THEN 0 ELSE 1 END LIMIT 1;
  SELECT configured_rate INTO v_kes_rate FROM public.bl_exchange_rates
  WHERE currency_code='KES' AND is_active AND effective_at<=COALESCE(NEW.created_at,now())
  ORDER BY effective_at DESC LIMIT 1;
  IF COALESCE(v_price,0)<=0 OR v_kes_rate IS NULL THEN RETURN NEW; END IF;
  PERFORM public.bl_record_creator_earning(NEW.subscribed_to_id,'creator_subscription',
    'subscriptions',NEW.id::text,v_price,'KES',v_price/v_kes_rate);
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS bl_ledger_creator_subscription ON public.subscriptions;
CREATE TRIGGER bl_ledger_creator_subscription AFTER INSERT ON public.subscriptions
FOR EACH ROW EXECUTE FUNCTION public.bl_ledger_creator_subscription();

CREATE OR REPLACE FUNCTION public.creator_get_earnings_summary()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
DECLARE
  v_uid uuid:=auth.uid(); v_country text; v_currency text:='USD'; v_symbol text:='$';
  v_rate numeric:=1; v_rate_id uuid; v_unlocked boolean:=false; v_minimum numeric:=10;
  v_total numeric:=0; v_post numeric:=0; v_live numeric:=0; v_sub numeric:=0; v_song numeric:=0; v_content numeric:=0;
  v_pending numeric:=0; v_completed numeric:=0; v_withdrawable numeric:=0; v_locked numeric:=0;
  v_artist_claimed boolean:=false; v_entitlement jsonb:='{}'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT COALESCE(w.display_country_code,p.country_code),COALESCE(w.display_currency_code,cc.currency_code,'USD')
  INTO v_country,v_currency
  FROM public.profiles p
  LEFT JOIN public.creator_wallet_preferences w ON w.user_id=p.user_id
  LEFT JOIN public.bl_country_currency cc ON cc.country_code=COALESCE(w.display_country_code,p.country_code)
  WHERE p.user_id=v_uid OR p.id=v_uid ORDER BY CASE WHEN p.user_id=v_uid THEN 0 ELSE 1 END LIMIT 1;
  v_currency:=COALESCE(v_currency,'USD');
  SELECT symbol INTO v_symbol FROM public.bl_currency_catalog WHERE currency_code=v_currency;
  SELECT id,configured_rate INTO v_rate_id,v_rate FROM public.bl_exchange_rates
  WHERE currency_code=v_currency AND is_active AND effective_at<=now()
  ORDER BY effective_at DESC LIMIT 1;
  IF v_currency='USD' THEN v_rate:=1; END IF;
  IF v_rate IS NULL THEN v_rate:=1; v_currency:='USD'; v_symbol:='$'; v_rate_id:=NULL; END IF;
  v_unlocked:=public.creator_is_monetized(v_uid);
  SELECT EXISTS(SELECT 1 FROM public.profiles p WHERE p.user_id=v_uid AND NULLIF(p.apple_music_artist_id,'') IS NOT NULL)
  INTO v_artist_claimed;
  SELECT jsonb_build_object('pathway',e.pathway,'starts_at',e.starts_at,'unlocks_at',e.unlocks_at,
    'status',CASE WHEN e.status='revoked' THEN 'revoked' WHEN now()>=e.unlocks_at THEN 'unlocked' ELSE 'waiting' END)
  INTO v_entitlement FROM public.creator_monetization_entitlements e WHERE e.user_id=v_uid;
  SELECT
    COALESCE(SUM(usd_amount),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='post_video_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='livestream_gift'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='creator_subscription'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='song_unlock'),0),
    COALESCE(SUM(usd_amount) FILTER(WHERE earning_category='content_monetization'),0)
  INTO v_total,v_post,v_live,v_sub,v_song,v_content
  FROM public.creator_earnings_ledger WHERE creator_id=v_uid AND transaction_status='confirmed';
  SELECT COALESCE(SUM(amount_usd),0) FILTER(WHERE status IN ('pending','processing')),
    COALESCE(SUM(amount_usd),0) FILTER(WHERE status='completed')
  INTO v_pending,v_completed FROM public.withdrawal_requests WHERE user_id=v_uid;
  v_locked:=CASE WHEN v_unlocked THEN 0 ELSE v_total END;
  v_withdrawable:=CASE WHEN v_unlocked THEN GREATEST(v_total-v_pending-v_completed,0) ELSE 0 END;
  SELECT COALESCE(minimum_withdrawal,10*v_rate) INTO v_minimum
  FROM public.bl_withdrawal_country_settings WHERE country_code=v_country;
  IF v_minimum IS NULL THEN v_minimum:=10*v_rate; END IF;
  RETURN jsonb_build_object(
    'currency_code',v_currency,'currency_symbol',COALESCE(v_symbol,v_currency),'country_code',v_country,
    'exchange_rate',v_rate,'exchange_rate_id',v_rate_id,'minimum_withdrawal',v_minimum,
    'total_earned',round(v_total*v_rate,8),'locked_balance',round(v_locked*v_rate,8),
    'withdrawable_balance',round(v_withdrawable*v_rate,8),'pending_withdrawal',round(v_pending*v_rate,8),
    'completed_withdrawals',round(v_completed*v_rate,8),
    'post_video_gifts',round(v_post*v_rate,8),'livestream_gifts',round(v_live*v_rate,8),
    'creator_subscriptions',round(v_sub*v_rate,8),
    'song_unlocks',CASE WHEN v_artist_claimed THEN round(v_song*v_rate,8) ELSE NULL END,
    'content_monetization',round(v_content*v_rate,8),
    'artist_profile_claimed',v_artist_claimed,'monetization_unlocked',v_unlocked,
    'withdrawals_locked',NOT v_unlocked,'entitlement',COALESCE(v_entitlement,'{}'::jsonb)
  );
END;
$$;
REVOKE ALL ON FUNCTION public.creator_get_earnings_summary() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_get_earnings_summary() TO authenticated;

CREATE OR REPLACE FUNCTION public.creator_request_withdrawal(
  p_amount_local numeric,p_payout_account_id uuid,p_idempotency_key uuid
)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_uid uuid:=auth.uid(); v_account public.creator_payout_accounts%ROWTYPE;
  v_summary jsonb; v_currency text; v_rate numeric; v_rate_id uuid; v_usd numeric;
  v_min numeric; v_available numeric; v_pending numeric; v_completed numeric; v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  IF p_idempotency_key IS NULL OR p_amount_local<=0 THEN RAISE EXCEPTION 'Invalid withdrawal request' USING ERRCODE='22023'; END IF;
  IF EXISTS(SELECT 1 FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key) THEN
    RETURN (SELECT jsonb_build_object('success',true,'withdrawal_id',id,'status',status)
      FROM public.withdrawal_requests WHERE user_id=v_uid AND idempotency_key=p_idempotency_key);
  END IF;
  IF NOT public.creator_is_monetized(v_uid) THEN
    RAISE EXCEPTION 'Your earnings are safely stored until you unlock your monetization after finishing your monetization criteria.' USING ERRCODE='42501';
  END IF;
  SELECT * INTO v_account FROM public.creator_payout_accounts
  WHERE id=p_payout_account_id AND user_id=v_uid AND verification_status='verified' FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION 'A verified payout account is required' USING ERRCODE='42501'; END IF;
  v_summary:=public.creator_get_earnings_summary();
  v_currency:=v_summary->>'currency_code';
  v_rate:=(v_summary->>'exchange_rate')::numeric;
  v_rate_id:=(v_summary->>'exchange_rate_id')::uuid;
  IF v_currency<>v_account.currency_code OR v_account.country_code IS DISTINCT FROM v_summary->>'country_code' THEN
    RAISE EXCEPTION 'Payout country and currency must match your verified payout account' USING ERRCODE='22023';
  END IF;
  v_usd:=p_amount_local/v_rate;
  v_min:=(v_summary->>'minimum_withdrawal')::numeric;
  v_available:=(v_summary->>'withdrawable_balance')::numeric;
  IF p_amount_local<v_min THEN RAISE EXCEPTION 'Minimum withdrawal is % %',v_summary->>'currency_symbol',v_min USING ERRCODE='22023'; END IF;
  IF p_amount_local>v_available THEN RAISE EXCEPTION 'Insufficient withdrawable balance' USING ERRCODE='22023'; END IF;
  SELECT COALESCE(SUM(amount_usd),0) INTO v_pending FROM public.withdrawal_requests
  WHERE user_id=v_uid AND status IN ('pending','processing');
  IF v_usd>GREATEST((v_available/v_rate)-v_pending,0) THEN RAISE EXCEPTION 'Insufficient available balance' USING ERRCODE='22023'; END IF;
  INSERT INTO public.withdrawal_requests(user_id,payout_account_id,amount_usd,amount_local,currency_code,exchange_rate_id,idempotency_key)
  VALUES(v_uid,p_payout_account_id,v_usd,p_amount_local,v_currency,v_rate_id,p_idempotency_key)
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'withdrawal_id',v_id,'status','pending');
END;
$$;
REVOKE ALL ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.creator_request_withdrawal(numeric,uuid,uuid) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_get_currency_configuration()
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN jsonb_build_object(
    'currencies',(SELECT COALESCE(jsonb_agg(jsonb_build_object('currency_code',c.currency_code,'symbol',c.symbol,
      'active',c.is_active,'rate_status',c.rate_status,'reference_rate',r.reference_rate,
      'configured_rate',r.configured_rate,'adjustment_percent',r.adjustment_percent,
      'effective_at',r.effective_at,'source',r.source,'reason',r.change_reason,'updated_by',r.created_by)
      ORDER BY c.currency_code),'[]'::jsonb)
      FROM public.bl_currency_catalog c LEFT JOIN LATERAL
      (SELECT * FROM public.bl_exchange_rates x WHERE x.currency_code=c.currency_code AND x.is_active AND x.effective_at<=now()
       ORDER BY effective_at DESC LIMIT 1) r ON true),
    'withdrawal_minimums',(SELECT COALESCE(jsonb_agg(to_jsonb(w) ORDER BY country_code),'[]'::jsonb)
      FROM public.bl_withdrawal_country_settings w),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c WHERE c.is_active AND c.rate_status='requires_review')
  );
END;
$$;
REVOKE ALL ON FUNCTION public.admin_get_currency_configuration() FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_get_currency_configuration() TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_upsert_exchange_rate(
  p_currency_code text,p_reference_rate numeric,p_configured_rate numeric,p_source text,
  p_effective_at timestamptz,p_reason text,p_finance_confirmation boolean
)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
DECLARE v_id uuid; v_code text:=upper(trim(p_currency_code)); v_adjust numeric;
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_reference_rate<=0 OR p_configured_rate<=0 OR length(trim(COALESCE(p_reason,'')))<8
     OR NULLIF(trim(p_source),'') IS NULL THEN RAISE EXCEPTION 'Valid rates, source and change reason are required' USING ERRCODE='22023'; END IF;
  IF NOT EXISTS(SELECT 1 FROM public.bl_currency_catalog WHERE currency_code=v_code) THEN
    INSERT INTO public.bl_currency_catalog(currency_code,currency_name,symbol,is_active,rate_status)
    VALUES(v_code,v_code,v_code,true,'requires_review');
  END IF;
  UPDATE public.bl_exchange_rates SET is_active=false
  WHERE currency_code=v_code AND is_active AND effective_at<=COALESCE(p_effective_at,now());
  v_adjust:=((p_configured_rate/p_reference_rate)-1)*100;
  INSERT INTO public.bl_exchange_rates(currency_code,reference_rate,configured_rate,adjustment_percent,
    source,effective_at,created_by,change_reason,is_active)
  VALUES(v_code,p_reference_rate,p_configured_rate,v_adjust,p_source,COALESCE(p_effective_at,now()),
    auth.uid(),trim(p_reason),true) RETURNING id INTO v_id;
  UPDATE public.bl_currency_catalog SET rate_status='active',updated_at=now() WHERE currency_code=v_code;
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.exchange_rate.updated','currency',1,
    'Exchange rate updated',jsonb_build_object('currency',v_code,'reference_rate',p_reference_rate,
    'configured_rate',p_configured_rate,'adjustment_percent',v_adjust,'effective_at',p_effective_at,'reason',p_reason));
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_upsert_exchange_rate(text,numeric,numeric,text,timestamptz,text,boolean) TO authenticated;

CREATE OR REPLACE FUNCTION public.admin_set_withdrawal_minimum(
  p_country_code text,p_currency_code text,p_minimum numeric,p_payout_enabled boolean,p_reason text,p_finance_confirmation boolean
)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path=''
AS $$
BEGIN
  IF NOT public.bl_is_finance_admin() OR p_finance_confirmation IS NOT TRUE THEN
    RAISE EXCEPTION 'Finance administrator confirmation is required' USING ERRCODE='42501';
  END IF;
  IF p_minimum<=0 OR length(trim(COALESCE(p_reason,'')))<8 THEN RAISE EXCEPTION 'Valid minimum and reason required' USING ERRCODE='22023'; END IF;
  INSERT INTO public.bl_withdrawal_country_settings(country_code,currency_code,minimum_withdrawal,payout_enabled,updated_by,change_reason)
  VALUES(upper(p_country_code),upper(p_currency_code),p_minimum,p_payout_enabled,auth.uid(),trim(p_reason))
  ON CONFLICT(country_code) DO UPDATE SET currency_code=EXCLUDED.currency_code,
    minimum_withdrawal=EXCLUDED.minimum_withdrawal,payout_enabled=EXCLUDED.payout_enabled,
    updated_by=auth.uid(),change_reason=EXCLUDED.change_reason,updated_at=now();
  INSERT INTO public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  VALUES(auth.uid(),ARRAY['finance_admin'],'currency.withdrawal_minimum.updated','country',1,
    'Country withdrawal minimum updated',jsonb_build_object('country',upper(p_country_code),
    'currency',upper(p_currency_code),'minimum',p_minimum,'payout_enabled',p_payout_enabled,'reason',p_reason));
END;
$$;
REVOKE ALL ON FUNCTION public.admin_set_withdrawal_minimum(text,text,numeric,boolean,text,boolean) FROM PUBLIC,anon;
GRANT EXECUTE ON FUNCTION public.admin_set_withdrawal_minimum(text,text,numeric,boolean,text,boolean) TO authenticated;

COMMIT;
