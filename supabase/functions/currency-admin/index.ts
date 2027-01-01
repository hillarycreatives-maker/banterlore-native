import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const origins=new Set(["https://banterlore.app","https://www.banterlore.app","https://appassets.androidplatform.net","http://localhost:5173","http://localhost:8080"]);
const cors=(req:Request)=>{const o=req.headers.get("origin")||"";return {"Access-Control-Allow-Origin":origins.has(o)?o:"https://banterlore.app","Access-Control-Allow-Headers":"authorization, x-client-info, apikey, content-type","Access-Control-Allow-Methods":"POST, OPTIONS","Vary":"Origin","Content-Type":"application/json","Cache-Control":"no-store"};};
const json=(req:Request,body:Record<string,unknown>,status=200)=>new Response(JSON.stringify(body),{status,headers:cors(req)});
Deno.serve(async(req:Request)=>{
  if(req.method==="OPTIONS")return new Response("ok",{headers:cors(req)});
  if(req.method!=="POST")return json(req,{error:"Method not allowed"},405);
  const url=Deno.env.get("SUPABASE_URL")||"",anon=Deno.env.get("SUPABASE_ANON_KEY")||"";
  if(!url||!anon)return json(req,{error:"Server configuration missing"},500);
  const authorization=req.headers.get("Authorization")||"";
  if(!authorization.startsWith("Bearer "))return json(req,{error:"Authentication required"},401);
  const client=createClient(url,anon,{global:{headers:{Authorization:authorization}},auth:{persistSession:false,autoRefreshToken:false}});
  const {data:authData,error:authError}=await client.auth.getUser();
  if(authError||!authData?.user)return json(req,{error:"Invalid session"},401);
  let body:Record<string,unknown>;try{body=await req.json();}catch{return json(req,{error:"Invalid JSON body"},400);}
  const action=String(body.action||"snapshot");
  const calls:Record<string,{name:string,args:Record<string,unknown>}>={
    snapshot:{name:"admin_get_currency_configuration",args:{}},
    update_rate:{name:"admin_upsert_exchange_rate",args:{
      p_currency_code:body.currency_code,p_reference_rate:body.reference_rate,p_configured_rate:body.configured_rate,
      p_source:body.source,p_effective_at:body.effective_at,p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    adjust_exchange_rate:{name:"admin_adjust_exchange_rate",args:{
      p_currency_code:body.currency_code,p_adjustment_percent:body.adjustment_percent,
      p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    set_minimum:{name:"admin_set_withdrawal_minimum",args:{
      p_country_code:body.country_code,p_currency_code:body.currency_code,p_minimum:body.minimum,
      p_payout_enabled:body.payout_enabled===true,p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    set_currency_status:{name:"admin_set_currency_status",args:{
      p_currency_code:body.currency_code,p_is_active:body.is_active===true,p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    add_country:{name:"admin_add_supported_country",args:{
      p_country_code:body.country_code,p_currency_code:body.currency_code,p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    add_currency:{name:"admin_add_supported_currency",args:{
      p_currency_code:body.currency_code,p_currency_name:body.currency_name,p_symbol:body.symbol,
      p_minor_units:body.minor_units,p_reason:body.reason,p_finance_confirmation:body.finance_confirmation===true}},
    get_policy:{name:"admin_get_financial_policy",args:{}},
    set_policy:{name:"admin_set_financial_policy",args:{
      p_universal_withdrawal_lock:body.universal_withdrawal_lock===true,
      p_minimum_withdrawal_usd:body.minimum_withdrawal_usd,p_reason:body.reason,
      p_finance_confirmation:body.finance_confirmation===true}},
  };
  const call=calls[action];if(!call)return json(req,{error:"Unsupported currency administration action"},400);
  const {data,error}=await client.rpc(call.name,call.args);
  if(error)return json(req,{error:error.message||"Currency administration failed"},403);
  return json(req,{success:true,data});
});
