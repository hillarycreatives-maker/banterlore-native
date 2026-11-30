import{j as e,D as z,i as B,k as O,l as q,m as H,B as D,C as u,J as N,s as W,bf as pr}from"./index-BlZXKlh4.js";import{r as t,bG as G,o as J,u as Y,a1 as Q,a0 as X,L as Z,I as ee}from"./vendor-lucide-DK1Ma6XY.js";

const _isPreviewOnly=(tr)=>{if(!tr)return!1;const sp=String(tr.storage_path||"").toLowerCase(),au=String(tr.audio_url||"").toLowerCase();if(sp.includes("-master.")||au.includes("-master."))return!1;if(sp.startsWith("preview_only:")||sp.startsWith("ref_preview:"))return!0;if(au.includes("/artist-previews/")||au.includes("-preview30.")||au.includes("mzstatic.com"))return!0;return!1};

const _fmtTime=(sec)=>{const s=Math.max(0,Math.floor(Number(sec)||0)),m=Math.floor(s/60),r=s%60;return`${m}:${r<10?"0":""}${r}`};

const _fmtSize=(bytes)=>{const b=Number(bytes)||0;if(b<1024*1024)return`${Math.max(1,Math.round(b/1024))} KB`;return`${(b/(1024*1024)).toFixed(1)} MB`};

