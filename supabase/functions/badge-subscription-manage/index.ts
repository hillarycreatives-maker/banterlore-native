import { createClient } from "npm:@supabase/supabase-js@2";
const URL=Deno.env.get("SUPABASE_URL")||"";
const ANON=Deno.env.get("SUPABASE_ANON_KEY")||"";
const SERVICE=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
const PAYSTACK=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
const admin=createClient(URL,SERVICE);
const cors={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"authorization, x-client-info, apikey, content-type","Access-Control-Allow-Methods":"POST, OPTIONS"};
const json=(v:unknown,s=200)=>new Response(JSON.stringify(v),{status:s,headers:{...cors,"Content-Type":"application/json"}});
Deno.serve(async(req:Request)=>{
 if(req.method==="OPTIONS")return new Response("ok",{headers:cors});
 if(req.method!=="POST")return json({error:"Method not allowed"},405);
 if(!URL||!ANON||!SERVICE||!PAYSTACK)return json({error:"Subscription management is not configured"},503);
 try{
  const auth=(req.headers.get("Authorization")||"").replace(/^Bearer\\s+/i,"").trim();
  if(!auth)return json({error:"Authentication required"},401);
  const {data:ud,error:ue}=await admin.auth.getUser(auth);
  if(ue||!ud.user)return json({error:"Invalid user session"},401);
  const user=ud.user;
  const body=await req.json().catch(()=>({}));
  if(String(body.action||"")!=="cancel")return json({error:"Unsupported subscription action"},400);
  const {data:sub,error:se}=await admin.from("badge_subscriptions").select("id,user_id,paystack_subscription_code,status,renewal_channel,current_period_end,cancel_at_period_end").eq("user_id",user.id).in("status",["active","past_due"]).eq("renewal_channel","card").order("created_at",{ascending:false}).limit(1).maybeSingle();
  if(se)throw se;
  if(!sub)return json({error:"No active auto-renewing monthly subscription was found"},404);
  if(sub.cancel_at_period_end)return json({success:true,message:"Automatic renewal is already cancelled. Your badge remains active until the current paid period ends.",expires_at:sub.current_period_end});
  if(!sub.paystack_subscription_code)return json({error:"Paystack subscription reference is not available yet"},409);
  const {data:secret,error:secretError}=await admin.from("badge_subscription_secrets").select("paystack_email_token").eq("subscription_id",sub.id).maybeSingle();
  if(secretError)throw secretError;
  if(!secret?.paystack_email_token)return json({error:"Paystack cancellation token is not available. Contact support to cancel renewal."},409);
  const response=await fetch("https://api.paystack.co/subscription/disable",{
    method:"POST",headers:{Authorization:"Bearer "+PAYSTACK,"Content-Type":"application/json"},
    body:JSON.stringify({code:sub.paystack_subscription_code,token:secret.paystack_email_token})
  });
  const result=await response.json();
  if(!response.ok||!result?.status)throw new Error(result?.message||"Paystack could not cancel the subscription");
  const {error:updateError}=await admin.from("badge_subscriptions").update({status:"cancelled",cancel_at_period_end:true,updated_at:new Date().toISOString()}).eq("id",sub.id);
  if(updateError)throw updateError;
  await admin.from("badge_admin_audit").insert({actor_user_id:user.id,target_user_id:user.id,action:"user_cancelled_monthly_subscription",entity_type:"badge_subscription",entity_id:sub.id,details:{current_period_end:sub.current_period_end}});
  return json({success:true,message:"Automatic renewal has been cancelled. Your verification badge remains active until the end of the paid period.",expires_at:sub.current_period_end});
 }catch(error){
  console.error("badge-subscription-manage:",error instanceof Error?error.message:"unknown");
  return json({error:error instanceof Error?error.message:"Subscription cancellation failed"},400);
 }
});