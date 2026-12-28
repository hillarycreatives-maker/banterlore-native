import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const hex=(bytes:Uint8Array)=>Array.from(bytes).map(b=>b.toString(16).padStart(2,"0")).join("");
const equal=(a:string,b:string)=>{if(a.length!==b.length)return false;let d=0;for(let i=0;i<a.length;i++)d|=a.charCodeAt(i)^b.charCodeAt(i);return d===0;};
Deno.serve(async(req:Request)=>{
  if(req.method!=="POST")return new Response("Method not allowed",{status:405});
  const secret=Deno.env.get("PAYOUT_WEBHOOK_SECRET")||"";
  const url=Deno.env.get("SUPABASE_URL")||"";
  const serviceKey=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
  if(!secret||!url||!serviceKey)return new Response("Payout webhook is not configured",{status:503});
  const raw=await req.text();
  const supplied=(req.headers.get("x-banterlore-signature")||"").replace(/^sha256=/i,"").toLowerCase();
  const key=await crypto.subtle.importKey("raw",new TextEncoder().encode(secret),{name:"HMAC",hash:"SHA-256"},false,["sign"]);
  const signature=hex(new Uint8Array(await crypto.subtle.sign("HMAC",key,new TextEncoder().encode(raw))));
  if(!equal(signature,supplied))return new Response("Invalid signature",{status:401});
  let event:Record<string,unknown>;try{event=JSON.parse(raw);}catch{return new Response("Invalid JSON",{status:400});}
  const status=String(event.status||"").toLowerCase();
  if(!["processing","completed","failed","reversed","cancelled"].includes(status))return new Response("Unsupported provider status",{status:400});
  const client=createClient(url,serviceKey,{auth:{persistSession:false,autoRefreshToken:false}});
  const {data,error}=await client.rpc("bl_apply_payout_provider_status",{
    p_withdrawal_id:String(event.withdrawal_id||""),
    p_provider_event_id:String(event.event_id||""),
    p_provider_reference:String(event.provider_reference||""),
    p_new_status:status,
    p_event_payload:event,
  });
  if(error)return new Response(JSON.stringify({error:error.message}),{status:400,headers:{"Content-Type":"application/json"}});
  return new Response(JSON.stringify(data||{success:true}),{status:200,headers:{"Content-Type":"application/json"}});
});
