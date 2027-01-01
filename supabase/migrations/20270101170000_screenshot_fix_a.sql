-- Screenshot fix A (2027-01-01): currency names, Invite & Win target, monetization criteria.
-- Root causes verified read-only on live Supabase yjninmwqalgwkqbqythw:
--  1. bl_currency_catalog.currency_name was seeded with the code itself
--     (AFN/AFN, KES/KES, ... all 156 rows) and bl_country_currency had no
--     country_name at all; admin_get_currency_configuration also omitted
--     currency_name, so clients could only render abbreviations (AFN·AFN).
--  5. Live campaign is already KSh 50,000 / 5 referrals (draft), but
--     invite_win_get_dashboard hardcoded the target 5 in rank/qualified.
--  6. No monetization_criteria table exists; the admin page and Dashboard
--     read it, got nothing, and showed stale defaults (1,000 followers /
--     10 subscribers / 5,000 views / 100 watch hours). The real backend
--     criteria (badge_get_standard_monetization_metrics) are 100,000 organic
--     views in 90 days + 5,000 lifetime followers + 50 subscribers in 90
--     days, or the permanent-verification pathway (30-day wait).
-- Idempotent; safe to re-run. Names below are ISO/ICU English display names
-- for every live country (251) and catalog currency (156) code.

begin;

-- ---------- 1. Real country + currency names ----------
alter table public.bl_country_currency add column if not exists country_name text;

