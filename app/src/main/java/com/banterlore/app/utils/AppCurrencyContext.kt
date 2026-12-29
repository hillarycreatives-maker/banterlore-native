package com.banterlore.app.utils
import com.banterlore.app.network.NativeSupabaseApi
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale
data class AppCurrencyContext(val countryCode:String,val currencyCode:String,val currencySymbol:String,val kesToDisplayRate:Double,val minorUnits:Int,val rateAvailable:Boolean){
 fun formatKes(amountKes:Double):String{
  if(!rateAvailable||kesToDisplayRate<=0.0||!amountKes.isFinite())return "Currency rate unavailable"
  val formatter=NumberFormat.getNumberInstance(Locale.getDefault()).apply{minimumFractionDigits=minorUnits.coerceIn(0,4);maximumFractionDigits=minorUnits.coerceIn(0,4)}
  return "${currencySymbol.ifBlank{currencyCode}} ${formatter.format(amountKes*kesToDisplayRate)}"
 }
 companion object{
  fun unavailable(countryCode:String="")=AppCurrencyContext(countryCode,"","",0.0,2,false)
  suspend fun load(api:NativeSupabaseApi):AppCurrencyContext=try{
   val uid=api.currentUserId()
   val profile=if(uid.isNullOrBlank())null else{val response=api.get("profiles?select=country_code,country&user_id=eq.$uid&limit=1");if(response.ok)JSONArray(response.body).optJSONObject(0)else null}
   val savedCode=profile?.optString("country_code").orEmpty().takeUnless{it.isBlank()||it=="null"}.orEmpty()
   val savedCountry=profile?.optString("country").orEmpty().takeUnless{it.isBlank()||it=="null"}.orEmpty()
   val country=savedCode.ifBlank { Locale.getISOCountries().firstOrNull { code -> Locale("",code).getDisplayCountry(Locale.ENGLISH).equals(savedCountry,ignoreCase=true) }.orEmpty() }
   val response=api.rpc("bl_get_public_currency_context",JSONObject().put("p_country_code",if(country.isBlank())JSONObject.NULL else country.uppercase(Locale.ROOT)))
   if(!response.ok)unavailable(country)else{val root=JSONObject(response.body);if(!root.optBoolean("supported",false))unavailable(country)else AppCurrencyContext(root.optString("country_code",country),root.optString("currency_code",""),root.optString("currency_symbol",""),root.optDouble("kes_to_display_rate",0.0),root.optInt("minor_units",2).coerceIn(0,4),root.optBoolean("rate_available",false))}
  }catch(_:Exception){unavailable()}
 }
}