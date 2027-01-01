import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const url = Deno.env.get("SUPABASE_URL")!;
const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;
const expectedToken = Deno.env.get("PUSH_DISPATCH_TOKEN") || "";
const admin = createClient(url, serviceKey, { auth: { persistSession: false, autoRefreshToken: false } });

function b64url(input: Uint8Array | string): string {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (const b of bytes) binary += String.fromCharCode(b);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}
function pemBytes(pem: string): ArrayBuffer {
  const body = pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const raw = atob(body);
  const out = new Uint8Array(raw.length);
  for (let i=0;i<raw.length;i++) out[i]=raw.charCodeAt(i);
  return out.buffer;
}
async function fcmAccessToken(sa: any): Promise<string> {
  const now = Math.floor(Date.now()/1000);
  const input = b64url(JSON.stringify({alg:"RS256",typ:"JWT"}))+"."+b64url(JSON.stringify({
    iss:sa.client_email, scope:"https://www.googleapis.com/auth/firebase.messaging",
    aud:sa.token_uri || "https://oauth2.googleapis.com/token", iat:now, exp:now+3600
  }));
  const key = await crypto.subtle.importKey("pkcs8",pemBytes(sa.private_key),{name:"RSASSA-PKCS1-v1_5",hash:"SHA-256"},false,["sign"]);
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5",key,new TextEncoder().encode(input));
  const assertion = input+"."+b64url(new Uint8Array(sig));
  const resp = await fetch(sa.token_uri || "https://oauth2.googleapis.com/token",{
    method:"POST",headers:{"content-type":"application/x-www-form-urlencoded"},
    body:new URLSearchParams({grant_type:"urn:ietf:params:oauth:grant-type:jwt-bearer",assertion})
  });
  const data=await resp.json();
  if(!resp.ok || !data.access_token) throw new Error("FCM OAuth failed: "+JSON.stringify(data));
  return data.access_token;
}