const _toB64Url=(str)=>{try{const bytes=new TextEncoder().encode(str);let bin="";for(let i=0;i<bytes.length;i++)bin+=String.fromCharCode(bytes[i]);return btoa(bin).replace(/\+/g,"-").replace(/\//g,"_").replace(/=+$/,"")}catch{return""}};

const _mirrorCoverIfNeeded=async(userId,trackId,imgUrl)=>{
  if(!imgUrl||typeof imgUrl!=="string")return imgUrl||null;
  if(!/mzstatic\.com|apple\.com/i.test(imgUrl))return imgUrl;
  try{
    const isNative=typeof window<"u"&&(!!window.AndroidBridge||/appassets\.androidplatform\.net/i.test(window.location.hostname||""));
    let res=null;
    if(isNative){
      const b64=_toB64Url(imgUrl);
      if(b64)res=await fetch(`/__itunes_media__/${b64}`).catch(()=>null);
    }
    if(!res||!res.ok)res=await fetch(imgUrl).catch(()=>null);
    if(!res||!res.ok)return imgUrl;
    const blob=await res.blob();
    if(!blob||blob.size<500)return imgUrl;
    const slug=String(trackId||Date.now()).replace(/[^a-zA-Z0-9_-]/g,"_").slice(0,48);
    const key=`${userId}/artist-tracks/${slug}-cover.jpg`;
    const file=new File([blob],`${slug}-cover.jpg`,{type:blob.type||"image/jpeg"});
    const{error}=await N.from("audio-uploads").upload(key,file,{upsert:!0,cacheControl:"public, max-age=31536000, immutable",contentType:file.type});
    if(error)return imgUrl;
    const{data}=N.from("audio-uploads").getPublicUrl(key);
    return(data&&data.publicUrl)||imgUrl;
  }catch{return imgUrl}
};

function oe({open:_,onOpenChange:f,track:s,userId:T,artistName:artistNameProp,onPublished:C}){
  const[a,E]=t.useState(null);
  const[blobUrl,setBlobUrl]=t.useState(null);
  const[dur,setDur]=t.useState(0);
  const[curTime,setCurTime]=t.useState(0);
  const[v,w]=t.useState(!1);
  const[g,b]=t.useState(!1);
  const audioRef=t.useRef(null);
  const fileInputRef=t.useRef(null);
  const lastTrackIdRef=t.useRef(null);
  const blobUrlRef=t.useRef(null);

  const stopAudio=t.useCallback(()=>{
    if(audioRef.current){
      try{audioRef.current.pause();audioRef.current.currentTime=0;}catch{}
      audioRef.current=null;
    }
    b(!1);
    setCurTime(0);
  },[]);

  t.useEffect(()=>{
    const tid=s?String(s.id||s.title||""):null;
    if(!_){
      stopAudio();
      if(blobUrlRef.current){try{URL.revokeObjectURL(blobUrlRef.current);}catch{}blobUrlRef.current=null;}
      setBlobUrl(null);
      E(null);
      setDur(0);
      lastTrackIdRef.current=null;
      return;
    }
    if(tid&&lastTrackIdRef.current!==tid){
      lastTrackIdRef.current=tid;
      stopAudio();
      if(blobUrlRef.current){try{URL.revokeObjectURL(blobUrlRef.current);}catch{}blobUrlRef.current=null;}
      setBlobUrl(null);
      E(null);
      setDur(0);
    }
  },[_,s&&s.id,s&&s.title,stopAudio]);

  t.useEffect(()=>()=>{
    stopAudio();
    if(blobUrlRef.current){try{URL.revokeObjectURL(blobUrlRef.current);}catch{}blobUrlRef.current=null;}
  },[stopAudio]);

  const coverUrl=(s&&s.image_url)||null;
  const hasFullMaster=Boolean(s&&s.is_active&&s.audio_url&&!_isPreviewOnly(s));

  const onPickAudio=(r)=>{
    if(!r)return;
    const okType=(r.type&&r.type.startsWith("audio/"))||/\.(mp3|wav|m4a|aac|ogg|flac|opus|webm|mp4)$/i.test(r.name||"");
    if(!okType){u.error("Please select an audio file (.mp3, .wav, .m4a, .aac, .flac)");return;}
    if(r.size>80*1024*1024){u.error("Audio file must be under 80MB");return;}
    stopAudio();
    if(blobUrlRef.current){try{URL.revokeObjectURL(blobUrlRef.current);}catch{}}
    const url=URL.createObjectURL(r);
    blobUrlRef.current=url;
    setBlobUrl(url);
    E(r);
    setDur(0);
    setCurTime(0);
    const probe=new Audio(url);
    probe.preload="metadata";
    probe.onloadedmetadata=()=>{
      const d=Number(probe.duration);
      if(Number.isFinite(d)&&d>0)setDur(d);
    };
  };

  const togglePlay=()=>{
    const src=blobUrl||(hasFullMaster?s.audio_url:null);
    if(!src){u.error("Choose your audio file from storage first");return;}
    if(g&&audioRef.current){
      audioRef.current.pause();
      b(!1);
      return;
    }
    if(!audioRef.current||audioRef.current.src!==src){
      if(audioRef.current){try{audioRef.current.pause();}catch{}}
      const el=new Audio(src);
      el.onloadedmetadata=()=>{const d=Number(el.duration);if(Number.isFinite(d)&&d>0)setDur(d);};
      el.ontimeupdate=()=>{setCurTime(el.currentTime||0);};
      el.onended=()=>{b(!1);setCurTime(0);};
      el.onerror=()=>{b(!1);u.error("Could not play this audio file. Please try another file.");};
      audioRef.current=el;
    }
    audioRef.current.play().then(()=>b(!0)).catch(()=>{b(!1);});
  };

  const onSeek=(ev)=>{
    const val=Number(ev.target.value)||0;
    setCurTime(val);
    if(audioRef.current){try{audioRef.current.currentTime=val;}catch{}}
  };

  const doUpload=async()=>{
    if(!s)return;
    if(!a){u.error("Choose your full audio file from storage first.");return;}
    stopAudio();
    w(!0);
    const upId=`song_${Date.now()}`;
    pr.registerExternalUpload(upId,{channel:"artist",mediaType:"song",previewUrl:coverUrl,caption:s.title||"Full Song",progress:5});
    u.info("Uploading full song to Banterlore...");
    try{
      const ext=(a.name.split(".").pop()||"mp3").toLowerCase().replace(/[^a-z0-9]/g,"")||"mp3";
      const mime=a.type||(ext==="wav"?"audio/wav":ext==="m4a"?"audio/mp4":ext==="ogg"?"audio/ogg":ext==="flac"?"audio/flac":ext==="aac"?"audio/aac":"audio/mpeg");
      const safeId=String(s.id||Date.now()).replace(/[^a-zA-Z0-9_-]/g,"_").slice(0,60);
      const storageKey=`${T}/artist-tracks/${safeId}-master.${ext}`;
      const{error:upErr}=await N.from("audio-uploads").upload(storageKey,a,{
        upsert:!0,
        cacheControl:"public, max-age=31536000, immutable",
        contentType:mime,
        onProgress:pct=>{pr.updateExternalUpload(upId,{progress:Math.min(84,Math.max(8,Math.round(8+pct*.76))),status:"uploading"});}
      });
      if(upErr)throw upErr;
      const{data:pub}=N.from("audio-uploads").getPublicUrl(storageKey);
      const audioUrl=(pub&&pub.publicUrl)||"";
      if(!audioUrl)throw new Error("Could not generate public audio URL");

      pr.updateExternalUpload(upId,{progress:88,status:"processing"});
      const finalCover=await _mirrorCoverIfNeeded(T,safeId,coverUrl);

      const _ids=[T];
      try{
        const _pid=typeof window<"u"&&window.__banterLoreResolveProfileId?await window.__banterLoreResolveProfileId(T):null;
        _pid&&_pid!==T&&_ids.push(_pid);
      }catch{}

      let resolvedArtist=String((s&&s.artist_name)||artistNameProp||"").trim();
      if(!resolvedArtist||resolvedArtist==="Verified Artist"){
        try{
          const{data:_prof}=await W.from("profiles").select("display_name, username").or(`user_id.eq.${T},id.eq.${T}`).limit(1).maybeSingle();
          const pName=String((_prof&&(_prof.display_name||_prof.username))||"").trim();
          if(pName)resolvedArtist=pName;
        }catch{}
      }
      if(!resolvedArtist)resolvedArtist="Verified Artist";

      const _stripCol=(err,obj)=>{
        const msg=String((err&&err.message)||""),low=msg.toLowerCase();
        if((err&&(err.code==="PGRST204"||err.code==="42703"))||low.includes("column")){
          const m1=msg.match(/'([a-zA-Z0-9_]+)'/)||msg.match(/"([a-zA-Z0-9_]+)"/);
          if(m1&&m1[1]&&m1[1]in obj&&m1[1]!=="user_id"&&m1[1]!=="title"){const nx={...obj};delete nx[m1[1]];return nx;}
          for(const k of["style","storage_path","preview_start_seconds","preview_end_seconds","track_price","caption"]){
            if(k in obj){const nx={...obj};delete nx[k];return nx;}
          }
        }
        if(err&&err.code==="23502"){
          const m2=msg.match(/column\s+"([a-zA-Z0-9_]+)"/i)||msg.match(/column\s+'([a-zA-Z0-9_]+)'/i);
          if(m2&&m2[1]){
            const col=m2[1];
            const nx={...obj};
            if(col==="artist_name")nx[col]=resolvedArtist;
            else if(col==="title")nx[col]=String((s&&s.title)||"Untitled Release").trim()||"Untitled Release";
            else if(col==="audio_url")nx[col]=audioUrl;
            else if(col==="image_url"||col==="cover_url")nx[col]=finalCover||"";
            else if(col==="style")nx[col]=String((s&&(s.style||s.primaryGenreName))||"Music");
            else if(!(col in nx)||nx[col]==null)nx[col]="";
            else return null;
            return nx;
          }
        }
        return null;
      };

      const _genre=String((s&&(s.style||s.primaryGenreName))||"").trim();
      const _updFields={
        artist_name:resolvedArtist,
        audio_url:audioUrl,
        ...(finalCover?{image_url:finalCover}:{}),
        ...(_genre?{style:_genre}:{}),
        storage_path:storageKey,
        track_price:0,
        preview_start_seconds:0,
        preview_end_seconds:60,
        is_active:!0
      };

      const _sid=String(s.id||"");
      const _isVirt=Boolean(s._virtual||_sid.startsWith("itunes_")||!/^[0-9a-f-]{32,36}$/i.test(_sid));
      let _saved=null,_lastErr=null;

      const _runUpd=async(targetId)=>{
        let cur={..._updFields};
        for(let st=0;st<8;st++){
          const{data:ud,error:ue}=await W.from("posted_songs").update(cur).eq("id",targetId).select("*").maybeSingle();
          if(!ue)return{data:ud,error:null};
          const nxt=_stripCol(ue,cur);
          if(nxt){cur=nxt;continue;}
          return{data:null,error:ue};
        }
        return{data:null,error:new Error("Failed to update track")};
      };

      if(!_isVirt){
        const _r1=await _runUpd(_sid);
        _saved=_r1.data;
        _lastErr=_r1.error;
      }
      if(!_saved){
        try{
          const{data:_ex}=await W.from("posted_songs").select("id").in("user_id",_ids).eq("title",s.title).limit(1);
          if(Array.isArray(_ex)&&_ex[0]&&_ex[0].id){
            const _r2=await _runUpd(_ex[0].id);
            _saved=_r2.data;
            _lastErr=_r2.error;
          }
        }catch{}
      }
      if(!_saved){
        for(const uid of _ids){
          let cur={user_id:uid,title:s.title||"Untitled Release",artist_name:resolvedArtist,caption:s.caption||`By ${resolvedArtist}`,..._updFields};
          for(let st=0;st<9;st++){
            const{data:idRow,error:ie}=await W.from("posted_songs").insert(cur).select("*").maybeSingle();
            if(!ie){_saved=idRow||{...cur,id:_sid};_lastErr=null;break;}
            if(ie.code==="23503"){_lastErr=ie;break;}
            const nxt=_stripCol(ie,cur);
            if(nxt){cur=nxt;continue;}
            _lastErr=ie;break;
          }
          if(_saved)break;
        }
      }
      if(!_saved&&_lastErr)throw _lastErr;

      pr.completeExternalUpload(upId);
      try{window.__banterLoreClearFeedCaches&&window.__banterLoreClearFeedCaches();}catch{}
      window.dispatchEvent(new CustomEvent("banterlore:refresh-artist-catalog",{detail:{silent:!0}}));
      u.success(`"${s.title}" full song is now live on Banterlore!`);
      stopAudio();
      C&&C(_saved);
      f(!1);
    }catch(err){
      pr.updateExternalUpload(upId,{status:"error",error:(err&&err.message)||"Upload failed"});
      setTimeout(()=>pr.cancelUpload(upId),5e3);
      u.error((err&&err.message)||"Failed to upload full song");
    }finally{
      w(!1);
    }
  };

  const openFilePicker=(ev)=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    if(fileInputRef.current){
      fileInputRef.current.value="";
      fileInputRef.current.click();
    }
  };

  return e.jsxDEV(z,{open:_,onOpenChange:(nx)=>{if(!v)f(nx);},children:e.jsxDEV(B,{
    className:"max-w-md w-[95vw] sm:max-w-lg p-0 overflow-hidden border border-border bg-card text-foreground",
    onInteractOutside:ev=>ev.preventDefault(),
    onPointerDownOutside:ev=>ev.preventDefault(),
    onFocusOutside:ev=>ev.preventDefault(),
    children:[
      e.jsxDEV("div",{className:"p-5 border-b border-border bg-card",children:e.jsxDEV(O,{children:[
        e.jsxDEV("div",{className:"flex items-center gap-2.5 mb-1",children:[
          e.jsxDEV("div",{className:"w-8 h-8 rounded-full border border-border bg-background flex items-center justify-center text-primary",children:e.jsxDEV(G,{size:16},void 0,!1,void 0,this)},void 0,!1,void 0,this),
          e.jsxDEV(q,{className:"font-heading text-base tracking-wide uppercase text-foreground",children:hasFullMaster?"Replace Full Song":"Upload Full Song"},void 0,!1,void 0,this)
        ]},void 0,!0,void 0,this),
        e.jsxDEV(H,{className:"text-xs text-muted-foreground",children:"Select your full audio file from storage, listen to confirm it, and upload. Artwork and details are kept automatically from iTunes."},void 0,!1,void 0,this)
      ]},void 0,!0,void 0,this)},void 0,!1,void 0,this),

      e.jsxDEV("div",{className:"p-5 space-y-4 max-h-[75vh] overflow-y-auto",children:[
        e.jsxDEV("div",{className:"flex items-center gap-3 p-3 rounded-xl border border-border bg-background",children:[
          coverUrl
            ?e.jsxDEV("img",{src:coverUrl,alt:(s&&s.title)||"Cover",className:"w-14 h-14 rounded-lg object-cover border border-border shrink-0"},void 0,!1,void 0,this)
            :e.jsxDEV("div",{className:"w-14 h-14 rounded-lg bg-card border border-border flex items-center justify-center shrink-0",children:e.jsxDEV(J,{className:"h-5 w-5 text-muted-foreground"},void 0,!1,void 0,this)},void 0,!1,void 0,this),
          e.jsxDEV("div",{className:"flex-1 min-w-0",children:[
            e.jsxDEV("h4",{className:"font-heading text-sm font-bold text-foreground truncate",children:(s&&s.title)||"Track"},void 0,!1,void 0,this),
            e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate mt-0.5",children:(s&&s.caption)||"Official iTunes artwork & details"},void 0,!1,void 0,this),
            e.jsxDEV("p",{className:"text-[11px] font-medium text-primary mt-0.5",children:a?`Selected: ${a.name}`:hasFullMaster?"Full song currently live":"30s preview active · Full song not uploaded yet"},void 0,!1,void 0,this)
          ]},void 0,!0,void 0,this)
        ]},void 0,!0,void 0,this),

        e.jsxDEV("input",{
          ref:fileInputRef,
          id:"release-audio-input",
          type:"file",
          accept:"audio/*,.mp3,.wav,.m4a,.aac,.ogg,.flac",
          className:"sr-only",
          onClick:ev=>{ev.stopPropagation();ev.currentTarget.value="";},
          onChange:ev=>{
            ev.stopPropagation();
            const f0=ev.target&&ev.target.files&&ev.target.files[0];
            if(f0)onPickAudio(f0);
          }
        },void 0,!1,void 0,this),

        !a
          ?e.jsxDEV("button",{
            type:"button",
            onClick:openFilePicker,
            disabled:v,
            className:"w-full border border-dashed border-border rounded-xl p-6 text-center hover:border-primary transition-colors bg-background flex flex-col items-center justify-center gap-2 cursor-pointer",
            children:[
              e.jsxDEV("div",{className:"w-11 h-11 rounded-full border border-border bg-card flex items-center justify-center text-primary",children:e.jsxDEV(Y,{size:20},void 0,!1,void 0,this)},void 0,!1,void 0,this),
              e.jsxDEV("p",{className:"text-sm font-semibold text-foreground",children:"Choose Audio from Local Storage"},void 0,!1,void 0,this),
              e.jsxDEV("p",{className:"text-[11px] text-muted-foreground",children:"MP3, WAV, M4A, AAC or FLAC (up to 80MB)"},void 0,!1,void 0,this)
            ]
          },void 0,!0,void 0,this)
          :e.jsxDEV("div",{className:"rounded-xl border border-border bg-background p-4 space-y-3",children:[
            e.jsxDEV("div",{className:"flex items-center justify-between gap-2",children:[
              e.jsxDEV("div",{className:"min-w-0 flex-1",children:[
                e.jsxDEV("p",{className:"text-xs font-bold text-foreground truncate",children:a.name},void 0,!1,void 0,this),
                e.jsxDEV("p",{className:"text-[11px] text-muted-foreground font-mono mt-0.5",children:[_fmtSize(a.size),dur>0?` · ${_fmtTime(dur)}`:""]},void 0,!0,void 0,this)
              ]},void 0,!0,void 0,this),
              e.jsxDEV("button",{
                type:"button",
                onClick:openFilePicker,
                disabled:v,
                className:"text-xs font-semibold text-primary hover:underline shrink-0 cursor-pointer",
                children:"Change"
              },void 0,!1,void 0,this)
            ]},void 0,!0,void 0,this),

            e.jsxDEV("div",{className:"flex items-center gap-3 pt-1",children:[
              e.jsxDEV("button",{
                type:"button",
                onClick:togglePlay,
                disabled:v,
                className:"w-10 h-10 rounded-full bg-primary text-primary-foreground flex items-center justify-center shrink-0 shadow cursor-pointer active:scale-95 transition-transform",
                "aria-label":g?"Pause audio":"Play audio to confirm",
                children:g?e.jsxDEV(Q,{size:16},void 0,!1,void 0,this):e.jsxDEV(X,{size:16},void 0,!1,void 0,this)
              },void 0,!1,void 0,this),
              e.jsxDEV("div",{className:"flex-1 min-w-0 space-y-1",children:[
                e.jsxDEV("input",{
                  type:"range",
                  min:0,
                  max:dur>0?Math.ceil(dur):100,
                  step:0.5,
                  value:Math.min(curTime,dur>0?Math.ceil(dur):100),
                  onChange:onSeek,
                  className:"w-full accent-primary cursor-pointer h-1.5"
                },void 0,!1,void 0,this),
                e.jsxDEV("div",{className:"flex items-center justify-between gap-2 text-[10px] font-mono text-muted-foreground",children:[
                  e.jsxDEV("span",{className:"shrink-0",children:_fmtTime(curTime)},void 0,!1,void 0,this),
                  e.jsxDEV("span",{className:"truncate text-center",children:g?"Playing to confirm...":"Tap play to confirm"},void 0,!1,void 0,this),
                  e.jsxDEV("span",{className:"shrink-0",children:dur>0?_fmtTime(dur):"--:--"},void 0,!1,void 0,this)
                ]},void 0,!0,void 0,this)
              ]},void 0,!0,void 0,this)
            ]},void 0,!0,void 0,this)
          ]},void 0,!0,void 0,this),

        e.jsxDEV("div",{className:"pt-1 flex gap-2",children:[
          e.jsxDEV(D,{type:"button",variant:"outline",onClick:()=>{stopAudio();f(!1);},disabled:v,className:"flex-1 h-11 text-xs font-semibold",children:"Cancel"},void 0,!1,void 0,this),
          e.jsxDEV(D,{
            type:"button",
            onClick:doUpload,
            disabled:v||!a,
            className:"flex-1 h-11 text-xs font-bold gap-1.5 bg-primary text-primary-foreground hover:bg-primary/90",
            children:v
              ?e.jsxDEV(e.Fragment,{children:[e.jsxDEV(Z,{className:"h-4 w-4 animate-spin"},void 0,!1,void 0,this),"Uploading..."]},void 0,!0,void 0,this)
              :e.jsxDEV(e.Fragment,{children:[e.jsxDEV(ee,{size:15},void 0,!1,void 0,this),"Upload Full Song"]},void 0,!0,void 0,this)
          },void 0,!0,void 0,this)
        ]},void 0,!0,void 0,this)
      ]},void 0,!0,void 0,this)
    ]
  },void 0,!0,void 0,this)},void 0,!1,void 0,this);
}

export{oe as P};
