import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const hex=(bytes:Uint8Array)=>Array.from(bytes).map(b=>b.toString(16).padStart(2,"0")).join("");
const constantTimeEqual=(a:string,b:string)=>{if(a.length!==b.length)return false;let d=0;for(let i=0;i<a.length;i++)d|=a.charCodeAt(i)^b.charCodeAt(i);return d===0;};
Deno.serve(async(req:Request)=>{
  if(req.method!=="POST")return new Response("Method not allowed",{status:405});
  const secret=Deno.env.get("CREATOR_EARNINGS_WEBHOOK_SECRET")||Deno.env.get("PAYSTACK_SECRET_KEY")||"";
  const url=Deno.env.get("SUPABASE_URL")||"";
  const serviceKey=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
  if(!secret||!url||!serviceKey)return new Response("Earnings recorder is not configured",{status:503});
  const raw=await req.text();
  const provided=(req.headers.get("x-banterlore-signature")||"").replace(/^sha256=/i,"").toLowerCase();
  const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(secret),{name:"HMAC",hash:"SHA-256"},false,["sign"]);
  const expected=hex(new Uint8Array(await crypto.subtle.sign("HMAC",key,new TextEncoder().encode(raw))));
  if(!constantTimeEqual(expected,provided))return new Response("Invalid signature",{status:401});
  let event:Record<string,unknown>;try{event=JSON.parse(raw);}catch{return new Response("Invalid JSON",{status:400});}
  const allowed=new Set(["content_monetization","post_video_gift","livestream_gift","creator_subscription","song_unlock"]);
  const category=String(event.earning_category||"");
  if(!allowed.has(category))return new Response("Unsupported earning category",{status:400});
  const client=createClient(url,serviceKey,{auth:{persistSession:false,autoRefreshToken:false}});
  const {data,error}=await client.rpc("bl_record_creator_earning",{
    p_creator_id:String(event.creator_id||""),
    p_category:category,
    p_source_type:String(event.source_type||"trusted_provider"),
    p_source_id:String(event.source_transaction_id||""),
    p_original_amount:String(event.original_amount||""),
    p_original_currency:String(event.original_currency||"USD"),
    p_usd_amount:String(event.usd_amount||""),
  });
  if(error)return new Response(JSON.stringify({error:error.message}),{status:400,headers:{"Content-Type":"application/json"}});
  return new Response(JSON.stringify({success:true,ledger_entry_id:data}),{status:200,headers:{"Content-Type":"application/json"}});
});
