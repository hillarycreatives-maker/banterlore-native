import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const hex=(bytes:Uint8Array)=>Array.from(bytes).map(b=>b.toString(16).padStart(2,"0")).join("");
const constantTimeEqual=(a:string,b:string)=>{if(a.length!==b.length)return false;let d=0;for(let i=0;i<a.length;i++)d|=a.charCodeAt(i)^b.charCodeAt(i);return d===0;};
const json=(body:Record<string,unknown>,status=200)=>new Response(JSON.stringify(body),{status,headers:{"Content-Type":"application/json","Cache-Control":"no-store"}});
Deno.serve(async(req:Request)=>{
  if(req.method!=="POST")return json({error:"Method not allowed"},405);
  const secret=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
  const url=Deno.env.get("SUPABASE_URL")||"";
  const serviceKey=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
  if(!secret||!url||!serviceKey)return json({error:"Payout webhook is not configured"},503);
  const raw=await req.text();
  const supplied=(req.headers.get("x-paystack-signature")||"").trim().toLowerCase();
  if(!/^[a-f0-9]{128}$/.test(supplied))return json({error:"Invalid Paystack signature"},401);
  const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(secret),{name:"HMAC",hash:"SHA-512"},false,["sign"]);
  const signature=hex(new Uint8Array(await crypto.subtle.sign("HMAC",key,new TextEncoder().encode(raw))));
  if(!constantTimeEqual(signature,supplied))return json({error:"Invalid Paystack signature"},401);
  let event:Record<string,unknown>;
  try{event=JSON.parse(raw);}catch{return json({error:"Invalid JSON"},400);}
  const eventName=String(event.event||"").toLowerCase();
  const data=(event.data||{}) as Record<string,unknown>;
  const statusByEvent:Record<string,string>={
    "transfer.success":"completed",
    "transfer.failed":"failed",
    "transfer.reversed":"reversed",
    "transfer.otp":"processing",
    "transfer.processing":"processing"
  };
  const status=statusByEvent[eventName];
  if(!status)return json({received:true,ignored:true});
  const reference=String(data.reference||"").trim();
  const providerEventId=String(data.id||"").trim()+"_"+eventName;
  if(!reference||!providerEventId)return json({error:"Transfer event is missing its reference or ID"},400);
  const admin=createClient(url,serviceKey,{auth:{persistSession:false,autoRefreshToken:false}});
  const {data:withdrawal,error:lookupError}=await admin.from("withdrawal_requests")
    .select("id,status").eq("provider_reference",reference).maybeSingle();
  if(lookupError)return json({error:"Could not reconcile payout reference"},500);
  if(!withdrawal)return json({received:true,unmatched_reference:true});
  const {data:result,error}=await admin.rpc("bl_apply_payout_provider_status",{
    p_withdrawal_id:withdrawal.id,
    p_provider_event_id:providerEventId,
    p_provider_reference:reference,
    p_new_status:status,
    p_event_payload:event
  });
  if(error)return json({error:error.message||"Payout status reconciliation failed"},400);
  return json({success:true,result});
});
