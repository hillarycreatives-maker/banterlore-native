import{b6 as G,M,E as z,u as H,s as u,j as t,O as J,B as b,J as L,bf as BuMgr,bh as emitCreated,a6 as imgComp,be as vidThumb}from"./index-BlZXKlh4.js";
import{r as i,b1 as P,u as ee,L as te,a9 as C}from"./vendor-lucide-DK1Ma6XY.js";
import{fetchActiveLockout as oe}from"./deletionPenalty-BE3jRoEM.js";
import"./vendor-recharts-DYZCVu2z.js";
import"./vendor-framer-DK7bNqiV.js";
import"./vendor-supabase-f4bNl52y.js";
import"./vendor-firebase-CGblQaaN.js";

const le=()=>{
  const{productId:l}=G(),
    N=M(),
    {user:o,profile:prof,isAdmin}=z(),
    {toast:x}=H(),
    k=i.useRef(null),
    E=i.useRef(null),
    previewUrlRef=i.useRef(null),
    seenCapsRef=i.useRef(new Set),
    [s,F]=i.useState(null),
    [p,w]=i.useState(null),
    [c,R]=i.useState(null),
    [j,I]=i.useState(!1),
    [checking,setChecking]=i.useState(!0),
    [resetting,setResetting]=i.useState(!1),
    [a,O]=i.useState({eligible:!0,has24h:!0,hasActive:!1,activeCampaign:null,lockout:{locked:!1}}),
    [upPct,setUpPct]=i.useState(0),
    [upStage,setUpStage]=i.useState("");

  const _revUrl=uStr=>{
    if(uStr&&typeof uStr==="string"&&uStr.startsWith("blob:")){
      try{URL.revokeObjectURL(uStr)}catch{}
    }
  };

  // Load product via shared store
  i.useEffect(()=>{
    if(!l)return;
    let alive=!0;
    (async()=>{
      try{
        const st=typeof window<"u"&&window.__banterLoreShopStore;
        const e=st?await st.getProductById(l):(await u.from("shop_products").select("id,name,photos,price_ksh,target_funding_ksh").eq("id",l).maybeSingle()).data;
        alive&&F(e||null);
      }catch{alive&&F(null)}
    })();
    return()=>{alive=!1};
  },[l]);

  // Check Shop Feed eligibility (verifies active campaign video still exists in user_posts, checks deletion lockout & 24h post rule)
  const checkElig=i.useCallback(async(showLoader=!1)=>{
    if(!(o&&o.id)){setChecking(!1);return}
    showLoader&&setChecking(!0);
    try{
      const st=typeof window<"u"&&window.__banterLoreShopStore;
      if(st&&typeof st.checkUserShopEligibility==="function"){
        const res=await st.checkUserShopEligibility(o.id,{email:o.email,username:prof&&prof.username});
        O(res);
      }else{
        const sinceIso=new Date(Date.now()-864e5).toISOString();
        const[{count:n},{count:h},f]=await Promise.all([
          u.from("user_posts").select("id",{head:!0,count:"exact"}).eq("user_id",o.id).gte("created_at",sinceIso),
          u.from("shop_campaigns").select("id",{head:!0,count:"exact"}).eq("user_id",o.id).eq("status","active"),
          oe(o.id)
        ]);
        const has24h=(n??0)>0,hasActive=(h??0)>0;
        O({eligible:!f.locked&&has24h&&!hasActive,has24h,hasActive,activeCampaign:null,lockout:f});
      }
    }catch{
      O({eligible:!0,has24h:!0,hasActive:!1,activeCampaign:null,lockout:{locked:!1}});
    }finally{
      setChecking(!1);
    }
  },[o&&o.id,o&&o.email,prof&&prof.username]);

  i.useEffect(()=>{
    if(!(o&&o.id)){
      setChecking(!1);
      N("/auth",{replace:!0});
      return;
    }
    checkElig(!0);
    const onVis=()=>{document.visibilityState==="visible"&&checkElig(!1)};
    const onFoc=()=>checkElig(!1);
    const onUpd=()=>checkElig(!1);
    document.addEventListener("visibilitychange",onVis);
    window.addEventListener("focus",onFoc);
    window.addEventListener("banterlore:shop-campaigns-updated",onUpd);
    const f=u.channel(`shop-studio-guard-${o.id}`)
      .on("postgres_changes",{event:"INSERT",schema:"public",table:"user_posts",filter:`user_id=eq.${o.id}`},()=>checkElig(!1))
      .on("postgres_changes",{event:"*",schema:"public",table:"shop_campaigns",filter:`user_id=eq.${o.id}`},()=>checkElig(!1))
      .subscribe();
    return()=>{
      document.removeEventListener("visibilitychange",onVis);
      window.removeEventListener("focus",onFoc);
      window.removeEventListener("banterlore:shop-campaigns-updated",onUpd);
      u.removeChannel(f);
    };
  },[o&&o.id,checkElig]);

  // Clean up blob preview URL on unmount only (NEVER pushState/history.back on state change!)
  i.useEffect(()=>()=>{
    _revUrl(previewUrlRef.current);
    previewUrlRef.current=null;
  },[]);

  // Receive video from native Android media picker or native camera studio
  i.useEffect(()=>{
    const applyRes=async res=>{
      if(!res||res.target!=="shop"||!Array.isArray(res.urls)||!res.urls.length)return;
      const cid=res.captureId||res.urls[0];
      if(seenCapsRef.current.has(cid))return;
      seenCapsRef.current.add(cid);
      if(window.__banterLorePendingTargetedMedia&&window.__banterLorePendingTargetedMedia.captureId===res.captureId){
        window.__banterLorePendingTargetedMedia=null;
      }
      try{
        const capUrl=res.urls[0];
        let _mt="video/mp4";
        try{
          const hr=await fetch(capUrl,{method:"HEAD"});
          const ct=hr.headers.get("content-type");
          if(ct&&ct.startsWith("video/"))_mt=ct.split(";")[0];
        }catch{}
        const _ext=_mt.includes("webm")?"webm":_mt.includes("quicktime")?"mov":"mp4",
          vf=new File([],`shop-video-${Date.now()}.${_ext}`,{type:_mt});
        vf.__nativeCaptureUrl=capUrl;
        vf.__nativeLazyFile=!0;
        _revUrl(previewUrlRef.current);
        previewUrlRef.current=capUrl;
        w(vf);
        R(capUrl);
      }catch(err){
        x({title:"Video import failed",description:(err&&err.message)||"Could not load selected video.",variant:"destructive"});
      }
    };
    const prev=window.__banterLoreOnTargetedMediaResult;
    window.__banterLoreOnTargetedMediaResult=dRes=>{
      if(dRes&&dRes.target==="shop"){applyRes(dRes);return}
      prev&&prev(dRes);
    };
    const onEvt=ev=>{ev&&ev.detail&&applyRes(ev.detail)};
    window.addEventListener("banterlore:targeted-media-result",onEvt);
    if(window.__banterLorePendingTargetedMedia&&window.__banterLorePendingTargetedMedia.target==="shop"){
      applyRes(window.__banterLorePendingTargetedMedia);
    }
    return()=>{
      window.removeEventListener("banterlore:targeted-media-result",onEvt);
      if(window.__banterLoreOnTargetedMediaResult!==prev)window.__banterLoreOnTargetedMediaResult=prev;
    };
  },[x]);

  const _stageAndPrepareShopVideo=async(rawFile,onPct)=>{
    const ab=typeof window<"u"?window.AndroidBridge:null;
    if(!ab||typeof ab.prepareNativeVideoForUpload!=="function")return{file:rawFile,thumbBlob:null,localCaptureUrl:(rawFile&&rawFile.__nativeCaptureUrl)||""};
    let ref=(rawFile&&rawFile.__nativeCaptureUrl)||"";
    if(!ref){
      if(typeof ab.prepareStagedUploadFile!=="function"||typeof ab.appendStagedUploadChunk!=="function")return{file:rawFile,thumbBlob:null,localCaptureUrl:""};
      const fKey=`shopprep_${Date.now()}_${Math.random().toString(36).slice(2)}.mp4`;
      if(ab.prepareStagedUploadFile(fKey)!=="ok")return{file:rawFile,thumbBlob:null,localCaptureUrl:""};
      const cs=256*1024;
      for(let of=0;of<rawFile.size;of+=cs){
        const bf=await rawFile.slice(of,Math.min(of+cs,rawFile.size)).arrayBuffer(),u8=new Uint8Array(bf);
        let bn="";
        for(let kk=0;kk<u8.length;kk+=16384)bn+=String.fromCharCode.apply(null,u8.subarray(kk,kk+16384));
        if(ab.appendStagedUploadChunk(fKey,btoa(bn))!=="ok")return{file:rawFile,thumbBlob:null,localCaptureUrl:""};
      }
      ref="staged:"+fKey;
    }
    return new Promise(resolve=>{
      const cbId="sv_"+Date.now()+"_"+Math.random().toString(36).slice(2);
      window.__blVidCallbacks=window.__blVidCallbacks||{};
      window.__blVidProgCallbacks=window.__blVidProgCallbacks||{};
      window.__banterLoreOnVideoPrepareProgress=(id,pct)=>{const fn=window.__blVidProgCallbacks&&window.__blVidProgCallbacks[id];fn&&fn(pct)};
      window.__banterLoreOnVideoPrepared=(id,res)=>{const fn=window.__blVidCallbacks&&window.__blVidCallbacks[id];if(fn){delete window.__blVidCallbacks[id];window.__blVidProgCallbacks&&delete window.__blVidProgCallbacks[id];fn(res)}};
      const timer=setTimeout(()=>{delete window.__blVidCallbacks[cbId];window.__blVidProgCallbacks&&delete window.__blVidProgCallbacks[cbId];resolve({file:rawFile,thumbBlob:null,localCaptureUrl:(rawFile&&rawFile.__nativeCaptureUrl)||""})},48e4);
      window.__blVidProgCallbacks[cbId]=pct=>{try{onPct&&onPct(pct)}catch{}};
      window.__blVidCallbacks[cbId]=async res=>{
        clearTimeout(timer);
        if(res&&res.ok&&res.url){
          try{
            const ext=res.ext||"mp4",mt=res.mimeType||"video/mp4",vf=new File([],`shop-${Date.now()}.${ext}`,{type:mt});
            vf.__nativeCaptureUrl=res.url;
            vf.__nativeLazyFile=!0;
            let tb=null;
            if(res.thumbUrl){try{const tr=await fetch(res.thumbUrl);tb=await tr.blob()}catch{}}
            resolve({file:vf,thumbBlob:tb,localCaptureUrl:res.url});
            return;
          }catch{}
        }
        resolve({file:rawFile,thumbBlob:null,localCaptureUrl:(rawFile&&rawFile.__nativeCaptureUrl)||""});
      };
      try{ab.prepareNativeVideoForUpload(cbId,ref)}catch{
        clearTimeout(timer);
        delete window.__blVidCallbacks[cbId];
        window.__blVidProgCallbacks&&delete window.__blVidProgCallbacks[cbId];
        resolve({file:rawFile,thumbBlob:null,localCaptureUrl:(rawFile&&rawFile.__nativeCaptureUrl)||""});
      }
    });
  };

  const V=e=>{
    if(!e)return;
    _revUrl(previewUrlRef.current);
    const nextUrl=e.__nativeCaptureUrl||URL.createObjectURL(e);
    previewUrlRef.current=nextUrl;
    w(e);
    R(nextUrl);
  };

  const _openShopPicker=()=>{
    const ab=typeof window<"u"?window.AndroidBridge:null;
    if(ab&&typeof ab.openNativeMediaPickerVideosOnly==="function"){ab.openNativeMediaPickerVideosOnly("shop");return}
    E.current&&E.current.click();
  };

  const _openShopCamera=()=>{
    const ab=typeof window<"u"?window.AndroidBridge:null;
    if(ab&&typeof ab.startNativeCameraStudio==="function"){ab.startNativeCameraStudio("video","shop");return}
    k.current&&k.current.click();
  };

  const handleAdminReset=async()=>{
    if(!(o&&o.id)||resetting)return;
    setResetting(!0);
    try{
      const st=typeof window<"u"&&window.__banterLoreShopStore;
      st&&st.resetAccountShopState&&await st.resetAccountShopState(o.id);
      await checkElig(!0);
      x({title:"Shop status reset",description:"Your Shop campaign status has been cleared."});
    }catch(err){
      x({title:"Reset failed",description:(err&&err.message)||"Please try again.",variant:"destructive"});
    }finally{
      setResetting(!1);
    }
  };

  const A=async()=>{
    if(!p||!s||!o)return;
    if(!a.eligible)return;
    I(!0);
    setUpPct(5);
    setUpStage("Optimizing video...");
    const shId=`shop_${Date.now()}`;
    BuMgr.registerExternalUpload(shId,{channel:"profile",mediaType:"video",caption:(s&&s.name)||"Shop Video",progress:5});
    x({title:"Optimizing & uploading video...",description:"Preparing instant-play video for Shop Feed."});
    try{
      const prep=await _stageAndPrepareShopVideo(p,pct=>{
        const sc=Math.min(28,Math.max(5,Math.round(5+pct*.23)));
        setUpPct(sc);
        setUpStage(`Optimizing ${Math.round(pct)}%...`);
        BuMgr.updateExternalUpload(shId,{progress:sc,status:"uploading",stage:"optimizing"});
      });
      const upFile=prep.file||p;
      let _tb=prep.thumbBlob||null;
      if(!_tb){
        try{
          const{blob:vBl}=await vidThumb(upFile.__nativeLazyFile?p:upFile,.1,720);
          _tb=await imgComp(vBl,"cover",{maxWidth:1280,quality:.85});
        }catch{}
      }
      setUpStage("Uploading video...");
      BuMgr.updateExternalUpload(shId,{progress:30,status:"uploading",stage:"uploading"});
      const _fn=upFile.name||"",
        ext=upFile.type.includes("webm")||/\.webm$/i.test(_fn)?"webm":upFile.type.includes("quicktime")||/\.mov$/i.test(_fn)?"mov":"mp4",
        _ct=upFile.type||(ext==="mov"?"video/quicktime":ext==="webm"?"video/webm":"video/mp4"),
        path=`${o.id}/shop-campaigns/${Date.now()}.${ext}`,
        {error:h}=await L.from("media-uploads").upload(path,upFile,{
          cacheControl:"public, max-age=31536000, immutable",
          upsert:!1,
          contentType:_ct,
          onProgress:pct=>{
            const sc=Math.min(88,Math.max(30,Math.round(30+pct*.58)));
            setUpPct(sc);
            setUpStage(`Uploading ${Math.round(pct)}%...`);
            BuMgr.updateExternalUpload(shId,{progress:sc,status:"uploading",stage:"uploading"});
          }
        });
      if(h)throw h;
      setUpPct(92);
      setUpStage("Finishing...");
      BuMgr.updateExternalUpload(shId,{progress:92,status:"processing"});
      const{data:f}=L.from("media-uploads").getPublicUrl(path);
      try{
        const locCap=prep.localCaptureUrl||(upFile&&upFile.__nativeCaptureUrl)||(p&&p.__nativeCaptureUrl)||"";
        locCap&&window.AndroidBridge&&window.AndroidBridge.registerUploadedMediaAlias&&window.AndroidBridge.registerUploadedMediaAlias(f.publicUrl,locCap);
      }catch{}
      let _thumbUrl=null;
      if(_tb){
        try{
          const tPath=`${o.id}/shop-campaigns/thumb_${Date.now()}.webp`,
            {data:tUp}=await L.from("media-uploads").upload(tPath,_tb,{cacheControl:"public, max-age=31536000, immutable",upsert:!1,contentType:"image/webp"});
          if(tUp&&tUp.publicUrl){
            _thumbUrl=tUp.publicUrl;
          }
        }catch{}
      }
      let{data:T,error:_}=await u.from("user_posts").insert({user_id:o.id,post_type:"video",media_url:f.publicUrl,thumbnail_url:_thumbUrl,caption:""}).select().single();
      if(_&&_.code==="23503"&&typeof window<"u"&&window.__banterLoreResolveProfileId){
        const _pid=await window.__banterLoreResolveProfileId(o.id);
        if(_pid&&_pid!==o.id)({data:T,error:_}=await u.from("user_posts").insert({user_id:_pid,post_type:"video",media_url:f.publicUrl,thumbnail_url:_thumbUrl,caption:""}).select().single());
      }
      if(_)throw _;
      emitCreated(T);
      window.dispatchEvent(new CustomEvent("banterlore:post-uploaded",{detail:{post:{...T,__isShopCampaign:!0}}}));
      const _baseGoal=Number(s.price_ksh||s.target_funding_ksh||0);
      const _goal=window.__blCalcShopPrice?window.__blCalcShopPrice(_baseGoal).total:(_baseGoal>0?_baseGoal+Math.round(_baseGoal*0.02)+25:0);
      const _st=typeof window<"u"&&window.__banterLoreShopStore;
      let g=null;
      if(_st){
        ({error:g}=await _st.createCampaign({user_id:o.id,product_id:s.id,video_post_id:T.id,target_funding_ksh:_goal}));
      }else{
        ({error:g}=await u.from("shop_campaigns").insert({user_id:o.id,product_id:s.id,video_post_id:T.id,target_funding_ksh:_goal,status:"active"}));
      }
      if(g)throw g;
      try{window.dispatchEvent(new CustomEvent("banterlore:shop-campaigns-updated"))}catch{}
      BuMgr.completeExternalUpload(shId);
      x({title:"Campaign live",description:`${s.name} is now live on the Shop Feed.`});
      N(`/shop/product/${s.id}`,{replace:!0});
    }catch(err){
      BuMgr.updateExternalUpload(shId,{status:"error",error:(err&&err.message)||"Upload failed"});
      setTimeout(()=>BuMgr.cancelUpload(shId),5e3);
      x({title:"Upload failed",description:(err&&err.message)||"Try again",variant:"destructive"});
    }finally{
      I(!1);
    }
  };

  if(!s||checking){
    return t.jsxDEV("div",{className:"min-h-screen bg-background flex items-center justify-center text-muted-foreground text-sm",children:!s?"Loading…":"Checking Shop eligibility…"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:214,columnNumber:12},void 0);
  }

  const isOwnerOrAdmin=Boolean(isAdmin||(o&&String(o.email||"").toLowerCase()==="anderrortrial97@gmail.com")||(prof&&String(prof.username||"").toLowerCase()==="hillarycreatives"));
  const reasons=[];
  if(a.lockout&&a.lockout.locked){
    const untilTxt=a.lockout.until?new Date(a.lockout.until).toLocaleString():"later";
    const reqP=a.lockout.requiredPosts??1,madeP=a.lockout.postsMade??0;
    reasons.push({
      title:`Shop Deletion Penalty (Tier ${a.lockout.tier||1})`,
      desc:`You deleted an active Shop Feed video before it finished. Shop video creation unlocks after ${untilTxt} and once you publish ${reqP} regular BanterLore feed post${reqP===1?"":"s"} (${madeP}/${reqP} completed).`
    });
  }
  if(a.hasActive){
    reasons.push({
      title:"Active Shop Campaign Already Running",
      desc:"You already have an active Shop Feed video running. You can only run one active product campaign at a time—wait until it finishes before creating another."
    });
  }
  if(!a.has24h){
    reasons.push({
      title:"24-Hour Feed Activity Required",
      desc:"You need at least 1 regular BanterLore post published in the last 24 hours to qualify for creating a Shop Feed video."
    });
  }

  const isBlocked=reasons.length>0;

  return t.jsxDEV("div",{className:"min-h-screen bg-background text-foreground",children:[
    t.jsxDEV("div",{className:"p-4 backdrop-blur bg-background/90 border-b border-border flex items-center gap-3 sticky top-0 z-20",children:[
      t.jsxDEV("button",{
        type:"button",
        onClick:()=>N(-1),
        "aria-label":"Back to product",
        className:"w-9 h-9 rounded-full bg-card border border-border flex items-center justify-center shrink-0 hover:border-primary transition cursor-pointer",
        children:t.jsxDEV("svg",{viewBox:"0 0 24 24",width:18,height:18,fill:"none",stroke:"currentColor",strokeWidth:2,strokeLinecap:"round",strokeLinejoin:"round",children:[
          t.jsxDEV("path",{d:"M19 12H5"},void 0,!1,void 0,this),
          t.jsxDEV("path",{d:"m12 19-7-7 7-7"},void 0,!1,void 0,this)
        ]},void 0,!0,void 0,this)
      },void 0,!1,void 0,this),
      t.jsxDEV("img",{src:(s.photos&&s.photos[0])||"/placeholder.svg",alt:"",className:"w-10 h-10 rounded-full object-cover ring-2 ring-primary shrink-0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:236,columnNumber:11},void 0),
      t.jsxDEV("div",{className:"min-w-0 flex-1",children:[
        t.jsxDEV("p",{className:"text-[10px] uppercase font-heading tracking-widest text-primary font-bold",children:"Campaign Studio"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:239,columnNumber:11},void 0),
        t.jsxDEV("p",{className:"text-sm font-heading truncate",children:s.name},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:242,columnNumber:11},void 0)
      ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:238,columnNumber:9},void 0)
    ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:234,columnNumber:7},void 0),

    isBlocked
      ?t.jsxDEV("div",{className:"p-6 max-w-md mx-auto mt-6 space-y-5",children:[
        t.jsxDEV("div",{className:"rounded-2xl border border-border bg-card p-6 space-y-4 shadow-sm",children:[
          t.jsxDEV("div",{className:"w-12 h-12 rounded-full bg-primary/10 text-primary flex items-center justify-center mx-auto",children:t.jsxDEV(C,{className:"w-6 h-6"},void 0,!1,void 0,this)},void 0,!1,void 0,this),
          t.jsxDEV("div",{className:"text-center space-y-1",children:[
            t.jsxDEV("h2",{className:"font-display text-lg tracking-wider text-foreground font-bold",children:"Can't Create a Shop Video Right Now"},void 0,!1,void 0,this),
            t.jsxDEV("p",{className:"text-xs text-muted-foreground",children:"You cannot add another Shop Feed video for the following reason:"},void 0,!1,void 0,this)
          ]},void 0,!0,void 0,this),
          t.jsxDEV("div",{className:"space-y-2.5 pt-1",children:reasons.map((rs,ri)=>
            t.jsxDEV("div",{className:"rounded-xl border border-border bg-background p-3.5 space-y-1",children:[
              t.jsxDEV("p",{className:"text-xs font-heading font-bold uppercase tracking-wider text-primary",children:rs.title},void 0,!1,void 0,this),
              t.jsxDEV("p",{className:"text-xs text-foreground/85 leading-relaxed",children:rs.desc},void 0,!1,void 0,this)
            ]},ri,!0,void 0,this)
          )},void 0,!1,void 0,this),
          t.jsxDEV(b,{className:"w-full font-heading tracking-widest bg-primary hover:bg-primary/90 text-primary-foreground",onClick:()=>N(-1),children:"Back to Product"},void 0,!1,void 0,this),
          isOwnerOrAdmin&&t.jsxDEV(b,{variant:"outline",disabled:resetting,onClick:handleAdminReset,className:"w-full text-xs font-heading tracking-wider",children:resetting?"Resetting…":"Admin: Reset My Shop Status"},void 0,!1,void 0,this)
        ]},void 0,!0,void 0,this)
      ]},void 0,!1,void 0,this)
      :t.jsxDEV("div",{className:"p-6 space-y-5 max-w-md mx-auto",children:[
        c
          ?t.jsxDEV(J,{src:c,controls:!0,playsInline:!0,preload:"auto",containerClassName:"w-full rounded-xl bg-black aspect-[9/16] overflow-hidden",className:"w-full h-full object-contain"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:250,columnNumber:11},void 0)
          :t.jsxDEV("div",{className:"aspect-[9/16] rounded-xl bg-card/60 backdrop-blur border border-dashed border-border flex flex-col items-center justify-center gap-2 text-muted-foreground",children:[
            t.jsxDEV(P,{className:"w-10 h-10 opacity-50"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:260,columnNumber:13},void 0),
            t.jsxDEV("p",{className:"text-sm",children:"Record or pick your campaign video"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:261,columnNumber:13},void 0)
          ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:259,columnNumber:11},void 0),
        t.jsxDEV("div",{className:"grid grid-cols-2 gap-3",children:[
          t.jsxDEV("input",{ref:k,type:"file",accept:"video/*",capture:"user",className:"hidden",onChange:e=>{var n;return V(((n=e.target.files)==null?void 0:n[0])||null)}},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:266,columnNumber:11},void 0),
          t.jsxDEV("input",{ref:E,type:"file",accept:"video/*",className:"hidden",onChange:e=>{var n;return V(((n=e.target.files)==null?void 0:n[0])||null)}},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:268,columnNumber:11},void 0),
          t.jsxDEV(b,{variant:"outline",disabled:j,onClick:_openShopCamera,className:"font-heading tracking-widest",children:[t.jsxDEV(P,{className:"w-4 h-4 mr-2"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:271,columnNumber:13},void 0)," Record"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:270,columnNumber:11},void 0),
          t.jsxDEV(b,{variant:"outline",disabled:j,onClick:_openShopPicker,className:"font-heading tracking-widest",children:[t.jsxDEV(ee,{className:"w-4 h-4 mr-2"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:274,columnNumber:13},void 0)," Upload File"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:273,columnNumber:11},void 0)
        ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:265,columnNumber:9},void 0),
        t.jsxDEV(b,{
          disabled:!p||j,
          onClick:A,
          className:"w-full font-heading tracking-widest bg-primary hover:bg-primary/90 text-primary-foreground",
          children:[
            j?t.jsxDEV(te,{className:"w-4 h-4 mr-2 animate-spin"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:296,columnNumber:24},void 0):null,
            j?(upStage||`Uploading ${upPct}%...`):"Publish to Shop Feed"
          ]
        },void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:287,columnNumber:9},void 0),
        t.jsxDEV("p",{className:"text-[11px] text-muted-foreground text-center",children:"The product thumbnail, name, and funding progress bar are auto-bound to this video — no caption needed."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:319,columnNumber:11},void 0)
      ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:248,columnNumber:7},void 0)
  ]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/ShopStudioIntake.tsx",lineNumber:233,columnNumber:5},void 0);
};
export{le as default};