update public.bl_country_currency cc set country_name = v.name
from (values
    ('AD','Andorra'),
    ('AE','United Arab Emirates'),
    ('AF','Afghanistan'),
    ('AG','Antigua & Barbuda'),
    ('AI','Anguilla'),
    ('AL','Albania'),
    ('AM','Armenia'),
    ('AN','Curaçao'),
    ('AO','Angola'),
    ('AQ','Antarctica'),
    ('AR','Argentina'),
    ('AS','American Samoa'),
    ('AT','Austria'),
    ('AU','Australia'),
    ('AW','Aruba'),
    ('AX','Åland Islands'),
    ('AZ','Azerbaijan'),
    ('BA','Bosnia & Herzegovina'),
    ('BB','Barbados'),
    ('BD','Bangladesh'),
    ('BE','Belgium'),
    ('BF','Burkina Faso'),
    ('BG','Bulgaria'),
    ('BH','Bahrain'),
    ('BI','Burundi'),
    ('BJ','Benin'),
    ('BL','St. Barthélemy'),
    ('BM','Bermuda'),
    ('BN','Brunei'),
    ('BO','Bolivia'),
    ('BQ','Caribbean Netherlands'),
    ('BR','Brazil'),
    ('BS','Bahamas'),
    ('BT','Bhutan'),
    ('BV','Bouvet Island'),
    ('BW','Botswana'),
    ('BY','Belarus'),
    ('BZ','Belize'),
    ('CA','Canada'),
    ('CC','Cocos (Keeling) Islands'),
    ('CD','Congo - Kinshasa'),
    ('CF','Central African Republic'),
    ('CG','Congo - Brazzaville'),
    ('CH','Switzerland'),
    ('CI','Côte d’Ivoire'),
    ('CK','Cook Islands'),
    ('CL','Chile'),
    ('CM','Cameroon'),
    ('CN','China'),
    ('CO','Colombia'),
    ('CR','Costa Rica'),
    ('CU','Cuba'),
    ('CV','Cape Verde'),
    ('CW','Curaçao'),
    ('CX','Christmas Island'),
    ('CY','Cyprus'),
    ('CZ','Czechia'),
    ('DE','Germany'),
    ('DJ','Djibouti'),
    ('DK','Denmark'),
    ('DM','Dominica'),
    ('DO','Dominican Republic'),
    ('DZ','Algeria'),
    ('EC','Ecuador'),
    ('EE','Estonia'),
    ('EG','Egypt'),
    ('EH','Western Sahara'),
    ('ER','Eritrea'),
    ('ES','Spain'),
    ('ET','Ethiopia'),
    ('FI','Finland'),
    ('FJ','Fiji'),
    ('FK','Falkland Islands'),
    ('FM','Micronesia'),
    ('FO','Faroe Islands'),
    ('FR','France'),
    ('GA','Gabon'),
    ('GB','United Kingdom'),
    ('GD','Grenada'),
    ('GE','Georgia'),
    ('GF','French Guiana'),
    ('GG','Guernsey'),
    ('GH','Ghana'),
    ('GI','Gibraltar'),
    ('GL','Greenland'),
    ('GM','Gambia'),
    ('GN','Guinea'),
    ('GP','Guadeloupe'),
    ('GQ','Equatorial Guinea'),
    ('GR','Greece'),
    ('GS','South Georgia & South Sandwich Islands'),
    ('GT','Guatemala'),
    ('GU','Guam'),
    ('GW','Guinea-Bissau'),
    ('GY','Guyana'),
    ('HK','Hong Kong SAR China'),
    ('HM','Heard & McDonald Islands'),
    ('HN','Honduras'),
    ('HR','Croatia'),
    ('HT','Haiti'),
    ('HU','Hungary'),
    ('ID','Indonesia'),
    ('IE','Ireland'),
    ('IL','Israel'),
    ('IM','Isle of Man'),
    ('IN','India'),
    ('IO','British Indian Ocean Territory'),
    ('IQ','Iraq'),
    ('IR','Iran'),
    ('IS','Iceland'),
    ('IT','Italy'),
    ('JE','Jersey'),
    ('JM','Jamaica'),
    ('JO','Jordan'),
    ('JP','Japan'),
    ('KE','Kenya'),
    ('KG','Kyrgyzstan'),
    ('KH','Cambodia'),
    ('KI','Kiribati'),
    ('KM','Comoros'),
    ('KN','St. Kitts & Nevis'),
    ('KP','North Korea'),
    ('KR','South Korea'),
    ('KW','Kuwait'),
    ('KY','Cayman Islands'),
    ('KZ','Kazakhstan'),
    ('LA','Laos'),
    ('LB','Lebanon'),
    ('LC','St. Lucia'),
    ('LI','Liechtenstein'),
    ('LK','Sri Lanka'),
    ('LR','Liberia'),
    ('LS','Lesotho'),
    ('LT','Lithuania'),
    ('LU','Luxembourg'),
    ('LV','Latvia'),
    ('LY','Libya'),
    ('MA','Morocco'),
    ('MC','Monaco'),
    ('MD','Moldova'),
    ('ME','Montenegro'),
    ('MF','St. Martin'),
    ('MG','Madagascar'),
    ('MH','Marshall Islands'),
    ('MK','North Macedonia'),
    ('ML','Mali'),
    ('MM','Myanmar (Burma)'),
    ('MN','Mongolia'),
    ('MO','Macao SAR China'),
    ('MP','Northern Mariana Islands'),
    ('MQ','Martinique'),
    ('MR','Mauritania'),
    ('MS','Montserrat'),
    ('MT','Malta'),
    ('MU','Mauritius'),
    ('MV','Maldives'),
    ('MW','Malawi'),
    ('MX','Mexico'),
    ('MY','Malaysia'),
    ('MZ','Mozambique'),
    ('NA','Namibia'),
    ('NC','New Caledonia'),
    ('NE','Niger'),
    ('NF','Norfolk Island'),
    ('NG','Nigeria'),
    ('NI','Nicaragua'),
    ('NL','Netherlands'),
    ('NO','Norway'),
    ('NP','Nepal'),
    ('NR','Nauru'),
    ('NU','Niue'),
    ('NZ','New Zealand'),
    ('OM','Oman'),
    ('PA','Panama'),
    ('PE','Peru'),
    ('PF','French Polynesia'),
    ('PG','Papua New Guinea'),
    ('PH','Philippines'),
    ('PK','Pakistan'),
    ('PL','Poland'),
    ('PM','St. Pierre & Miquelon'),
    ('PN','Pitcairn Islands'),
    ('PR','Puerto Rico'),
    ('PS','Palestinian Territories'),
    ('PT','Portugal'),
    ('PW','Palau'),
    ('PY','Paraguay'),
    ('QA','Qatar'),
    ('RE','Réunion'),
    ('RO','Romania'),
    ('RS','Serbia'),
    ('RU','Russia'),
    ('RW','Rwanda'),
    ('SA','Saudi Arabia'),
    ('SB','Solomon Islands'),
    ('SC','Seychelles'),
    ('SD','Sudan'),
    ('SE','Sweden'),
    ('SG','Singapore'),
    ('SH','St. Helena'),
    ('SI','Slovenia'),
    ('SJ','Svalbard & Jan Mayen'),
    ('SK','Slovakia'),
    ('SL','Sierra Leone'),
    ('SM','San Marino'),
    ('SN','Senegal'),
    ('SO','Somalia'),
    ('SR','Suriname'),
    ('SS','South Sudan'),
    ('ST','São Tomé & Príncipe'),
    ('SV','El Salvador'),
    ('SX','Sint Maarten'),
    ('SY','Syria'),
    ('SZ','Eswatini'),
    ('TC','Turks & Caicos Islands'),
    ('TD','Chad'),
    ('TF','French Southern Territories'),
    ('TG','Togo'),
    ('TH','Thailand'),
    ('TJ','Tajikistan'),
    ('TK','Tokelau'),
    ('TL','Timor-Leste'),
    ('TM','Turkmenistan'),
    ('TN','Tunisia'),
    ('TO','Tonga'),
    ('TR','Türkiye'),
    ('TT','Trinidad & Tobago'),
    ('TV','Tuvalu'),
    ('TW','Taiwan'),
    ('TZ','Tanzania'),
    ('UA','Ukraine'),
    ('UG','Uganda'),
    ('UM','U.S. Outlying Islands'),
    ('US','United States'),
    ('UY','Uruguay'),
    ('UZ','Uzbekistan'),
    ('VA','Vatican City'),
    ('VC','St. Vincent & Grenadines'),
    ('VE','Venezuela'),
    ('VG','British Virgin Islands'),
    ('VI','U.S. Virgin Islands'),
    ('VN','Vietnam'),
    ('VU','Vanuatu'),
    ('WF','Wallis & Futuna'),
    ('WS','Samoa'),
    ('XK','Kosovo'),
    ('YE','Yemen'),
    ('YT','Mayotte'),
    ('ZA','South Africa'),
    ('ZM','Zambia'),
    ('ZW','Zimbabwe')
) as v(code, name)
where cc.country_code = v.code
  and (cc.country_name is null or cc.country_name = cc.country_code);

