import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const allowedOrigins = new Set(["https://banterlore.app","https://www.banterlore.app","https://appassets.androidplatform.net","http://localhost:5173","http://localhost:8080"]);
const headers = (req: Request) => {
  const origin = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": allowedOrigins.has(origin) ? origin : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin", "Content-Type": "application/json", "Cache-Control": "no-store",
  };
};
const reply = (req: Request, body: Record<string, unknown>, status=200) =>
  new Response(JSON.stringify(body), { status, headers: headers(req) });

const hmacHex = async (secret: string, value: string) => {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), {name:"HMAC",hash:"SHA-256"}, false, ["sign"]);
  const bytes = new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(value)));
  return Array.from(bytes).map(b=>b.toString(16).padStart(2,"0")).join("");
};

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: headers(req) });
  if (req.method !== "POST") return reply(req,{error:"Method not allowed"},405);

  const url=Deno.env.get("SUPABASE_URL")||"";
  const anon=Deno.env.get("SUPABASE_ANON_KEY")||"";
  const service=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
  const paystack=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
  if (!url || !anon || !service) return reply(req,{error:"Server configuration missing"},500);
  if (!paystack) return reply(req,{error:"Payout provider credentials are not configured."},503);

  const authorization=req.headers.get("Authorization")||"";
  if (!authorization.startsWith("Bearer ")) return reply(req,{error:"Authentication required"},401);
  const userClient=createClient(url,anon,{global:{headers:{Authorization:authorization}},auth:{persistSession:false,autoRefreshToken:false}});
  const {data:authData,error:authError}=await userClient.auth.getUser();
  if(authError||!authData?.user) return reply(req,{error:"Invalid session"},401);
  const admin=createClient(url,service,{auth:{persistSession:false,autoRefreshToken:false}});

  let body:Record<string,unknown>;
  try { body=await req.json(); } catch { return reply(req,{error:"Invalid JSON body"},400); }
  const amountText=String(body.amount_local??"").trim();
  if(!/^\d+(\.\d{1,2})?$/.test(amountText)||Number(amountText)<=0) return reply(req,{error:"Enter a valid withdrawal amount."},400);
  const idempotencyKey=String(body.idempotency_key||"").trim();
  if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(idempotencyKey))
    return reply(req,{error:"A valid idempotency key is required."},400);

  // The first live payout adapter is Paystack Kenya M-Pesa. Other country adapters stay disabled
  // until their own provider, currency and verified destination flow is configured.
  const method=String(body.payout_method||"").trim().toLowerCase();
  if(method!=="mpesa") return reply(req,{error:"This payout method is not configured for your country yet."},400);
  let phone=String((body.payout_details as Record<string,unknown>|undefined)?.destination||"").replace(/[^0-9]/g,"");
  if(phone.startsWith("254")) phone="0"+phone.slice(3);
  if(!/^0[17][0-9]{8}$/.test(phone)) return reply(req,{error:"Enter a valid Kenyan M-Pesa number."},400);

  const {data:profile,error:profileError}=await admin.from("profiles")
    .select("id,user_id,display_name,username,country_code,verified_legal_name")
    .eq("user_id",authData.user.id).maybeSingle();
  if(profileError||!profile) return reply(req,{error:"Creator profile could not be verified."},403);

  const {data:country,error:countryError}=await admin.from("bl_country_currency")
    .select("country_code,currency_code,is_supported").eq("country_code","KE").eq("is_supported",true).maybeSingle();
  if(countryError||!country||country.currency_code!=="KES") return reply(req,{error:"Kenya KES payout configuration is unavailable."},503);
  const {data:settings,error:settingsError}=await admin.from("bl_withdrawal_country_settings")
    .select("payout_enabled,currency_code").eq("country_code","KE").maybeSingle();
  if(settingsError||!settings||settings.currency_code!=="KES"||settings.payout_enabled!==true)
    return reply(req,{error:"M-Pesa withdrawals are not yet enabled by Banterlore finance administrators for Kenya."},403);

  const fingerprint=await hmacHex(paystack,authData.user.id+":KE:KES:"+phone);
  let {data:account,error:accountError}=await admin.from("creator_payout_accounts")
    .select("id,provider_account_token,verification_status")
    .eq("user_id",authData.user.id).eq("provider","paystack").eq("destination_fingerprint",fingerprint)
    .eq("verification_status","verified").maybeSingle();
  if(accountError) return reply(req,{error:"Could not load payout destination."},500);

  if(!account) {
    const recipientResponse=await fetch("https://api.paystack.co/transferrecipient",{
      method:"POST",
      headers:{Authorization:"Bearer "+paystack,"Content-Type":"application/json"},
      body:JSON.stringify({
        type:"mobile_money",
        name:profile.verified_legal_name||profile.display_name||profile.username||"Banterlore Creator",
        account_number:phone,
        bank_code:"MPESA",
        currency:"KES"
      })
    });
    const recipientBody=await recipientResponse.json().catch(()=>({}));
    if(!recipientResponse.ok||recipientBody?.status!==true||!recipientBody?.data?.recipient_code)
      return reply(req,{error:recipientBody?.message||"Paystack could not verify this M-Pesa destination."},502);
    const recipient=recipientBody.data;
    const masked="••••"+phone.slice(-4);
    const saved=await admin.from("creator_payout_accounts").upsert({
      user_id:authData.user.id,country_code:"KE",currency_code:"KES",provider:"paystack",
      provider_account_token:String(recipient.recipient_code),masked_destination:masked,
      destination_fingerprint:fingerprint,verification_status:"verified",verified_at:new Date().toISOString()
    },{onConflict:"user_id,provider,destination_fingerprint"}).select("id,provider_account_token").single();
    if(saved.error||!saved.data) return reply(req,{error:"Verified payout destination could not be stored."},500);
    account=saved.data;
  }

  const {data,error}=await userClient.rpc("creator_request_withdrawal",{
    p_amount_local:amountText,p_payout_account_id:account.id,p_idempotency_key:idempotencyKey
  });
  if(error) return reply(req,{error:error.message||"Withdrawal request failed"},400);
  const payload=data as Record<string,unknown>|null;
  if(!payload||payload.success!==true||!payload.withdrawal_id) return reply(req,{error:"Withdrawal request was not accepted"},400);
  const withdrawalId=String(payload.withdrawal_id);
  const reference="bl_"+withdrawalId.replace(/-/g,"");
  const existingStatus=String(payload.status||"pending");

  if(existingStatus==="pending"||existingStatus==="processing") {
    const {error:refError}=await admin.from("withdrawal_requests").update({provider_reference:reference})
      .eq("id",withdrawalId).eq("user_id",authData.user.id);
    if(refError) return reply(req,{error:"Withdrawal was reserved but provider reference could not be stored."},500);
    if(existingStatus==="pending") {
      const {error:processingError}=await admin.rpc("bl_apply_payout_provider_status",{
        p_withdrawal_id:withdrawalId,p_provider_event_id:"init_"+withdrawalId,
        p_provider_reference:reference,p_new_status:"processing",p_event_payload:{source:"paystack_transfer_initiation"}
      });
      if(processingError) return reply(req,{error:"Withdrawal was reserved but could not enter provider processing."},500);
    }

    // Verify by the same stable reference before creating a transfer, so retries do not pay twice.
    let transferData:any=null;
    const verify=await fetch("https://api.paystack.co/transfer/verify/"+encodeURIComponent(reference),{
      headers:{Authorization:"Bearer "+paystack}
    });
    if(verify.ok) {
      const verified=await verify.json().catch(()=>({}));
      if(verified?.status===true) transferData=verified.data;
    }
    if(!transferData) {
      const [wholePart,fractionPart=""]=amountText.split(".");
      const amountSubunitsBig=BigInt(wholePart)*100n+BigInt((fractionPart+"00").slice(0,2));
      if(amountSubunitsBig>BigInt(Number.MAX_SAFE_INTEGER)) return reply(req,{error:"Withdrawal amount exceeds the supported provider limit."},400);
      const amountSubunits=Number(amountSubunitsBig);
      const sent=await fetch("https://api.paystack.co/transfer",{
        method:"POST",
        headers:{Authorization:"Bearer "+paystack,"Content-Type":"application/json"},
        body:JSON.stringify({
          source:"balance",amount:amountSubunits,currency:"KES",
          recipient:account.provider_account_token,reference,
          reason:"Banterlore creator earnings withdrawal"
        })
      });
      const sentBody=await sent.json().catch(()=>({}));
      if(!sent.ok||sentBody?.status!==true) {
        await admin.rpc("bl_apply_payout_provider_status",{
          p_withdrawal_id:withdrawalId,p_provider_event_id:"failed_"+withdrawalId,
          p_provider_reference:reference,p_new_status:"failed",
          p_event_payload:{failure_reason:String(sentBody?.message||"Paystack transfer initiation failed").slice(0,400)}
        });
        return reply(req,{error:sentBody?.message||"Paystack could not initiate this transfer."},502);
      }
      transferData=sentBody.data;
    }
    if(transferData?.status==="success") {
      // Paystack success is accepted only through its signed webhook; do not complete from the request response.
      return reply(req,{success:true,withdrawal_id:withdrawalId,status:"processing",provider_status:"awaiting_signed_confirmation"});
    }
  }

  return reply(req,{success:true,withdrawal_id:withdrawalId,status:existingStatus==="pending"?"processing":existingStatus});
});