Deno.serve(async (req: Request) => {
  if(req.method!=="POST") return new Response("Method not allowed",{status:405});
  const bearer=(req.headers.get("authorization")||"").replace(/^Bearer\s+/i,"").trim();
  if(!expectedToken || bearer!==expectedToken) return Response.json({error:"Unauthorized"},{status:401});
  try {
    const rawSa=Deno.env.get("FCM_SERVICE_ACCOUNT_JSON")||"";
    const sa=JSON.parse(rawSa);
    if(!sa.project_id || !sa.client_email || !sa.private_key) throw new Error("FCM service account configuration is incomplete");
    const access=await fcmAccessToken(sa);
    const {data:jobs,error}=await admin.rpc("claim_notification_push_jobs",{p_limit:100});
    if(error) throw error;
    let sent=0, failed=0, noTokens=0;
    for(const job of (jobs||[])) {
      let slotReserved = false;
      try {
        const [{data:primary,error:pe},{data:legacy,error:le},{data:profile}] = await Promise.all([
          admin.from("user_fcm_tokens").select("id,fcm_token,account_handle,account_name,account_email").eq("user_id",job.user_id),
          admin.from("fcm_tokens").select("id,token").eq("user_id",job.user_id),
          admin.from("profiles").select("username,display_name").eq("user_id",job.user_id).maybeSingle()
        ]);
        if(pe) throw pe; if(le) throw le;
        const tokens=new Map<string,{token:string;id:string;table:string;handle?:string;name?:string;email?:string}>();
        for(const t of primary||[]) if(t.fcm_token) tokens.set(t.fcm_token,{token:t.fcm_token,id:t.id,table:"user_fcm_tokens",handle:t.account_handle,name:t.account_name,email:t.account_email});
        for(const t of legacy||[]) if(t.token && !tokens.has(t.token)) tokens.set(t.token,{token:t.token,id:t.id,table:"fcm_tokens"});
        if(!tokens.size) {
          noTokens++;
          const terminal = Number(job.attempts||0) >= 8;
          await admin.from("notification_push_queue").update({
            status: terminal ? "failed" : "pending",
            available_at:new Date(Date.now()+Math.min(3600,Math.pow(2,Number(job.attempts||1))*30)*1000).toISOString(),
            last_error:"No registered FCM token"
          }).eq("id",job.id);
          continue;
        }
        const isGroupJob = Boolean(job.group_id) || job.event_type==="group_message";
        const {data:slotAllowed,error:slotError}= isGroupJob
          ? {data:true,error:null}
          : await admin.rpc("reserve_notification_actor_push_slot",{
              p_queue_id:job.id,
              p_actor_limit:3
            });
        if(slotError) throw slotError;
        if(slotAllowed !== true) {
          await admin.from("notification_push_queue").update({
            status:"skipped_actor_cap",
            last_error:"Push suppressed: this actor already reached the recipient's 24-hour notification limit."
          }).eq("id",job.id);
          continue;
        }
        slotReserved = !isGroupJob;
        let anyOk=false; const errors:string[]=[];
        for(const t of tokens.values()) {
          const payload:Record<string,string> = {
            title:job.title||"Banterlore", body:job.body||"", route:job.route||"/notifications",
            type:job.event_type||"activity", target_user_id:job.user_id, notification_id:job.notification_id,
            // Contract: actor_avatar_url = round avatar on the RIGHT,
            // post_thumbnail_url = post thumbnail on the LEFT (center-crop).
            // image_url kept as legacy alias of the avatar for old builds.
            ...(job.actor_id?{actor_id:String(job.actor_id)}:{}),
            ...(job.actor_avatar_url?{actor_avatar_url:String(job.actor_avatar_url),image_url:String(job.actor_avatar_url)}:{}),
            ...(job.post_thumbnail_url?{post_thumbnail_url:String(job.post_thumbnail_url),thumbnail_url:String(job.post_thumbnail_url)}:{}),
            ...(job.group_key?{group_key:String(job.group_key)}:{}),
            // Group deep link: clients open route, or group_id + message_id.
            ...(job.group_id?{group_id:String(job.group_id)}:{}),
            ...((job.message_id||job.group_message_id)?{message_id:String(job.message_id||job.group_message_id),group_message_id:String(job.group_message_id||job.message_id)}:{}),
            ...(job.actor_count?{actor_count:String(job.actor_count)}:{}),
            ...(job.collapse_key?{collapse_key:String(job.collapse_key),dedup_key:String(job.collapse_key)}:{}),
          };
          if(t.handle||profile?.username) payload.target_handle=String(t.handle||profile?.username);
          if(t.name||profile?.display_name) payload.target_display_name=String(t.name||profile?.display_name);
          if(t.email) payload.target_email=String(t.email);
          const resp=await fetch("https://fcm.googleapis.com/v1/projects/"+sa.project_id+"/messages:send",{
            method:"POST",headers:{authorization:"Bearer "+access,"content-type":"application/json"},
            body:JSON.stringify({message:{token:t.token,android:{priority:"HIGH",ttl:job.event_type==="live_started"?"300s":"86400s",...(job.collapse_key?{collapse_key:String(job.collapse_key).slice(0,64)}:{})},data:payload}})
          });
          if(resp.ok) anyOk=true;
          else {
            const message=await resp.text(); errors.push(resp.status+": "+message.slice(0,500));
            // INVALID_ARGUMENT can indicate a malformed payload, not an invalid token.
            // Only FCM's explicit UNREGISTERED response is sufficient to delete a token.
            if(message.includes("UNREGISTERED")) await admin.from(t.table).delete().eq("id",t.id);
          }
        }
        if(anyOk) {
          sent++;
          const {error:slotCompleteError}=await admin.rpc("complete_notification_actor_push_slot",{
            p_queue_id:job.id,
            p_succeeded:true
          });
          if(slotCompleteError) console.error("[notification-push-dispatch] reservation completion failed",slotCompleteError);
          slotReserved = false;
          await admin.from("notification_push_queue").update({status:"sent",sent_at:new Date().toISOString(),last_error:errors.length?errors.join("\n").slice(0,2000):null}).eq("id",job.id);
        } else throw new Error(errors.join("; ")||"FCM send failed");
      } catch(e) {
        failed++;
        if(slotReserved) {
          const {error:releaseError}=await admin.rpc("complete_notification_actor_push_slot",{
            p_queue_id:job.id,
            p_succeeded:false
          });
          if(releaseError) console.error("[notification-push-dispatch] reservation release failed",releaseError);
          slotReserved = false;
        }
        await admin.from("notification_push_queue").update({
          status: Number(job.attempts||0)>=7 ? "failed" : "pending",
          available_at:new Date(Date.now()+Math.min(3600,Math.pow(2,Number(job.attempts||0))*30)*1000).toISOString(),
          last_error:String(e).slice(0,2000)
        }).eq("id",job.id);
      }
    }
    return Response.json({ok:true,claimed:(jobs||[]).length,sent,failed,noTokens});
  } catch(e) {
    console.error("[notification-push-dispatch]",e);
    return Response.json({error:String(e)},{status:500});
  }
});