-- Only repair rows still carrying the code as its "name"; an admin-renamed
-- currency keeps its name.
update public.bl_currency_catalog c set currency_name = v.name, updated_at = now()
from (values
    ('AED','United Arab Emirates Dirham'),
    ('AFN','Afghan Afghani'),
    ('ALL','Albanian Lek'),
    ('AMD','Armenian Dram'),
    ('ANG','Netherlands Antillean Guilder'),
    ('AOA','Angolan Kwanza'),
    ('ARS','Argentine Peso'),
    ('AUD','Australian Dollar'),
    ('AWG','Aruban Florin'),
    ('AZN','Azerbaijani Manat'),
    ('BAM','Bosnia-Herzegovina Convertible Mark'),
    ('BBD','Barbadian Dollar'),
    ('BDT','Bangladeshi Taka'),
    ('BGN','Bulgarian Lev'),
    ('BHD','Bahraini Dinar'),
    ('BIF','Burundian Franc'),
    ('BMD','Bermudan Dollar'),
    ('BND','Brunei Dollar'),
    ('BOB','Bolivian Boliviano'),
    ('BRL','Brazilian Real'),
    ('BSD','Bahamian Dollar'),
    ('BTN','Bhutanese Ngultrum'),
    ('BWP','Botswanan Pula'),
    ('BYN','Belarusian Ruble'),
    ('BZD','Belize Dollar'),
    ('CAD','Canadian Dollar'),
    ('CDF','Congolese Franc'),
    ('CHF','Swiss Franc'),
    ('CLF','Chilean Unit of Account (UF)'),
    ('CLP','Chilean Peso'),
    ('CNY','Chinese Yuan'),
    ('COP','Colombian Peso'),
    ('CRC','Costa Rican Colón'),
    ('CUP','Cuban Peso'),
    ('CVE','Cape Verdean Escudo'),
    ('CZK','Czech Koruna'),
    ('DJF','Djiboutian Franc'),
    ('DKK','Danish Krone'),
    ('DOP','Dominican Peso'),
    ('DZD','Algerian Dinar'),
    ('EGP','Egyptian Pound'),
    ('ERN','Eritrean Nakfa'),
    ('ETB','Ethiopian Birr'),
    ('EUR','Euro'),
    ('FJD','Fijian Dollar'),
    ('FKP','Falkland Islands Pound'),
    ('GBP','British Pound'),
    ('GEL','Georgian Lari'),
    ('GHS','Ghanaian Cedi'),
    ('GIP','Gibraltar Pound'),
    ('GMD','Gambian Dalasi'),
    ('GNF','Guinean Franc'),
    ('GTQ','Guatemalan Quetzal'),
    ('GYD','Guyanaese Dollar'),
    ('HKD','Hong Kong Dollar'),
    ('HNL','Honduran Lempira'),
    ('HTG','Haitian Gourde'),
    ('HUF','Hungarian Forint'),
    ('IDR','Indonesian Rupiah'),
    ('ILS','Israeli New Shekel'),
    ('INR','Indian Rupee'),
    ('IQD','Iraqi Dinar'),
    ('IRR','Iranian Rial'),
    ('ISK','Icelandic Króna'),
    ('JMD','Jamaican Dollar'),
    ('JOD','Jordanian Dinar'),
    ('JPY','Japanese Yen'),
    ('KES','Kenyan Shilling'),
    ('KGS','Kyrgyz Som'),
    ('KHR','Cambodian Riel'),
    ('KMF','Comorian Franc'),
    ('KPW','North Korean Won'),
    ('KRW','South Korean Won'),
    ('KWD','Kuwaiti Dinar'),
    ('KYD','Cayman Islands Dollar'),
    ('KZT','Kazakhstani Tenge'),
    ('LAK','Laotian Kip'),
    ('LBP','Lebanese Pound'),
    ('LKR','Sri Lankan Rupee'),
    ('LRD','Liberian Dollar'),
    ('LSL','Lesotho Loti'),
    ('LYD','Libyan Dinar'),
    ('MAD','Moroccan Dirham'),
    ('MDL','Moldovan Leu'),
    ('MGA','Malagasy Ariary'),
    ('MKD','Macedonian Denar'),
    ('MMK','Myanmar Kyat'),
    ('MNT','Mongolian Tugrik'),
    ('MOP','Macanese Pataca'),
    ('MRU','Mauritanian Ouguiya'),
    ('MUR','Mauritian Rupee'),
    ('MVR','Maldivian Rufiyaa'),
    ('MWK','Malawian Kwacha'),
    ('MXN','Mexican Peso'),
    ('MYR','Malaysian Ringgit'),
    ('MZN','Mozambican Metical'),
    ('NAD','Namibian Dollar'),
    ('NGN','Nigerian Naira'),
    ('NIO','Nicaraguan Córdoba'),
    ('NOK','Norwegian Krone'),
    ('NPR','Nepalese Rupee'),
    ('NZD','New Zealand Dollar'),
    ('OMR','Omani Rial'),
    ('PAB','Panamanian Balboa'),
    ('PEN','Peruvian Sol'),
    ('PGK','Papua New Guinean Kina'),
    ('PHP','Philippine Peso'),
    ('PKR','Pakistani Rupee'),
    ('PLN','Polish Zloty'),
    ('PYG','Paraguayan Guarani'),
    ('QAR','Qatari Riyal'),
    ('RON','Romanian Leu'),
    ('RSD','Serbian Dinar'),
    ('RUB','Russian Ruble'),
    ('RWF','Rwandan Franc'),
    ('SAR','Saudi Riyal'),
    ('SBD','Solomon Islands Dollar'),
    ('SCR','Seychellois Rupee'),
    ('SDG','Sudanese Pound'),
    ('SEK','Swedish Krona'),
    ('SGD','Singapore Dollar'),
    ('SHP','St. Helena Pound'),
    ('SLE','Sierra Leonean Leone'),
    ('SOS','Somali Shilling'),
    ('SRD','Surinamese Dollar'),
    ('SSP','South Sudanese Pound'),
    ('STN','São Tomé & Príncipe Dobra'),
    ('SYP','Syrian Pound'),
    ('SZL','Swazi Lilangeni'),
    ('THB','Thai Baht'),
    ('TJS','Tajikistani Somoni'),
    ('TMT','Turkmenistani Manat'),
    ('TND','Tunisian Dinar'),
    ('TOP','Tongan Paʻanga'),
    ('TRY','Turkish Lira'),
    ('TTD','Trinidad & Tobago Dollar'),
    ('TWD','New Taiwan Dollar'),
    ('TZS','Tanzanian Shilling'),
    ('UAH','Ukrainian Hryvnia'),
    ('UGX','Ugandan Shilling'),
    ('USD','US Dollar'),
    ('UYU','Uruguayan Peso'),
    ('UZS','Uzbekistani Som'),
    ('VES','Venezuelan Bolívar'),
    ('VND','Vietnamese Dong'),
    ('VUV','Vanuatu Vatu'),
    ('WST','Samoan Tala'),
    ('XAF','Central African CFA Franc'),
    ('XCD','East Caribbean Dollar'),
    ('XCG','Caribbean guilder'),
    ('XOF','West African CFA Franc'),
    ('XPF','CFP Franc'),
    ('YER','Yemeni Rial'),
    ('ZAR','South African Rand'),
    ('ZMW','Zambian Kwacha'),
    ('ZWG','Zimbabwean Gold')
) as v(code, name)
where c.currency_code = v.code
  and (c.currency_name is null or c.currency_name = c.currency_code);

