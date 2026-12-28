import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const allowedOrigins = new Set(["https://banterlore.app","https://www.banterlore.app","https://appassets.androidplatform.net","http://localhost:5173","http://localhost:8080"]);
const headers = (req: Request) => {
  const origin = req.headers.get("origin") || "";
  return {
    "Access-Control-Allow-Origin": allowedOrigins.has(origin) ? origin : "https://banterlore.app",
    "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
    "Access-Control-Allow-Methods": "POST, OPTIONS",
    "Vary": "Origin",
    "Content-Type": "application/json",
    "Cache-Control": "no-store",
  };
};
const reply = (req: Request, body: Record<string, unknown>, status=200) =>
  new Response(JSON.stringify(body), { status, headers: headers(req) });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: headers(req) });
  if (req.method !== "POST") return reply(req,{error:"Method not allowed"},405);
  const url=Deno.env.get("SUPABASE_URL")||"";
  const anon=Deno.env.get("SUPABASE_ANON_KEY")||"";
  if (!url || !anon) return reply(req,{error:"Server configuration missing"},500);
  const authorization=req.headers.get("Authorization")||"";
  if (!authorization.startsWith("Bearer ")) return reply(req,{error:"Authentication required"},401);
  const client=createClient(url,anon,{global:{headers:{Authorization:authorization}},auth:{persistSession:false,autoRefreshToken:false}});
  const {data:authData,error:authError}=await client.auth.getUser();
  if(authError||!authData?.user) return reply(req,{error:"Invalid session"},401);
  let body: Record<string,unknown>;
  try { body=await req.json(); } catch { return reply(req,{error:"Invalid JSON body"},400); }
  const amountText=String(body.amount_local ?? "").trim();
  if(!/^\d+(\.\d{1,8})?$/.test(amountText) || Number(amountText)<=0) return reply(req,{error:"Enter a valid withdrawal amount."},400);
  const payoutMethod=String(body.payout_method||"").trim().toLowerCase();
  const destination=String((body.payout_details as Record<string,unknown>|undefined)?.destination||"").trim();
  const idempotencyKey=String(body.idempotency_key||"").trim();
  if(!["mpesa","bank","paypal","paystack","mobile_money"].includes(payoutMethod) || !destination) return reply(req,{error:"A supported payout method and verified destination are required."},400);
  if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(idempotencyKey)) return reply(req,{error:"A valid idempotency key is required."},400);
  const {data:account,error:accountError}=await client.from("creator_payout_accounts")
    .select("id,currency_code,country_code,provider,verification_status")
    .eq("user_id",authData.user.id).eq("provider",payoutMethod)
    .eq("provider_account_token",destination).eq("verification_status","verified").maybeSingle();
  if(accountError || !account) return reply(req,{error:"A verified payout account for this destination is required before withdrawing."},403);
  const {data,error}=await client.rpc("creator_request_withdrawal",{
    p_amount_local:amountText,
    p_payout_account_id:account.id,
    p_idempotency_key:idempotencyKey,
  });
  if(error) return reply(req,{error:error.message||"Withdrawal request failed"},400);
  const payload=data as Record<string,unknown>|null;
  if(!payload || payload.success!==true) return reply(req,{error:"Withdrawal request was not accepted"},400);
  return reply(req,{success:true,withdrawal_id:payload.withdrawal_id,status:payload.status});
});
