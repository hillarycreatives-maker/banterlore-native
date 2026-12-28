import { createClient } from "npm:@supabase/supabase-js@2";
const URL=Deno.env.get("SUPABASE_URL")||"";
const SERVICE=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
const ANON=Deno.env.get("SUPABASE_ANON_KEY")||"";
const PAYSTACK=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
const admin=createClient(URL,SERVICE);
const cors={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"authorization, x-client-info, apikey, content-type, paystack-signature, x-paystack-signature","Access-Control-Allow-Methods":"POST, OPTIONS"};
const json=(v:unknown,s=200)=>new Response(JSON.stringify(v),{status:s,headers:{...cors,"Content-Type":"application/json"}});
async function validSignature(raw:string,sig:string|null){if(!sig||!PAYSTACK)return false;const normalized=sig.trim().toLowerCase();if(!/^[a-f0-9]{128}$/.test(normalized))return false;const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(PAYSTACK),{name:"HMAC",hash:"SHA-512"},false,["verify"]);const bytes=new Uint8Array(normalized.match(/.{2}/g)!.map(x=>parseInt(x,16)));return crypto.subtle.verify("HMAC",key,bytes,new TextEncoder().encode(raw));}
async function verifyTransaction(reference:string){const r=await fetch("https://api.paystack.co/transaction/verify/"+encodeURIComponent(reference),{headers:{Authorization:"Bearer "+PAYSTACK}});const d=await r.json();if(!r.ok||!d?.status||d?.data?.status!=="success")throw new Error("Paystack transaction is not verified as successful");return d.data;}
function paymentName(data:any){const c=data?.customer||{};const n=[c.first_name,c.last_name].filter(Boolean).join(" ").trim();return n||(data?.authorization?.account_name||data?.authorization?.sender_name||"").trim()||null;}
async function syncRefundOrder(order:any,transactionId:string,status:string){
  if(!order?.id)return;
  const {data:current,error:readError}=await admin.from("badge_purchase_orders")
    .select("status,paystack_transaction_id").eq("id",order.id).maybeSingle();
  if(readError)throw readError;
  if(!current)return;
  const sameCharge=String(current.paystack_transaction_id||"")===transactionId;
  const firstUnappliedCharge=!current.paystack_transaction_id&&["pending","initialized","refunded"].includes(String(current.status));
  if(!sameCharge&&!firstUnappliedCharge)return;
  const orderStatus=status==="success"?"refunded":status==="failed"?"refund_failed":"refund_pending";
  const {error:updateError}=await admin.from("badge_purchase_orders")
    .update({status:orderStatus,updated_at:new Date().toISOString()}).eq("id",order.id);
  if(updateError)throw updateError;
}