-- Admin snapshot: same payload as live, plus currency_name / country_name,
-- and super admin (Hillary) allowed alongside finance admin.
create or replace function public.admin_get_currency_configuration()
 returns jsonb
 language plpgsql
 stable security definer
 set search_path to ''
as $function$
BEGIN
  IF NOT (public.bl_is_finance_admin() OR public.bl_is_super_admin()) THEN RAISE EXCEPTION 'Finance administrator privileges required' USING ERRCODE='42501'; END IF;
  RETURN jsonb_build_object(
    'currencies',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',c.currency_code,'currency_name',c.currency_name,'symbol',c.symbol,'active',c.is_active,'rate_status',c.rate_status,
      'reference_rate',r.reference_rate,'configured_rate',r.configured_rate,'adjustment_percent',r.adjustment_percent,
      'effective_at',r.effective_at,'source',r.source,'reason',r.change_reason,'updated_by',r.created_by)
      ORDER BY c.currency_name),'[]'::jsonb)
      FROM public.bl_currency_catalog c LEFT JOIN LATERAL
      (SELECT * FROM public.bl_exchange_rates x WHERE x.currency_code=c.currency_code AND x.is_active AND x.effective_at<=now()
       ORDER BY effective_at DESC LIMIT 1) r ON true),
    'rate_history',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'id',h.id,'currency_code',h.currency_code,'reference_rate',h.reference_rate,
      'configured_rate',h.configured_rate,'adjustment_percent',h.adjustment_percent,
      'source',h.source,'effective_at',h.effective_at,'created_at',h.created_at,
      'created_by',h.created_by,'change_reason',h.change_reason,'active',h.is_active)
      ORDER BY h.effective_at DESC),'[]'::jsonb) FROM public.bl_exchange_rates h),
    'withdrawal_minimums',(SELECT COALESCE(jsonb_agg(to_jsonb(w) ORDER BY country_code),'[]'::jsonb)
      FROM public.bl_withdrawal_country_settings w),
    'conversion_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.display_currency_code,'transaction_count',a.transaction_count,
      'last_conversion_at',a.last_conversion_at)),'[]'::jsonb)
      FROM (SELECT display_currency_code,count(*)::bigint transaction_count,max(created_at) last_conversion_at
        FROM public.creator_earnings_ledger GROUP BY display_currency_code) a),
    'withdrawal_activity',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'currency_code',a.currency_code,'request_count',a.request_count,'pending_amount',a.pending_amount,
      'last_request_at',a.last_request_at)),'[]'::jsonb)
      FROM (SELECT currency_code,count(*)::bigint request_count,
        COALESCE(sum(amount_local) FILTER(WHERE status IN ('pending','processing')),0) pending_amount,
        max(created_at) last_request_at FROM public.withdrawal_requests GROUP BY currency_code) a),
    'rates_requiring_review',(SELECT count(*) FROM public.bl_currency_catalog c
      WHERE c.is_active AND c.rate_status='requires_review'),
    'country_mappings',(SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'country_code',cc.country_code,'country_name',cc.country_name,
      'currency_code',cc.currency_code,'currency_name',cat.currency_name,
      'supported',cc.is_supported,
      'minimum_withdrawal',ws.minimum_withdrawal,'payout_enabled',ws.payout_enabled)
      ORDER BY cc.country_name),'[]'::jsonb)
      FROM public.bl_country_currency cc
      LEFT JOIN public.bl_currency_catalog cat ON cat.currency_code=cc.currency_code
      LEFT JOIN public.bl_withdrawal_country_settings ws
      ON ws.country_code=cc.country_code),
    'financial_policy',(SELECT to_jsonb(fp) FROM public.bl_financial_policy fp WHERE singleton=true),
    'supported_payout_countries',(SELECT count(*) FROM public.bl_withdrawal_country_settings WHERE payout_enabled)
  );
