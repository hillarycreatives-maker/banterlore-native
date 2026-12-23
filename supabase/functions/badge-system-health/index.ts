import { createClient } from "npm:@supabase/supabase-js@2";
import { S3Client, HeadBucketCommand } from "npm:@aws-sdk/client-s3@3.362.0";

const SUPABASE_URL=Deno.env.get("SUPABASE_URL")||"";
const SUPABASE_ANON_KEY=Deno.env.get("SUPABASE_ANON_KEY")||"";
const SUPABASE_SERVICE_ROLE_KEY=Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")||"";
const PAYSTACK_SECRET_KEY=Deno.env.get("PAYSTACK_SECRET_KEY")||"";
const R2_ACCOUNT_ID=Deno.env.get("R2_ACCOUNT_ID")||"";
const R2_ENDPOINT=Deno.env.get("R2_IDENTITY_ENDPOINT")||(R2_ACCOUNT_ID?`https://${R2_ACCOUNT_ID}.eu.r2.cloudflarestorage.com`:"");
const R2_ACCESS_KEY_ID=Deno.env.get("R2_ACCESS_KEY_ID")||"";
const R2_SECRET_ACCESS_KEY=Deno.env.get("R2_SECRET_ACCESS_KEY")||"";
const R2_BUCKET=Deno.env.get("R2_IDENTITY_BUCKET")||"banterlore-private-identity";
const GOOGLE_SERVICE_ACCOUNT=Deno.env.get("GOOGLE_PLAY_SERVICE_ACCOUNT_JSON")||"";
const GOOGLE_PROJECT_NUMBER=Deno.env.get("GOOGLE_PLAY_PROJECT_NUMBER")||Deno.env.get("GOOGLE_PLAY_CLOUD_PROJECT_NUMBER")||"542482104553";
const cors={"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"authorization, x-client-info, apikey, content-type","Access-Control-Allow-Methods":"POST, OPTIONS"};
const json=(body:unknown,status=200)=>new Response(JSON.stringify(body),{status,headers:{...cors,"Content-Type":"application/json"}});

Deno.serve(async(req:Request)=>{
  if(req.method==="OPTIONS")return new Response("ok",{headers:cors});
  if(req.method!=="POST")return json({error:"Method not allowed"},405);
  if(!SUPABASE_URL||!SUPABASE_ANON_KEY||!SUPABASE_SERVICE_ROLE_KEY)return json({error:"Supabase configuration is missing"},503);
  try{
    const auth=req.headers.get("Authorization")||"";
    const userClient=createClient(SUPABASE_URL,SUPABASE_ANON_KEY,{global:{headers:{Authorization:auth}}});
    const {data:userData,error:userError}=await userClient.auth.getUser();
    if(userError||!userData.user)return json({error:"Authentication required"},401);
    const {data:isAdmin,error:adminError}=await userClient.rpc("is_platform_admin");
    if(adminError||isAdmin!==true)return json({error:"Platform admin privileges required"},403);
    const service=createClient(SUPABASE_URL,SUPABASE_SERVICE_ROLE_KEY);
    const {data:pricing,error:pricingError}=await service.from("badge_pricing_settings")
      .select("permanent_price_kes,monthly_price_kes,monthly_enabled,paystack_plan_code").eq("id",true).maybeSingle();
    if(pricingError)throw pricingError;
    let googleAccountValid=false;
    let googleCredentialsValid=false;
    let googleCheckError:string|null=null;
    try{
      const parsed=JSON.parse(GOOGLE_SERVICE_ACCOUNT);
      googleAccountValid=!!(parsed.client_email&&parsed.private_key&&parsed.project_id);
      if(googleAccountValid){
        const b64url=(bytes:Uint8Array)=>btoa(String.fromCharCode(...bytes)).replaceAll("=","").replaceAll("+","-").replaceAll("/","_");
        const enc=(value:string)=>new TextEncoder().encode(value);
        const pem=String(parsed.private_key).replace(/-----BEGIN PRIVATE KEY-----/g,"").replace(/-----END PRIVATE KEY-----/g,"").replace(/\\s/g,"");
        const keyBytes=Uint8Array.from(atob(pem),(c)=>c.charCodeAt(0));
        const key=await crypto.subtle.importKey("pkcs8",keyBytes,{name:"RSASSA-PKCS1-v1_5",hash:"SHA-256"},false,["sign"]);
        const now=Math.floor(Date.now()/1000);
        const header=b64url(enc(JSON.stringify({alg:"RS256",typ:"JWT"})));
        const claims=b64url(enc(JSON.stringify({
          iss:parsed.client_email,
          scope:"https://www.googleapis.com/auth/playintegrity",
          aud:parsed.token_uri||"https://oauth2.googleapis.com/token",
          iat:now,exp:now+3600
        })));
        const input=header+"."+claims;
        const signature=new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5",key,enc(input)));
        const assertion=input+"."+b64url(signature);
        const tokenResponse=await fetch(parsed.token_uri||"https://oauth2.googleapis.com/token",{
          method:"POST",headers:{"Content-Type":"application/x-www-form-urlencoded"},
          body:new URLSearchParams({grant_type:"urn:ietf:params:oauth:grant-type:jwt-bearer",assertion})
        });
        const tokenPayload=await tokenResponse.json().catch(()=>({}));
        googleCredentialsValid=tokenResponse.ok&&!!tokenPayload?.access_token;
        if(!googleCredentialsValid)googleCheckError="Google rejected the Play Integrity service-account credentials or scope";
      }
    }catch(error){
      googleCheckError=error instanceof Error?error.message.slice(0,180):"Google service-account validation failed";
    }
    let paystackCredentialsValid=false;
    let paystackCheckError:string|null=null;
    if(PAYSTACK_SECRET_KEY){
      try{
        const paystackResponse=await fetch("https://api.paystack.co/bank?currency=KES&perPage=1",{
          headers:{Authorization:"Bearer "+PAYSTACK_SECRET_KEY}
        });
        const paystackPayload=await paystackResponse.json().catch(()=>({}));
        paystackCredentialsValid=paystackResponse.ok&&paystackPayload?.status===true;
        if(!paystackCredentialsValid)paystackCheckError=paystackResponse.status===401?"Paystack rejected the configured secret":"Paystack API credential check failed";
      }catch{
        paystackCheckError="Paystack API could not be reached";
      }
    }
    let identityBucketAccessible=false;
    let identityBucketError:string|null=null;
    if(R2_ENDPOINT&&R2_ACCESS_KEY_ID&&R2_SECRET_ACCESS_KEY&&R2_BUCKET){
      try{
        const r2=new S3Client({
          endpoint:R2_ENDPOINT,region:"auto",forcePathStyle:true,
          credentials:{accessKeyId:R2_ACCESS_KEY_ID,secretAccessKey:R2_SECRET_ACCESS_KEY}
        });
        await r2.send(new HeadBucketCommand({Bucket:R2_BUCKET}));
        identityBucketAccessible=true;
      }catch(error){
        identityBucketError=error instanceof Error?error.message.slice(0,240):"R2 bucket access failed";
      }
    }
    return json({
      success:true,
      checked_at:new Date().toISOString(),
      integrations:{
        supabase:{configured:true},
        play_integrity:{
          configured:googleAccountValid&&!!GOOGLE_PROJECT_NUMBER,
          credentials_valid:googleCredentialsValid,
          check_error:googleCheckError,
          service_account_present:!!GOOGLE_SERVICE_ACCOUNT,
          project_number_present:!!GOOGLE_PROJECT_NUMBER,
          package_name:Deno.env.get("GOOGLE_PLAY_PACKAGE_NAME")||"com.banterlore.app"
        },
        identity_storage:{
          configured:!!(R2_ENDPOINT&&R2_ACCESS_KEY_ID&&R2_SECRET_ACCESS_KEY&&R2_BUCKET),
          bucket_accessible:identityBucketAccessible,
          bucket_access_error:identityBucketError,
          endpoint_is_eu:R2_ENDPOINT.includes(".eu.r2.cloudflarestorage.com"),
          endpoint_present:!!R2_ENDPOINT,
          access_key_present:!!R2_ACCESS_KEY_ID,
          secret_present:!!R2_SECRET_ACCESS_KEY,
          bucket:R2_BUCKET,
          jurisdiction:"eu"
        },
        paystack:{configured:!!PAYSTACK_SECRET_KEY,credentials_valid:paystackCredentialsValid,check_error:paystackCheckError,webhook_url:(SUPABASE_URL.endsWith("/")?SUPABASE_URL.slice(0,-1):SUPABASE_URL)+"/functions/v1/paystack-badge-webhook"},
        verification_pricing:{
          permanent_price_kes:pricing?.permanent_price_kes||500,
          monthly_enabled:!!pricing?.monthly_enabled,
          monthly_price_kes:pricing?.monthly_price_kes??null,
          monthly_plan_ready:!!pricing?.paystack_plan_code
        }
      }
    });
  }catch(error){
    console.error("badge-system-health",error instanceof Error?error.message:"unknown");
    return json({error:error instanceof Error?error.message:"Could not inspect system configuration"},500);
  }
});