async function refundBadgePayment(tx:any,order:any,reason:string){
  const transactionId=String(tx?.id||"");
  if(!transactionId)throw new Error("Cannot refund a payment without a verified Paystack transaction ID");
  const {data:existing,error:existingError}=await admin.from("badge_refund_records")
    .select("id,status,paystack_refund_reference").eq("paystack_transaction_id",transactionId).maybeSingle();
  if(existingError)throw existingError;
  if(existing?.status==="success"||existing?.status==="pending"||existing?.status==="failed"){
    await syncRefundOrder(order,transactionId,existing.status);
    return {status:existing.status,refund_reference:existing.paystack_refund_reference};
  }
  const record={
    order_id:order?.id||null,user_id:order?.user_id||tx?.metadata?.user_id||null,
    paystack_transaction_id:transactionId,paystack_reference:String(tx.reference||""),
    amount_kes:Number(tx.amount||0)/100,currency:String(tx.currency||"KES").toUpperCase(),
    reason:String(reason||"Badge purchase could not be fulfilled").slice(0,500),
    status:"pending",updated_at:new Date().toISOString()
  };
  const {error:upsertError}=await admin.from("badge_refund_records").upsert(record,{onConflict:"paystack_transaction_id"});
  if(upsertError)throw upsertError;
  const response=await fetch("https://api.paystack.co/refund",{
    method:"POST",
    headers:{Authorization:"Bearer "+PAYSTACK,"Content-Type":"application/json"},
    body:JSON.stringify({transaction:transactionId,reason:record.reason})
  });
  const payload=await response.json().catch(()=>({}));
  const alreadyRefunded=/already.*refund|refund.*already/i.test(String(payload?.message||""));
  if((!response.ok||payload?.status!==true)&&!alreadyRefunded){
    await admin.from("badge_refund_records").update({
      status:"failed",response:payload||{},updated_at:new Date().toISOString()
    }).eq("paystack_transaction_id",transactionId);
    return {status:"failed",refund_reference:null};
  }
  const providerStatus=String(payload?.data?.status||"pending").toLowerCase();
  const ledgerStatus=providerStatus==="processed"?"success":providerStatus==="failed"?"failed":"pending";
  const refundReference=String(payload?.data?.refund_reference||payload?.data?.id||"")||null;
  const {error:updateError}=await admin.from("badge_refund_records").update({
    status:ledgerStatus,paystack_refund_reference:refundReference,
    response:payload||{already_refunded:true},updated_at:new Date().toISOString()
  }).eq("paystack_transaction_id",transactionId);
  if(updateError)throw updateError;
  await syncRefundOrder(order,transactionId,ledgerStatus);
  return {status:ledgerStatus,refund_reference:refundReference};
}
async function applyBadgeCharge(reference:string, expectedUser?:string, expectedOrder?:string){
  const tx=await verifyTransaction(reference);
  const meta=tx?.metadata||{};
  if(meta.type!=="badge_purchase"||!meta.order_id||!meta.user_id)throw new Error("This payment is not a BanterLore badge purchase");
  if(expectedUser&&String(meta.user_id)!==expectedUser)throw new Error("Payment does not belong to the signed-in user");
  if(expectedOrder&&String(meta.order_id)!==expectedOrder)throw new Error("Payment does not match the requested purchase");
  const {data:order,error}=await admin.from("badge_purchase_orders").select("id,user_id,plan,amount_kes,currency,status,renewal_channel,paystack_transaction_id").eq("id",meta.order_id).maybeSingle();
  if(error)throw error;
  if(!order||order.user_id!==meta.user_id){
    // Metadata has already been bound to the authenticated user (when present). Refund a
    // verified charge whose order is missing or mismatched without touching another user's order.
    const refund=await refundBadgePayment(tx,null,"The paid badge order could not be found or matched to its owner");
    return {success:true,status:refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending",refund_status:refund.status,refund_reference:refund.refund_reference};
  }
  if(["paid_pending_identity","active"].includes(order.status)
    && String(order.paystack_transaction_id||"")!==String(tx.id)){
    const refund=await refundBadgePayment(tx,order,"A second successful Paystack charge was received for an already-paid badge order");
    return {success:true,status:refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending",refund_status:refund.status,refund_reference:refund.refund_reference,reason:"Duplicate badge payment"};
  }
  if(String(tx.reference)!==reference||String(tx.currency).toUpperCase()!=="KES"||Number(tx.amount)!==Math.round(Number(order.amount_kes)*100)){
    const refund=await refundBadgePayment(tx,order,"Verified Paystack amount, currency or reference did not match the badge purchase order");
    return {success:true,status:refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending",refund_status:refund.status,refund_reference:refund.refund_reference};
  }
  if(order.status==="refunded"){
    const refund=await refundBadgePayment(tx,order,"Permanent badge inventory was exhausted or the purchase was previously marked for refund");
    return {success:true,status:refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending",refund_status:refund.status,refund_reference:refund.refund_reference};
  }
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
  if(data?.success!==true){
    const refund=await refundBadgePayment(tx,order,data?.error||"Badge payment could not be applied");
    return {success:true,status:refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending",refund_status:refund.status,refund_reference:refund.refund_reference,reason:data?.error||"Badge payment could not be applied"};
  }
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
async function adminRejectIdentity(req:Request,body:any){
  const auth=(req.headers.get("Authorization")||"").replace(/^Bearer\s+/i,"").trim();
  if(!auth)throw new Error("Authentication required");
  const {data:ud,error:ue}=await admin.auth.getUser(auth);
  if(ue||!ud.user)throw new Error("Invalid admin session");
  const userClient=createClient(URL,ANON,{global:{headers:{Authorization:"Bearer "+auth}}});
  const {data:isAdmin,error:adminError}=await userClient.rpc("is_platform_admin");
  if(adminError||isAdmin!==true)throw new Error("Platform admin privileges required");
  const applicationId=String(body.application_id||"").trim();
  const reason=String(body.reason||"Identity application rejected by administrator").trim().slice(0,500);
  if(!applicationId)throw new Error("Identity application ID is required");
  const {data:application,error:applicationError}=await admin.from("badge_identity_applications")
    .select("id,user_id,status").eq("id",applicationId).maybeSingle();
  if(applicationError)throw applicationError;
  if(!application)throw new Error("Identity application not found");
  if(!["pending","under_review"].includes(String(application.status))){
    throw new Error("Only pending identity applications can be rejected and refunded");
  }
  const {data:order,error:orderError}=await admin.from("badge_purchase_orders")
    .select("id,user_id,plan,amount_kes,currency,status,paystack_reference,paystack_transaction_id")
    .eq("user_id",application.user_id)
    .in("status",["paid_pending_identity","refund_pending","refund_failed","refunded"])
    .order("paid_at",{ascending:false}).limit(1).maybeSingle();
  if(orderError)throw orderError;
  let refundStatus="not_required";
  let refundReference:string|null=null;
  if(order){
    if(!order.paystack_reference)throw new Error("Paid badge order has no Paystack reference; manual refund review is required");
    const tx=await verifyTransaction(String(order.paystack_reference));
    const meta=tx?.metadata||{};
    if(meta.type!=="badge_purchase"||String(meta.order_id)!==String(order.id)||String(meta.user_id)!==String(order.user_id))
      throw new Error("Verified Paystack transaction does not match the badge purchase order");
    if(String(tx.currency).toUpperCase()!=="KES"||Number(tx.amount)!==Math.round(Number(order.amount_kes)*100))
      throw new Error("Verified Paystack amount or currency does not match the badge purchase order");
    const refund=await refundBadgePayment(tx,order,reason);
    refundStatus=refund.status;
    refundReference=refund.refund_reference||null;
    const orderStatus=refund.status==="success"?"refunded":refund.status==="failed"?"refund_failed":"refund_pending";
    const {error:updateOrderError}=await admin.from("badge_purchase_orders")
      .update({status:orderStatus,updated_at:new Date().toISOString()}).eq("id",order.id);
    if(updateOrderError)throw updateOrderError;
  }
  const {data:review,error:reviewError}=await userClient.rpc("badge_admin_review_identity",{
    p_application_id:applicationId,p_decision:"rejected",p_notes:reason
  });
  if(reviewError)throw reviewError;
  return {success:true,application_id:applicationId,status:"rejected",refund_status:refundStatus,refund_reference:refundReference};
}

async function applyRefundEvent(event:string,data:any){
  const transactionReference=String(data?.transaction_reference||data?.transaction?.reference||"").trim();
  if(!transactionReference)return {received:true,ignored:"refund_event_without_transaction_reference"};
  const nextStatus=event==="refund.processed"?"success":
    (event==="refund.failed"||event==="refund.needs-attention")?"failed":"pending";
  const {data:record,error}=await admin.from("badge_refund_records")
    .select("id,order_id,paystack_transaction_id").eq("paystack_reference",transactionReference).maybeSingle();
  if(error)throw error;
  if(!record)return {received:true,ignored:"refund_ledger_record_not_found"};
  const refundReference=String(data?.refund_reference||data?.id||"")||null;
  const {error:updateError}=await admin.from("badge_refund_records").update({
    status:nextStatus,paystack_refund_reference:refundReference||undefined,
    response:data||{},updated_at:new Date().toISOString()
  }).eq("id",record.id);
  if(updateError)throw updateError;
  if(record.order_id){
    // Also lock out retries for a first charge that failed amount or entitlement validation,
    // while never changing the original order for a separately refunded duplicate charge.
    await syncRefundOrder({id:record.order_id},String(record.paystack_transaction_id||""),nextStatus);
  }
  return {received:true,refund_status:nextStatus,transaction_reference:transactionReference};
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
    if(payload?.action==="admin_reject_and_refund"){
      return json(await adminRejectIdentity(req,payload));
    }
    if(payload?.action==="verify_reference"){
      const auth=(req.headers.get("Authorization")||"").replace(/^Bearer\s+/i,"").trim();
      if(!auth)return json({error:"Authentication required"},401);
      const {data:ud,error:ue}=await admin.auth.getUser(auth);
      if(ue||!ud.user)return json({error:"Invalid user session"},401);
      const reference=String(payload.reference||"").trim();
      if(!reference)return json({error:"Payment reference required"},400);
      return json(await applyBadgeCharge(reference,ud.user.id,String(payload.order_id||"")||undefined));
    }
    if(!await validSignature(raw,req.headers.get("paystack-signature")||req.headers.get("x-paystack-signature")))return json({error:"Invalid Paystack signature"},401);
    const event=String(payload.event||"");
    const data=payload.data||{};
    if(["refund.pending","refund.processing","refund.processed","refund.failed","refund.needs-attention"].includes(event)){
      return json(await applyRefundEvent(event,data));
    }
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