END;
$function$;

-- App display snapshot: countries now carry real names too (pickers/labels).
create or replace function public.get_currency_display_config(p_country_code text default null)
returns jsonb language sql stable security definer set search_path to 'public','pg_temp' as $$
  select jsonb_build_object(
    'version', extract(epoch from greatest(
        (select coalesce(max(updated_at), now()) from public.bl_currency_catalog),
        (select coalesce(max(effective_at), now()) from public.bl_exchange_rates where is_active and effective_at <= now()),
        (select coalesce(max(updated_at), now()) from public.platform_economy_settings)))::bigint,
    'base_currency', 'KES',
    'charge_currency', 'KES',
    'coin_to_ksh', (select coin_to_ksh from public.platform_economy_settings order by id limit 1),
    'kes_per_usd', (select configured_rate from public.bl_exchange_rates
                     where currency_code='KES' and is_active and effective_at <= now() order by effective_at desc limit 1),
    'country_code', upper(nullif(p_country_code,'')),
    'currency_code', coalesce(
        (select currency_code from public.bl_country_currency
          where country_code = upper(nullif(p_country_code,'')) and is_supported limit 1), 'KES'),
    'countries', (select coalesce(jsonb_agg(jsonb_build_object(
        'country_code', cc.country_code, 'country_name', cc.country_name,
        'name', cc.country_name,
        'currency_code', cc.currency_code, 'currency_name', cat.currency_name)
        order by cc.country_name), '[]'::jsonb)
        from public.bl_country_currency cc
        left join public.bl_currency_catalog cat on cat.currency_code = cc.currency_code
        where cc.is_supported),
    'currencies', (select coalesce(jsonb_agg(jsonb_build_object(
        'code', c.currency_code, 'name', c.currency_name, 'symbol', c.symbol,
        'minor_units', c.minor_units, 'rate_per_usd', r.configured_rate,
        'rate_status', c.rate_status) order by c.currency_name), '[]'::jsonb)
        from public.bl_currency_catalog c
        left join lateral (select configured_rate from public.bl_exchange_rates r
                            where r.currency_code = c.currency_code and r.is_active and r.effective_at <= now()
                            order by r.effective_at desc limit 1) r on true
        where c.is_active)
  );
$$;
revoke all on function public.get_currency_display_config(text) from public;
grant execute on function public.get_currency_display_config(text) to anon, authenticated;

-- ---------- 6. Monetization criteria: one server source of truth ----------
create table if not exists public.bl_monetization_criteria (
  singleton boolean primary key default true check (singleton),
  min_organic_views_90d bigint not null default 100000 check (min_organic_views_90d >= 0),
  min_lifetime_followers bigint not null default 5000 check (min_lifetime_followers >= 0),
  min_subscribers_90d integer not null default 50 check (min_subscribers_90d >= 0),
  permanent_wait_days integer not null default 30 check (permanent_wait_days between 0 and 365),
  updated_at timestamptz not null default now(),
  updated_by uuid
);
insert into public.bl_monetization_criteria (singleton) values (true)
on conflict (singleton) do nothing;
alter table public.bl_monetization_criteria enable row level security;
revoke all on table public.bl_monetization_criteria from anon, authenticated;

create or replace function public.get_monetization_criteria()
returns jsonb language sql stable security definer set search_path to '' as $$
  select jsonb_build_object(
    'min_organic_views_90d', c.min_organic_views_90d,
    'min_lifetime_followers', c.min_lifetime_followers,
    'min_subscribers_90d', c.min_subscribers_90d,
    'permanent_wait_days', c.permanent_wait_days,
    'updated_at', c.updated_at)
  from public.bl_monetization_criteria c where c.singleton;
