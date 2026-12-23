import { createClient } from "npm:@supabase/supabase-js@2";
const URL=Deno.env.get("SUPABASE_URL")||"";
const SERVICE=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
const PAYSTACK=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
const admin=createClient(URL,SERVICE);
const cors={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"authorization, x-client-info, apikey, content-type, x-paystack-signature","Access-Control-Allow-Methods":"POST, OPTIONS"};
const json=(v:unknown,s=200)=>new Response(JSON.stringify(v),{status:s,headers:{...cors,"Content-Type":"application/json"}});
async function validSignature(raw:string,sig:string|null){if(!sig||!PAYSTACK)return false;const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(PAYSTACK),{name:"HMAC",hash:"SHA-512"},false,["sign"]);const mac=await crypto.subtle.sign("HMAC",key,new TextEncoder().encode(raw));const hex=Array.from(new Uint8Array(mac)).map(b=>b.toString(16).padStart(2,"0")).join("");return hex===sig;}
async function verifyTransaction(reference:string){const r=await fetch("https://api.paystack.co/transaction/verify/"+encodeURIComponent(reference),{headers:{Authorization:"Bearer "+PAYSTACK}});const d=await r.json();if(!r.ok||!d?.status||d?.data?.status!=="success")throw new Error("Paystack transaction is not verified as successful");return d.data;}
function paymentName(data:any){const c=data?.customer||{};const n=[c.first_name,c.last_name].filter(Boolean).join(" ").trim();return n||(data?.authorization?.account_name||data?.authorization?.sender_name||"").trim()||null;}
async function applyBadgeCharge(reference:string, expectedUser?:string, expectedOrder?:string){
  const tx=await verifyTransaction(reference);
  const meta=tx?.metadata||{};
  if(meta.type!=="badge_purchase"||!meta.order_id||!meta.user_id)throw new Error("This payment is not a BanterLore badge purchase");
  if(expectedUser&&String(meta.user_id)!==expectedUser)throw new Error("Payment does not belong to the signed-in user");
  if(expectedOrder&&String(meta.order_id)!==expectedOrder)throw new Error("Payment does not match the requested purchase");
  const {data:order,error}=await admin.from("badge_purchase_orders").select("id,user_id,plan,amount_kes,currency,status,renewal_channel").eq("id",meta.order_id).maybeSingle();
  if(error)throw error;
  if(!order||order.user_id!==meta.user_id)throw new Error("Badge order ownership mismatch");
  if(String(tx.reference)!==reference||String(tx.currency).toUpperCase()!=="KES"||Number(tx.amount)!==Math.round(Number(order.amount_kes)*100))throw new Error("Paystack amount, currency or reference does not match the badge order");
  if(order.status==="expired"||order.status==="failed"){
    const {error:restoreError}=await admin.from("badge_purchase_orders").update({
      status:"initialized",reserved_until:new Date(Date.now()+60*60*1000).toISOString(),updated_at:new Date().toISOString()
    }).eq("id",order.id);
    if(restoreError)throw restoreError;
  }
  const customer=tx.customer||{};
  const {data,error:rpcError}=await admin.rpc("badge_apply_verified_payment",{
    p_order_id:order.id,p_paystack_reference:reference,p_paystack_transaction_id:String(tx.id),
    p_customer_code:customer.customer_code||null,p_authorization_code:tx.authorization?.authorization_code||null,
    p_subscription_code:tx.subscription?.subscription_code||tx.subscription_code||null,
    p_payment_legal_name:paymentName(tx),p_renewal_channel:order.renewal_channel
  });
  if(rpcError)throw rpcError;
  if(data?.success!==true)throw new Error(data?.error||"Badge payment could not be applied");
  if(order.plan==="monthly"){
    const {data:subscription,error:subscriptionError}=await admin.from("badge_subscriptions").select("id").eq("order_id",order.id).maybeSingle();
    if(subscriptionError)throw subscriptionError;
    if(subscription){
      const subscriptionCode=String(tx.subscription?.subscription_code||tx.subscription_code||"");
      const pendingResult=subscriptionCode
        ? await admin.from("badge_pending_subscription_secrets").select("paystack_subscription_code,paystack_customer_code,paystack_email_token").eq("paystack_subscription_code",subscriptionCode).maybeSingle()
        : customer.customer_code
          ? await admin.from("badge_pending_subscription_secrets").select("paystack_subscription_code,paystack_customer_code,paystack_email_token").eq("paystack_customer_code",String(customer.customer_code)).maybeSingle()
          : {data:null,error:null};
      if(pendingResult.error)throw pendingResult.error;
      const pendingSecret=pendingResult.data;
      if(pendingSecret){
        const {error:linkError}=await admin.from("badge_subscriptions").update({
          paystack_subscription_code:pendingSecret.paystack_subscription_code,
          paystack_customer_code:pendingSecret.paystack_customer_code||customer.customer_code||null
        }).eq("id",subscription.id);
        if(linkError)throw linkError;
        const {error:secretError}=await admin.from("badge_subscription_secrets").upsert({
          subscription_id:subscription.id,paystack_email_token:pendingSecret.paystack_email_token
        },{onConflict:"subscription_id"});
        if(secretError)throw secretError;
        const {error:deleteError}=await admin.from("badge_pending_subscription_secrets").delete().eq("paystack_subscription_code",pendingSecret.paystack_subscription_code);
        if(deleteError)throw deleteError;
      }
      const {error:historyError}=await admin.from("badge_subscription_payments").upsert({
        subscription_id:subscription.id,user_id:order.user_id,order_id:order.id,
        paystack_reference:reference,paystack_transaction_id:String(tx.id),
        amount_kes:Number(tx.amount)/100,currency:"KES",status:"success",
        paid_at:tx.paid_at?new Date(tx.paid_at).toISOString():new Date().toISOString(),
        metadata:{source:"initial_badge_charge",renewal_channel:order.renewal_channel}
      },{onConflict:"paystack_reference",ignoreDuplicates:true});
      if(historyError)throw historyError;
    }
  }
  return {success:true,order_id:order.id,status:data.status,identity_status:data.identity_status};
}
async function handleSubscriptionEvent(event:string,data:any){
  const sub=data?.subscription||data||{};
  const code=String(sub.subscription_code||data?.subscription_code||"");
  if(!code)return {received:true,ignored:"missing_subscription_code"};
  if(event==="subscription.create"){
    const customerCode=String(sub.customer?.customer_code||data?.customer?.customer_code||"");
    const emailToken=String(sub.email_token||data?.email_token||"");
    const meta=sub.metadata||data?.metadata||{};
    let query=admin.from("badge_subscriptions").select("id,order_id,user_id").order("created_at",{ascending:false}).limit(1);
    if(meta.order_id)query=query.eq("order_id",String(meta.order_id));
    else if(customerCode)query=query.eq("paystack_customer_code",customerCode);
    else return {received:true,ignored:"subscription_without_order_reference"};
    const {data:rows,error:findError}=await query;
    if(findError)throw findError;
    const row=rows?.[0];
    if(!row)return {received:true,ignored:"subscription_order_not_found"};
    if(row){
      const {error:updateError}=await admin.from("badge_subscriptions").update({
        paystack_subscription_code:code,paystack_customer_code:customerCode||null,updated_at:new Date().toISOString()
      }).eq("id",row.id);
      if(updateError)throw updateError;
      if(emailToken){
        const {error:secretError}=await admin.from("badge_subscription_secrets").upsert({
          subscription_id:row.id,paystack_email_token:emailToken,updated_at:new Date().toISOString()
        },{onConflict:"subscription_id"});
        if(secretError)throw secretError;
      }
    }else if(emailToken){
      const {error:pendingError}=await admin.from("badge_pending_subscription_secrets").upsert({
        paystack_subscription_code:code,paystack_customer_code:customerCode||null,
        paystack_email_token:emailToken
      },{onConflict:"paystack_subscription_code"});
      if(pendingError)throw pendingError;
    }
    return {received:true,subscription_code:code,secret_stored:!!emailToken,subscription_row_found:!!row};
  }
  const periodEnd=data?.next_payment_date||sub?.next_payment_date||null;
  if(event==="invoice.payment_success"){
    const reference=String(data?.reference||data?.transaction?.reference||"");
    if(!reference)throw new Error("Paystack recurring invoice has no transaction reference");
    const tx=await verifyTransaction(reference);
    if(String(tx.status)!=="success")throw new Error("Recurring payment has not been verified as successful");
    const {data:result,error}=await admin.rpc("badge_apply_verified_subscription_payment",{
      p_subscription_code:code,p_paystack_reference:reference,
      p_paystack_transaction_id:String(tx.id),p_amount_subunits:Number(tx.amount),
      p_currency:String(tx.currency||"").toUpperCase(),
      p_period_end:periodEnd?new Date(periodEnd).toISOString():null
    });
    if(error)throw error;
    if(result?.success!==true)throw new Error(result?.error||"Recurring badge payment could not be applied");
    return result;
  }
  const {data:result,error}=await admin.rpc("badge_apply_subscription_event",{
    p_subscription_code:code,p_event:event,p_period_start:null,
    p_period_end:periodEnd?new Date(periodEnd).toISOString():null,
    p_transaction_reference:data?.reference||null
  });
  if(error)throw error;
  return result;
}
Deno.serve(async(req:Request)=>{
  if(req.method==="OPTIONS")return new Response("ok",{headers:cors});
  if(req.method!=="POST")return json({error:"Method not allowed"},405);
  if(!URL||!SERVICE||!PAYSTACK)return json({error:"Badge payment server configuration missing"},503);
  try{
    const raw=await req.text();
    let payload:any;try{payload=JSON.parse(raw);}catch{return json({error:"Invalid JSON"},400);}
    if(payload?.action==="verify_reference"){
      const auth=(req.headers.get("Authorization")||"").replace(/^Bearer\\s+/i,"").trim();
      if(!auth)return json({error:"Authentication required"},401);
      const {data:ud,error:ue}=await admin.auth.getUser(auth);
      if(ue||!ud.user)return json({error:"Invalid user session"},401);
      const reference=String(payload.reference||"").trim();
      if(!reference)return json({error:"Payment reference required"},400);
      return json(await applyBadgeCharge(reference,ud.user.id,String(payload.order_id||"")||undefined));
    }
    if(!await validSignature(raw,req.headers.get("x-paystack-signature")))return json({error:"Invalid Paystack signature"},401);
    const event=String(payload.event||"");
    const data=payload.data||{};
    if(event==="charge.success"){
      const meta=data.metadata||{};
      if(meta.type!=="badge_purchase")return json({received:true,ignored:"retired_or_non_badge_payment"});
      return json(await applyBadgeCharge(String(data.reference||"")));
    }
    if(event==="charge.failed"){
      const meta=data.metadata||{};
      if(meta.type!=="badge_purchase"||!meta.order_id)return json({received:true,ignored:"non_badge_charge"});
      const {error}=await admin.from("badge_purchase_orders").update({status:"failed",updated_at:new Date().toISOString()})
        .eq("id",String(meta.order_id)).eq("user_id",String(meta.user_id||""));
      if(error)throw error;
      return json({received:true,status:"failed",order_id:meta.order_id});
    }
    if(["subscription.create","invoice.payment_success","invoice.payment_failed","subscription.disable"].includes(event)){
      return json(await handleSubscriptionEvent(event,data));
    }
    return json({received:true,ignored:event||"unknown_event"});
  }catch(error){
    console.error("paystack-badge-webhook error:",error instanceof Error?error.message:"unknown");
    return json({error:error instanceof Error?error.message:"Badge payment processing failed"},400);
  }
});