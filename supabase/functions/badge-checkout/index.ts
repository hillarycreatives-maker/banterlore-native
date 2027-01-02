import { createClient } from 'npm:@supabase/supabase-js@2';
const url=Deno.env.get('SUPABASE_URL')||''; const anon=Deno.env.get('SUPABASE_ANON_KEY')||''; const service=Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')||''; const secret=Deno.env.get('PAYSTACK_SECRET_KEY')||'';
const admin=createClient(url,service); const cors={ 'Access-Control-Allow-Origin':'*','Access-Control-Allow-Headers':'authorization, x-client-info, apikey, content-type','Access-Control-Allow-Methods':'POST, OPTIONS'}; const json=(v:unknown,s=200)=>new Response(JSON.stringify(v),{status:s,headers:{...cors,'Content-Type':'application/json'}});
async function ps(path:string,body:unknown){const r=await fetch('https://api.paystack.co'+path,{method:'POST',headers:{Authorization:'Bearer '+secret,'Content-Type':'application/json'},body:JSON.stringify(body)});const d=await r.json();if(!r.ok||!d.status)throw new Error(d.message||'Paystack request failed');return d.data;}
async function psVerify(reference:string){const r=await fetch('https://api.paystack.co/transaction/verify/'+encodeURIComponent(reference),{headers:{Authorization:'Bearer '+secret}});const d=await r.json().catch(()=>null);return r.ok&&d?.status?d.data:null;}
// Permanent is a one-time payment: M-Pesa (mobile_money) first, then card
// and bank transfer. Monthly card checkout creates a Paystack subscription
// plan, which needs a reusable card authorization, so it stays card-only
// (monthly M-Pesa is the separate mpesa_manual charge below).
const hostedChannels=(plan:string)=>plan==='permanent'?['mobile_money','card','bank_transfer']:['card'];
Deno.serve(async(req)=>{
 if(req.method==='OPTIONS')return new Response('ok',{headers:cors});
 if(req.method!=='POST')return json({error:'Method not allowed'},405);
 if(!url||!service||!secret)return json({error:'Checkout configuration missing'},503);
 try{
  const auth=(req.headers.get('Authorization')||'').replace(/^Bearer\s+/i,'').trim();
  const {data:ud,error:ue}=await admin.auth.getUser(auth);
  if(ue||!ud.user)return json({error:'Authentication required'},401);
  const user=ud.user;const uc=createClient(url,anon,{global:{headers:{Authorization:'Bearer '+auth}}});
  const b=await req.json();const plan=String(b.plan||'');const renewal=String(b.renewal_channel||'card');
  if(!['permanent','monthly'].includes(plan)||!['card','mpesa_manual'].includes(renewal))return json({error:'Invalid badge plan'},400);
  if(plan==='permanent'&&renewal==='card'&&b.phone)return json({error:'Phone is only used for M-Pesa checkout'},400);
  const {data:identityApplication,error:identityError}=await uc
   .from('badge_identity_applications')
   .select('id,status,requested_plan,payment_name_match')
   .eq('user_id',user.id).eq('requested_plan',plan)
   .order('submitted_at',{ascending:false}).limit(1).maybeSingle();
  if(identityError)throw identityError;
  if(!identityApplication||!['awaiting_payment','pending','approved'].includes(String(identityApplication.status)))
   return json({error:'Submit your identity details and documents for the selected plan before purchasing a badge.'},409);
  let pricing:any=null;
  if(plan==='permanent'){
   const {data,error}=await admin.from('badge_pricing_settings')
    .select('permanent_price_kes,permanent_enabled,permanent_inventory_limit').eq('id',true).maybeSingle();
   if(error)throw error;pricing=data;
   if(!pricing?.permanent_enabled||!pricing.permanent_price_kes)
    return json({error:'Permanent verification is currently unavailable'},409);
  }else{
   const {data,error}=await admin.from('badge_pricing_settings').select('monthly_price_kes,monthly_enabled,paystack_plan_code').eq('id',true).maybeSingle();
   if(error)throw error;pricing=data;
   if(!pricing?.monthly_enabled||!pricing.monthly_price_kes)return json({error:'Monthly verification pricing has not yet been configured'},409);
   if(renewal==='card'){
    let planOk=false;
    if(pricing.paystack_plan_code){
     try{const r=await fetch('https://api.paystack.co/plan/'+encodeURIComponent(pricing.paystack_plan_code),{headers:{Authorization:'Bearer '+secret}});
      const d=await r.json();
      planOk=!!(r.ok&&d.status&&Number(d.data?.amount)===Math.round(Number(pricing.monthly_price_kes)*100)&&String(d.data?.currency||'KES')==='KES');
     }catch{planOk=false;}
    }
    if(!planOk){
     const p=await ps('/plan',{name:'BanterLore Monthly Verification Badge',amount:Math.round(Number(pricing.monthly_price_kes)*100),interval:'monthly',currency:'KES',description:'Monthly BanterLore account verification entitlement'});
     const {error:save}=await admin.from('badge_pricing_settings').update({paystack_plan_code:p.plan_code,updated_at:new Date().toISOString()}).eq('id',true);
     if(save)throw save;pricing.paystack_plan_code=p.plan_code;
    }
   }
  }
  let phone='';
  if(renewal==='mpesa_manual'){
   phone=String(b.phone||'').replace(/[\s()-]/g,'');
   if(phone.startsWith('+'))phone=phone.slice(1);
   if(phone.startsWith('0'))phone='254'+phone.slice(1);
   if(!/^254(?:7|1)\d{8}$/.test(phone))return json({error:'Enter a valid Kenyan M-Pesa number, for example 0712345678 or +254712345678'},400);
  }
  if(plan==='permanent'&&renewal==='card'){
   // One-time transition: permanent checkouts initialized before M-Pesa was
   // enabled are card-only and would block/reuse for up to 24h. Expire the
   // user's unpaid card-only permanent order (verified not paid on
   // Paystack first) so this tap creates a fresh M-Pesa-capable checkout.
   const {data:stale}=await admin.from('badge_purchase_orders')
    .select('id,paystack_reference,metadata')
    .eq('user_id',user.id).eq('plan','permanent')
    .in('status',['pending','initialized']).gt('reserved_until',new Date().toISOString());
   for(const row of stale||[]){
    const chans=(row.metadata as any)?.channels;
    if(Array.isArray(chans)&&chans.includes('mobile_money'))continue;
    if(row.paystack_reference){
     const verified=await psVerify(String(row.paystack_reference));
     if(verified?.status==='success')continue;
    }
    await admin.from('badge_purchase_orders')
     .update({status:'expired',reserved_until:new Date().toISOString(),updated_at:new Date().toISOString()})
     .eq('id',row.id).eq('user_id',user.id).in('status',['pending','initialized']);
   }
  }
  const {data:o,error:oe}=await uc.rpc('badge_create_purchase_order',{p_plan:plan,p_renewal_channel:renewal});
  if(oe)throw oe;if(!o?.success)return json({error:o?.error||'Badge purchase is unavailable',code:o?.code||null},409);
  const amount=Number(o.amount_kes);if(!Number.isFinite(amount)||amount<=0)throw new Error('Invalid badge purchase amount');
  if(o.existing&&o.checkout_url&&renewal==='card')
   return json({success:true,existing:true,order_id:o.order_id,authorization_url:o.checkout_url,reference:o.paystack_reference||null,amount_kes:amount,currency:'KES',plan,renewal_channel:renewal});
  const channels=hostedChannels(plan);
  const metadata={type:'badge_purchase',order_id:o.order_id,user_id:user.id,plan,renewal_channel:renewal,expected_amount_kes:amount,channels};
  let payment:any;
  if(renewal==='mpesa_manual'){
   payment=await ps('/charge',{email:user.email||('member-'+user.id.slice(0,12)+'@banterlore.app'),amount:Math.round(amount*100),currency:'KES',mobile_money:{phone,provider:'mpesa'},metadata});
  }else{
   const tx:any={email:user.email||('member-'+user.id.slice(0,12)+'@banterlore.app'),amount:Math.round(amount*100),currency:'KES',channels,callback_url:'https://banterlore.app/profile?badge_payment=1',metadata};
   if(plan==='monthly')tx.plan=pricing.paystack_plan_code;
   payment=await ps('/transaction/initialize',tx);
  }
  const reference=String(payment.reference||'');if(!reference)throw new Error('Paystack did not return a payment reference');
  const {error:saveError}=await admin.from('badge_purchase_orders').update({status:'initialized',paystack_reference:reference,checkout_url:payment.authorization_url||null,metadata:{...metadata,display_text:payment.display_text||null},reserved_until:new Date(Date.now()+(renewal==='mpesa_manual'?10*60*1000:24*60*60*1000)).toISOString(),updated_at:new Date().toISOString()}).eq('id',o.order_id).eq('user_id',user.id);
  if(saveError)throw saveError;
  if(renewal==='mpesa_manual')return json({success:true,requires_action:true,display_text:payment.display_text||'Check your phone and approve the M-Pesa STK prompt.',reference,order_id:o.order_id,amount_kes:amount,currency:'KES',plan,renewal_channel:renewal,paystack_status:payment.status||'pay_offline'});
  return json({success:true,order_id:o.order_id,authorization_url:payment.authorization_url,reference,amount_kes:amount,currency:'KES',plan,renewal_channel:renewal,channels});
 }catch(e){console.error('badge-checkout',e instanceof Error?e.message:'unknown');return json({error:e instanceof Error?e.message:'Checkout failed'},400);}
});