$$;
revoke all on function public.get_monetization_criteria() from public;
grant execute on function public.get_monetization_criteria() to authenticated;

-- Super-admin only save; the app + eligibility read this same row.
create or replace function public.admin_update_monetization_criteria(
  p_min_organic_views_90d bigint,
  p_min_lifetime_followers bigint,
  p_min_subscribers_90d integer,
  p_permanent_wait_days integer,
  p_reason text default null)
returns jsonb language plpgsql security definer set search_path to '' as $$
begin
  perform public.bl_require_super_admin();
  if coalesce(p_min_organic_views_90d,-1) < 0
     or coalesce(p_min_lifetime_followers,-1) < 0
     or coalesce(p_min_subscribers_90d,-1) < 0
     or coalesce(p_permanent_wait_days,-1) not between 0 and 365 then
    raise exception 'Criteria must be non-negative (wait days 0-365)' using errcode='22023';
  end if;
  update public.bl_monetization_criteria set
    min_organic_views_90d = p_min_organic_views_90d,
    min_lifetime_followers = p_min_lifetime_followers,
    min_subscribers_90d = p_min_subscribers_90d,
    permanent_wait_days = p_permanent_wait_days,
    updated_at = now(), updated_by = auth.uid()
  where singleton;
  insert into public.admin_audit_logs(actor_id,actor_roles,action,target_type,target_count,title,metadata)
  values(auth.uid(),array['super_admin'],'monetization.criteria.updated','monetization_criteria',1,
    'Monetization criteria updated', jsonb_build_object(
      'min_organic_views_90d',p_min_organic_views_90d,
      'min_lifetime_followers',p_min_lifetime_followers,
      'min_subscribers_90d',p_min_subscribers_90d,
      'permanent_wait_days',p_permanent_wait_days,'reason',p_reason));
  return public.get_monetization_criteria();
end $$;
revoke all on function public.admin_update_monetization_criteria(bigint,bigint,integer,integer,text) from public;
grant execute on function public.admin_update_monetization_criteria(bigint,bigint,integer,integer,text) to authenticated;

-- Eligibility now reads the admin-controlled thresholds (defaults unchanged).
create or replace function public.badge_get_standard_monetization_metrics(p_user_id uuid)
 returns table(organic_views_90d bigint, lifetime_followers bigint, subscribers_30d bigint, subscribers_90d bigint, standard_eligible boolean)
 language plpgsql stable security definer set search_path to '' as $function$
BEGIN
  -- App Dashboard reads its own metrics; nobody else's (super admin excepted).
  IF auth.uid() IS NOT NULL AND p_user_id IS DISTINCT FROM auth.uid()
     AND NOT (public.bl_is_super_admin() OR public.bl_is_finance_admin()) THEN
    RAISE EXCEPTION 'Not authorized to inspect this creator monetization status'
      USING ERRCODE='42501';
  END IF;
  RETURN QUERY
  WITH criteria AS (
    SELECT coalesce((SELECT min_organic_views_90d FROM public.bl_monetization_criteria WHERE singleton),100000) AS min_views,
           coalesce((SELECT min_lifetime_followers FROM public.bl_monetization_criteria WHERE singleton),5000) AS min_followers,
           coalesce((SELECT min_subscribers_90d FROM public.bl_monetization_criteria WHERE singleton),50) AS min_subs
  ),
  owner_ids AS (
    SELECT p_user_id AS owner_id
    UNION
    SELECT p.id FROM public.profiles p WHERE p.user_id=p_user_id
  ),
  owned_content AS (
    SELECT up.id FROM public.user_posts up
    WHERE up.user_id IN (SELECT owner_id FROM owner_ids)
    UNION
    SELECT ps.id FROM public.posted_songs ps
    WHERE ps.user_id IN (SELECT owner_id FROM owner_ids)
  ),
  organic AS (
    SELECT COUNT(*) FILTER (
      WHERE pv.is_boosted IS FALSE
        AND pv.viewer_id IS NOT NULL
        AND pv.created_at>=now()-interval '90 days'
    )::bigint AS total
    FROM public.post_views pv
    WHERE pv.post_id IN (SELECT id FROM owned_content)
  ),
  followers AS (
    SELECT COUNT(*)::bigint AS total
    FROM public.follows f WHERE f.following_id IN (SELECT owner_id FROM owner_ids)
  ),
  subscribers AS (
    SELECT
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '30 days')::bigint AS total_30d,
      COUNT(*) FILTER (WHERE s.created_at>=now()-interval '90 days')::bigint AS total_90d
    FROM public.subscriptions s
    WHERE s.subscribed_to_id IN (SELECT owner_id FROM owner_ids)
  )
  SELECT o.total,f.total,s.total_30d,s.total_90d,
    (o.total>=c.min_views AND f.total>=c.min_followers AND s.total_90d>=c.min_subs)
  FROM organic o CROSS JOIN followers f CROSS JOIN subscribers s CROSS JOIN criteria c;
END;
$function$;
revoke all on function public.badge_get_standard_monetization_metrics(uuid) from public;
grant execute on function public.badge_get_standard_monetization_metrics(uuid) to authenticated, service_role;

-- Application error message reflects the current criteria, not hardcoded text.
create or replace function public.creator_submit_monetization_application(p_notes text default null::text)
 returns jsonb language plpgsql security definer set search_path to '' as $function$
DECLARE
  v_uid uuid:=auth.uid();
  v_ent public.creator_monetization_entitlements%ROWTYPE;
  v_metrics record;
  v_criteria record;
  v_id uuid;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_criteria FROM public.bl_monetization_criteria WHERE singleton;
  SELECT * INTO v_ent FROM public.creator_monetization_entitlements
  WHERE user_id=v_uid AND pathway='permanent_verification' AND status<>'revoked';
  IF FOUND THEN
    IF now()<v_ent.unlocks_at THEN
      RETURN jsonb_build_object('success',false,'pathway','permanent_verification','status','waiting',
        'unlocks_at',v_ent.unlocks_at,'error','Your guaranteed monetization access unlocks after the '
          || coalesce(v_criteria.permanent_wait_days,30) || '-day waiting period.');
    END IF;
    IF NOT public.creator_is_monetized(v_uid) THEN
      RETURN jsonb_build_object('success',false,'pathway','permanent_verification','status','security_hold',
        'error','Your account requires a security or legal review before monetization can activate.');
    END IF;
    RETURN jsonb_build_object('success',true,'pathway','permanent_verification','status','approved','monetization_unlocked',true);
  END IF;
  IF EXISTS(SELECT 1 FROM public.creator_monetization_applications
    WHERE user_id=v_uid AND status='approved' AND pathway='standard_eligibility') THEN
    RETURN jsonb_build_object('success',true,'pathway','standard_eligibility','status','approved','monetization_unlocked',true);
  END IF;
  SELECT * INTO v_metrics FROM public.badge_get_standard_monetization_metrics(v_uid);
  IF NOT COALESCE(v_metrics.standard_eligible,false) THEN
    RETURN jsonb_build_object('success',false,'error','Standard eligibility requires '
      || to_char(coalesce(v_criteria.min_organic_views_90d,100000),'FM999,999,999')
      || ' organic views in 90 days, '
      || to_char(coalesce(v_criteria.min_lifetime_followers,5000),'FM999,999,999')
      || ' lifetime followers and '
      || to_char(coalesce(v_criteria.min_subscribers_90d,50),'FM999,999,999')
      || ' subscribers in 90 days');
  END IF;
  INSERT INTO public.creator_monetization_applications(user_id,pathway,status,eligibility_snapshot,applicant_notes)
  VALUES(v_uid,'standard_eligibility','pending',
    jsonb_build_object('organic_views_90d',v_metrics.organic_views_90d,
      'lifetime_followers',v_metrics.lifetime_followers,
      'subscribers_30d',v_metrics.subscribers_30d,
      'subscribers_90d',v_metrics.subscribers_90d),
    NULLIF(trim(COALESCE(p_notes,'')),''))
  RETURNING id INTO v_id;
  RETURN jsonb_build_object('success',true,'application_id',v_id,'pathway','standard_eligibility','status','pending');
EXCEPTION WHEN unique_violation THEN
  RETURN jsonb_build_object('success',false,'error','You already have a monetization application awaiting review');
END;
$function$;

-- Permanent-verification wait comes from the same criteria row.
create or replace function public.bl_sync_permanent_monetization_entitlement(p_user_id uuid)
 returns void language plpgsql security definer set search_path to '' as $function$
DECLARE
  v_badge public.verification_badges%ROWTYPE;
  v_identity public.badge_identity_applications%ROWTYPE;
  v_order public.badge_purchase_orders%ROWTYPE;
  v_start timestamptz;
  v_wait_days integer;
BEGIN
  SELECT coalesce((SELECT permanent_wait_days FROM public.bl_monetization_criteria WHERE singleton),30)
    INTO v_wait_days;
  SELECT b.* INTO v_badge
  FROM public.verification_badges b
  JOIN public.badge_purchase_orders o ON o.id=b.purchase_order_id
  WHERE b.user_id=p_user_id AND b.entitlement_type='permanent'
    AND o.plan='permanent' AND o.status IN ('paid_pending_identity','active')
  ORDER BY b.granted_at DESC LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_order FROM public.badge_purchase_orders
  WHERE id=v_badge.purchase_order_id AND plan='permanent'
    AND status IN ('paid_pending_identity','active');
  IF NOT FOUND THEN RETURN; END IF;
  SELECT * INTO v_identity FROM public.badge_identity_applications a
  WHERE a.user_id=p_user_id AND a.requested_plan='permanent' AND a.status='approved'
    AND (a.payment_name_match IS TRUE OR a.payment_identity_verified_by_admin IS TRUE)
  ORDER BY a.reviewed_at DESC NULLS LAST LIMIT 1;
  IF NOT FOUND THEN RETURN; END IF;
  v_start:=GREATEST(
    COALESCE(v_badge.granted_at,now()),
    COALESCE(v_order.paid_at,v_badge.granted_at,now()),
    COALESCE(v_identity.reviewed_at,v_identity.submitted_at,now())
  );
  INSERT INTO public.creator_monetization_entitlements(user_id,pathway,starts_at,unlocks_at,status,source_badge_id,identity_application_id)
  VALUES(p_user_id,'permanent_verification',v_start,v_start+make_interval(days=>v_wait_days),'waiting',v_badge.id,v_identity.id)
  ON CONFLICT(user_id) DO UPDATE SET
    pathway='permanent_verification',starts_at=EXCLUDED.starts_at,unlocks_at=EXCLUDED.unlocks_at,
    source_badge_id=EXCLUDED.source_badge_id,identity_application_id=EXCLUDED.identity_application_id,
    status=CASE WHEN public.creator_monetization_entitlements.status='revoked' THEN 'revoked'
                WHEN now()>=EXCLUDED.unlocks_at THEN 'unlocked' ELSE 'waiting' END,
    unlocked_at=CASE WHEN now()>=EXCLUDED.unlocks_at THEN EXCLUDED.unlocks_at ELSE NULL END,
    updated_at=now();
END;
$function$;

-- ---------- 5. Invite & Win: app rank/qualified follow the campaign target ----------
CREATE OR REPLACE FUNCTION public.invite_win_get_dashboard()
 RETURNS jsonb
 LANGUAGE plpgsql
 STABLE SECURITY DEFINER
 SET search_path TO ''
AS $function$
DECLARE
  v_uid uuid := auth.uid();
  v_campaign public.invite_win_campaigns%ROWTYPE;
  v_count integer := 0;
  v_rank integer;
  v_top jsonb := '[]'::jsonb;
  v_winners jsonb := '[]'::jsonb;
BEGIN
  IF v_uid IS NULL THEN RAISE EXCEPTION 'Authentication required' USING ERRCODE='42501'; END IF;
  SELECT * INTO v_campaign FROM public.invite_win_campaigns
  WHERE status='published' AND now()>=starts_at AND now()<ends_at
  ORDER BY starts_at DESC LIMIT 1;
  IF NOT FOUND THEN
    SELECT * INTO v_campaign FROM public.invite_win_campaigns
    WHERE status IN ('published','paused','completed')
    ORDER BY starts_at DESC NULLS LAST LIMIT 1;
  END IF;
  IF v_campaign.id IS NULL THEN
    RETURN jsonb_build_object('campaign',null,'referral_count',0,'target_referrals',5,'rank',null,'qualified',false,'leaderboard','[]'::jsonb,'winners','[]'::jsonb);
  END IF;
  SELECT count(*) INTO v_count FROM public.invite_win_attributions
  WHERE campaign_id=v_campaign.id AND inviter_user_id=v_uid
    AND status='registered' AND credited_at IS NOT NULL;
  WITH counts AS (
    SELECT a.inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id=v_campaign.id AND a.status='registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id,c.referrals,rank() OVER(ORDER BY c.referrals DESC) competition_rank
    FROM counts c WHERE c.referrals>=v_campaign.referral_target
  )
  SELECT competition_rank INTO v_rank FROM ranked WHERE user_id=v_uid;
  WITH counts AS (
    SELECT a.inviter_user_id user_id,count(*)::integer referrals
    FROM public.invite_win_attributions a
    WHERE a.campaign_id=v_campaign.id AND a.status='registered' AND a.credited_at IS NOT NULL
    GROUP BY a.inviter_user_id
  ), ranked AS (
    SELECT c.user_id,c.referrals,rank() OVER(ORDER BY c.referrals DESC) competition_rank
    FROM counts c WHERE c.referrals>=v_campaign.referral_target
  )
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id',r.user_id,'username',p.username,
    'display_name',COALESCE(NULLIF(p.display_name,''),p.username,'BanterLore creator'),
    'avatar_url',p.avatar_url,'referrals',r.referrals,'rank',r.competition_rank
  ) ORDER BY r.competition_rank,r.user_id),'[]'::jsonb)
  INTO v_top
  FROM (SELECT * FROM ranked ORDER BY competition_rank,user_id LIMIT 100) r
  LEFT JOIN public.profiles p ON p.user_id=r.user_id;
  SELECT COALESCE(jsonb_agg(jsonb_build_object(
    'user_id',w.user_id,'rank',w.competition_rank,'referrals',w.referrals_count,
    'prize_kes',w.prize_amount_kes,'payout_status',w.payout_status
  ) ORDER BY w.competition_rank,w.user_id),'[]'::jsonb)
  INTO v_winners FROM public.invite_win_winners w
  WHERE w.campaign_id=v_campaign.id AND w.payout_status IN ('approved','paid');
  RETURN jsonb_build_object(
    'campaign',jsonb_build_object('id',v_campaign.id,'name',v_campaign.name,'status',v_campaign.status,
      'starts_at',v_campaign.starts_at,'ends_at',v_campaign.ends_at,'duration_days',v_campaign.duration_days,
      'referral_target',v_campaign.referral_target,'prize_pool_kes',v_campaign.prize_pool_kes,'prizes',v_campaign.prizes,
      'finalized_at',v_campaign.finalized_at),
    'referral_count',v_count,'target_referrals',v_campaign.referral_target,'qualified',v_count>=v_campaign.referral_target,'rank',v_rank,
    'leaderboard',v_top,'winners',v_winners
  );
END;
$function$;

commit;
