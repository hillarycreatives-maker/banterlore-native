import{M as mr,aR as dr,E as hr,s as g,aZ as Be,ak as qe,as as re,X as Y,a_ as T,N as ee,_ as we,j as e,I as fr,a$ as $e,b0 as Me,P as pr,aj as He,b1 as Je,b2 as Ke,R as Z,b3 as br,O as Nr,K as xr,ai as _blUseRequireAuth}from"./index-BlZXKlh4.js";import{r as f,A as gr,z as Ye,X as vr,F as Ge,aM as Qe,o as se,bU as oe,aX as _e,am as Sr,bV as Oe,aw as Fe,a0 as ye,ai as wr,K as _blHeart,y as _blComment,_ as _blShare,ak as _blRepost}from"./vendor-lucide-DK1Ma6XY.js";import"./vendor-recharts-DYZCVu2z.js";import"./vendor-framer-DK7bNqiV.js";import"./vendor-supabase-f4bNl52y.js";import"./vendor-firebase-CGblQaaN.js";
const BL_SearchLiveSection=({query="",matchedUsers=[],onNavigate})=>{
  const [streams,setStreams]=f.useState([]);
  f.useEffect(()=>{
    let dead=!1;
    const load=async()=>{
      const map=new Map();
      try{
        if(window.__BL_LIVE_STORE&&typeof window.__BL_LIVE_STORE.getAllLiveStreams==="function"){
          (window.__BL_LIVE_STORE.getAllLiveStreams()||[]).forEach(st=>{if(st&&st.id&&st.status==="live")map.set(st.id,st);});
        }
      }catch{}
      try{
        const [sRes,lsRes]=await Promise.all([
          g.from("streams").select("*").eq("is_live",!0).order("viewer_count",{ascending:!1}).limit(24).catch(()=>({data:[]})),
          g.from("live_streams").select("*").in("status",["live","active"]).limit(24).catch(()=>({data:[]}))
        ]);
        const rows=[...(sRes&&sRes.data||[]),...(lsRes&&lsRes.data||[])];
        if(rows.length>0){
          const uids=Array.from(new Set(rows.map(r=>r.user_id).filter(Boolean)));
          let pMap={};
          if(uids.length>0){
            const {data:profs}=await g.from("profiles").select("id,user_id,display_name,username,avatar_url").or("id.in.("+uids.join(",")+"),user_id.in.("+uids.join(",")+")");
            (profs||[]).forEach(pr=>{if(!pr)return;if(pr.id)pMap[pr.id]=pr;if(pr.user_id)pMap[pr.user_id]=pr;});
          }
          rows.forEach(r=>{
            if(!r||!r.id)return;
            const prev=map.get(r.id)||{};
            const pr=pMap[r.user_id]||prev.profiles||{};
            map.set(r.id,{
              ...prev,
              ...r,
              status:"live",
              is_live:!0,
              profiles:pr.id||pr.user_id?pr:prev.profiles,
              display_name:(window.__banterLoreCleanName?window.__banterLoreCleanName(pr.display_name,pr.username):(pr.display_name||pr.username||prev.display_name||"BanterLore Member")),
              username:pr.username||prev.username||"",
              avatar_url:pr.avatar_url||prev.avatar_url||null,
              thumbnail_url:r.thumbnail_url||prev.thumbnail_url||pr.avatar_url||null
            });
          });
        }
      }catch{}
      if(!dead){
        const list=Array.from(map.values()).sort((a,b)=>(Number(b.viewer_count||0)-Number(a.viewer_count||0)));
        setStreams(list);
      }
    };
    load();
    const fn=()=>load();
    window.addEventListener("banterlore:live-map-updated",fn);
    return ()=>{dead=!0;window.removeEventListener("banterlore:live-map-updated",fn);};
  },[]);
  const q=String(query||"").trim().toLowerCase();
  const matchedUidSet=f.useMemo(()=>{
    const set=new Set();
    (matchedUsers||[]).forEach(u=>{if(u){if(u.user_id)set.add(u.user_id);if(u.id)set.add(u.id);}});
    return set;
  },[matchedUsers]);
  const visible=f.useMemo(()=>{
    if(!q)return streams.slice(0,10);
    return streams.filter(st=>{
      const dn=String(st.display_name||"").toLowerCase();
      const un=String(st.username||"").toLowerCase();
      const tl=String(st.title||"").toLowerCase();
      return dn.includes(q)||un.includes(q)||tl.includes(q)||matchedUidSet.has(st.user_id)||q==="live"||q==="livestream"||q==="stream";
    });
  },[streams,q,matchedUidSet]);
  if(!visible||visible.length===0)return null;
  const openLive=st=>{
    if(!st)return;
    try{window.__BL_OPEN_LIVE_STREAM_ID=st.id;window.__BL_OPEN_LIVE_STREAM_OBJ=st;}catch{}
    if(typeof window<"u"&&typeof window.__banterLoreOpenLiveStream==="function"){window.__banterLoreOpenLiveStream(st);return}
    onNavigate&&onNavigate("/live");
  };
  return f.createElement("div",{className:"space-y-2.5"},
    f.createElement("div",{className:"flex items-center justify-between"},
      f.createElement("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold"},
        f.createElement("span",{className:"w-2 h-2 rounded-full bg-rose-500 animate-pulse"}),
        q?"Live Now — Matching Streams":"Recommended Livestreams"
      ),
      f.createElement("button",{type:"button",onClick:()=>onNavigate&&onNavigate("/live"),className:"text-[11px] font-bold text-rose-500 hover:underline cursor-pointer"},"View all live")
    ),
    f.createElement("div",{className:"flex items-stretch gap-2.5 overflow-x-auto scrollbar-hide pb-1"},
      visible.map(st=>{
        const modeLbl=st.is_together||st.room_type==="together"?"Together":st.is_rooms||st.room_type==="rooms"?"Rooms":"Single Stream";
        const thumb=st.thumbnail_url?ee(st.thumbnail_url):null;
        const av=st.avatar_url?ee(st.avatar_url):null;
        return f.createElement("button",{
          key:st.id,
          type:"button",
          onClick:()=>openLive(st),
          className:"shrink-0 w-[168px] rounded-2xl overflow-hidden bg-zinc-950 border border-rose-500/40 shadow-md text-left group active:scale-[0.98] transition-all cursor-pointer relative"
        },
          f.createElement("div",{className:"relative w-full h-[112px] bg-gradient-to-br from-rose-900/60 via-zinc-900 to-amber-900/40 overflow-hidden"},
            thumb
              ?f.createElement("img",{src:thumb,alt:st.title||"Live",className:"w-full h-full object-cover group-hover:scale-105 transition-transform duration-300"})
              :av&&f.createElement("img",{src:av,alt:st.display_name||"Live",className:"w-full h-full object-cover opacity-80"}),
            f.createElement("div",{className:"absolute inset-0 bg-gradient-to-t from-black/85 via-black/20 to-transparent"}),
            f.createElement("div",{className:"absolute top-2 left-2 flex items-center gap-1"},
              f.createElement("span",{className:"px-1.5 py-0.5 rounded-full bg-rose-600 text-white text-[9px] font-black uppercase tracking-wider animate-pulse shadow"},"LIVE"),
              f.createElement("span",{className:"px-1.5 py-0.5 rounded-full bg-black/65 text-white text-[9px] font-bold"},`${Number(st.viewer_count||1).toLocaleString()} watching`)
            ),
            f.createElement("span",{className:"absolute bottom-1.5 left-2 px-1.5 py-0.5 rounded-full bg-white/15 backdrop-blur-sm text-[9px] font-bold text-white/95"},modeLbl)
          ),
          f.createElement("div",{className:"p-2 flex items-center gap-2 bg-card text-foreground"},
            av
              ?f.createElement("img",{src:av,alt:st.display_name,className:"w-7 h-7 rounded-full object-cover ring-2 ring-rose-500 shrink-0"})
              :f.createElement("div",{className:"w-7 h-7 rounded-full bg-rose-600/20 text-rose-500 font-black text-xs flex items-center justify-center ring-2 ring-rose-500 shrink-0"},(st.display_name||"L")[0].toUpperCase()),
            f.createElement("div",{className:"min-w-0 flex-1"},
              f.createElement("div",{className:"text-xs font-extrabold truncate"},_blCleanNm(st.display_name,st.username,"BanterLore Member")),
              f.createElement("div",{className:"text-[10px] text-muted-foreground truncate"},st.title||"Live on BanterLore")
            )
          )
        );
      })
    )
  );
};
function Pr(s,N=4){if(!s||s.length===0)return[];if(s.length<=4)return[s];const S=Array.from({length:N},()=>[]);return s.forEach((x,p)=>{S[p%N].push(x)}),S.filter(x=>x.length>0)}const _r=[{key:"all",label:"All",icon:Ye},{key:"posts",label:"Posts",icon:Ge},{key:"users",label:"Users",icon:Qe},{key:"songs",label:"Songs",icon:se},{key:"not_available",label:"Not Available",icon:Fe},{key:"hashtags",label:"Hashtags",icon:oe},{key:"sounds",label:"Sounds",icon:_e}];const _blNormSong=v=>String(v||"").toLowerCase().replace(/[^a-z0-9\s]/g," ").replace(/\s+/g," ").trim();const _blIsExactSong=(song,q)=>{const nq=_blNormSong(q);if(!nq||!song)return!1;const nt=_blNormSong(song.title),na=_blNormSong(song.artist);if(!nt)return!1;return nt===nq||(na&&(`${nt} ${na}`===nq||`${na} ${nt}`===nq))};const _blIsPh=v=>{if(!v||typeof v!=="string")return!0;const t=v.trim().replace(/^@+/,"").toLowerCase();return!t||!/[\p{L}\p{N}]/u.test(t)||["user","users","anonymous","banterlore member","banterlore_member","banterlore user","banterlore_user","member","creator","live creator","banterlore creator","banterlore_creator","banterlore artist","banterlore_artist","loading","loading...","unknown","guest","someone","null","undefined"].includes(t)},_blCleanNm=(dn,un,fb="BanterLore Member")=>{const fbs=String(fb||"").trim();const safeFb=(!fbs||/^(?:(?:banterlore\s+|live\s+)?creator|loading(?:\.{3})?|member|user)$/i.test(fbs))?"BanterLore Member":fbs;if(typeof window<"u"&&typeof window.__banterLoreCleanName==="function")return window.__banterLoreCleanName(dn,un,safeFb);const a=!_blIsPh(dn)?String(dn).trim():"";if(a)return a;const b=typeof un==="string"?un.trim().replace(/^@+/,""):"";return!_blIsPh(b)?b:safeFb};function yr({user:s,onNavigate:N,onMessage:DM}){const{user:_me}=hr();const[_lvTick,_setLvTick]=f.useState(0);f.useEffect(()=>{const fn=()=>_setLvTick(x=>x+1);window.addEventListener("banterlore:live-map-updated",fn);return()=>window.removeEventListener("banterlore:live-map-updated",fn);},[]);const _liveSt=(typeof window<"u"&&window.__BL_LIVE_STORE)?(window.__BL_LIVE_STORE.getLiveStreamForUser(s.user_id)||window.__BL_LIVE_STORE.getLiveStreamForUser(s.id)):null;const _nm=_blCleanNm(s.display_name,s.username,"BanterLore Member");const _canDm=!!DM&&(!_me||(_me.id!==s.user_id&&_me.id!==s.id));return e.jsxDEV("div",{role:"button",tabIndex:0,onClick:()=>N(s.user_id||s.id),className:"p-3 sm:p-3.5 rounded-2xl bg-card border border-border/60 hover:border-primary/40 hover:bg-muted/20 transition-all text-left shadow-xs cursor-pointer flex items-start gap-3 w-full max-w-full min-w-0 box-border overflow-hidden active:scale-[0.99]",children:[e.jsxDEV(He,{userId:s.user_id||s.id,src:s.avatar_url,name:_nm,size:44,className:"w-11 h-11 rounded-full shrink-0 ring-1 ring-border/50 mt-0.5"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:99,columnNumber:7},this),e.jsxDEV("div",{className:"min-w-0 flex-1 flex flex-col justify-center overflow-hidden",children:[e.jsxDEV("div",{className:"flex items-center gap-1.5 flex-wrap",children:[e.jsxDEV("span",{className:"text-sm font-bold text-foreground leading-snug break-words",children:_nm},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:109,columnNumber:11},this),e.jsxDEV(Je,{isArtist:s.is_artist,isVerified:s.is_verified,size:14,className:"shrink-0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:112,columnNumber:11},this),_liveSt&&e.jsxDEV("button",{type:"button",onClick:ev=>{ev.stopPropagation();if(typeof window<"u"&&typeof window.__banterLoreOpenLiveStream==="function"){window.__banterLoreOpenLiveStream(_liveSt);return}N(s.user_id||s.id)},className:"inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-rose-600 text-white text-[9px] font-black tracking-wider uppercase shadow-[0_0_10px_rgba(244,63,94,0.85)] animate-pulse shrink-0",children:[e.jsxDEV("span",{className:"w-1.5 h-1.5 rounded-full bg-white"},void 0,!1),"LIVE"]},void 0,!0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:108,columnNumber:9},this),e.jsxDEV("div",{onClick:S=>S.stopPropagation(),className:"mt-1.5 flex items-center gap-1.5 flex-wrap max-w-full",children:[e.jsxDEV(Ke,{targetUserId:s.user_id,compact:!0},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:125,columnNumber:11},this),_canDm&&e.jsxDEV("button",{type:"button","aria-label":`Message ${_nm}`,onClick:ev=>{ev.stopPropagation(),DM(s.user_id||s.id)},className:"h-6 px-2.5 rounded-full bg-emerald-600/15 hover:bg-emerald-600/25 border border-emerald-500/35 text-emerald-600 dark:text-emerald-400 text-[10px] font-semibold tracking-tight flex items-center gap-1 shrink-0 whitespace-nowrap active:scale-95 transition-all cursor-pointer",children:[e.jsxDEV("svg",{viewBox:"0 0 24 24",width:11,height:11,fill:"none",stroke:"currentColor",strokeWidth:2.2,strokeLinecap:"round",strokeLinejoin:"round",children:e.jsxDEV("path",{d:"M7.9 20A9 9 0 1 0 4 16.1L2 22Z"},void 0,!1)},void 0,!1),e.jsxDEV("span",{children:"Message"},void 0,!1)]},void 0,!0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:121,columnNumber:9},this),e.jsxDEV("div",{className:"mt-2 text-[11px] text-muted-foreground font-medium flex items-center flex-nowrap gap-1.5 overflow-x-auto",children:[e.jsxDEV("span",{className:"whitespace-nowrap",children:[s.following_count??0," Following"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:130,columnNumber:11},this),e.jsxDEV("span",{className:"text-border",children:"|"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:131,columnNumber:11},this),e.jsxDEV("span",{className:"whitespace-nowrap",children:[s.followers_count??0," Followers"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:132,columnNumber:11},this),e.jsxDEV("span",{className:"text-border",children:"|"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:133,columnNumber:11},this),e.jsxDEV("span",{className:"whitespace-nowrap",children:[s.subscribers_count??0," Subscribers"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:134,columnNumber:11},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:129,columnNumber:9},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:106,columnNumber:7},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:95,columnNumber:5},this)}function Er({post:s,onOpenPost:N,onOpenUser:S}){
  var o;
  const {user:_me}=hr();
  const _reqAuth=_blUseRequireAuth();
  const x=ee(((o=s.media_urls)==null?void 0:o[0])||s.media_url||s.thumbnail_url),
    p=s.post_type==="video",
    d=s.post_type==="text"||(!x&&!!s.caption),
    u=s.post_type==="song",
    _mUrls=(Array.isArray(s.media_urls)&&s.media_urls.length>0)?s.media_urls:(s.media_url?[s.media_url]:[]),
    _isMultiPhoto=!p&&!d&&!u&&_mUrls.length>1,
    _isSinglePhoto=!p&&!d&&!u&&!_isMultiPhoto&&(_mUrls.length===1||!!x),
    _fbGrid=typeof window<"u"?window.__BanterLoreFacebookPhotoGrid:null,
    m=f.useRef(null),
    _songAudioRef=f.useRef(null),
    _inViewRef=f.useRef(!1),
    c=f.useRef(null),
    [C,n]=f.useState(!1),
    [_vidMuted,_setVidMuted]=f.useState(!1),
    [_songPlaying,_setSongPlaying]=f.useState(!1),
    [isLiked,setIsLiked]=f.useState(Boolean(s._isLiked)),
    [likesCount,setLikesCount]=f.useState(Number(s.likes_count||0)),
    [isReposted,setIsReposted]=f.useState(Boolean(s._isReposted)),
    [repostsCount,setRepostsCount]=f.useState(Number(s.reposts_count||0)),
    [commentsCount,setCommentsCount]=f.useState(Number(s.comments_count||0)),
    [commentsOpen,setCommentsOpen]=f.useState(!1),
    [commentsMounted,setCommentsMounted]=f.useState(!1),
    [_liveProf,_setLiveProf]=f.useState(null),_disp=_blCleanNm((_liveProf&&_liveProf.display_name)||s.display_name||s.artist_name,(_liveProf&&_liveProf.username)||s.username,"BanterLore Member"),
    _un=typeof s.username==="string"&&!_blIsPh(s.username)?s.username.trim().replace(/^@+/,""):"",
    _mediaKey=`search-post-${s.id}`;

  const _tryPlayVid=f.useCallback(()=>{
    const B=m.current;
    if(!B)return;
    window.dispatchEvent(new CustomEvent("banterlore-search-active-media",{detail:{id:_mediaKey}}));
    B.muted=!1;
    B.play().then(()=>{_setVidMuted(!1);n(!0)}).catch(()=>{
      B.muted=!0;
      _setVidMuted(!0);
      B.play().then(()=>n(!0)).catch(()=>n(!1));
    });
  },[_mediaKey]);

  f.useEffect(()=>{
    setIsLiked(Boolean(s._isLiked));
    setLikesCount(Number(s.likes_count||0));
    setIsReposted(Boolean(s._isReposted));
    setRepostsCount(Number(s.reposts_count||0));
    setCommentsCount(Number(s.comments_count||0));
  },[s.id,s._isLiked,s.likes_count,s._isReposted,s.reposts_count,s.comments_count]);
  f.useEffect(()=>{if(!s.user_id||(_disp&&!_blIsPh(_disp)))return;let alive=!0;(async()=>{try{const rr=await g.rpc("get_public_profile",{_user_id:s.user_id});const rd=rr&&rr.data,row=Array.isArray(rd)?rd[0]:rd;if(alive&&row&&(row.display_name||row.username))_setLiveProf(row)}catch{}})();return()=>{alive=!1}},[s.user_id,_disp]);

  f.useEffect(()=>{
    const _soc=(typeof window<"u"&&typeof window.__banterLoreGetSocial==="function")?window.__banterLoreGetSocial(s.id,_me&&_me.id):null;
    if(_soc&&_soc.mutatedAt&&(Date.now()-_soc.mutatedAt<3e4)){
      if(typeof _soc.liked==="boolean")setIsLiked(_soc.liked);
      if(typeof _soc.likeCount==="number")setLikesCount(_soc.likeCount);
      if(typeof _soc.reposted==="boolean")setIsReposted(_soc.reposted);
      if(typeof _soc.repostCount==="number")setRepostsCount(_soc.repostCount);
      if(typeof _soc.commentCount==="number")setCommentsCount(_soc.commentCount);
    }
    const onLike=ev=>{
      const dt=ev.detail;
      if(dt&&dt.postId===s.id){
        if(typeof dt.liked==="boolean")setIsLiked(dt.liked);
        if(typeof dt.likeCount==="number")setLikesCount(dt.likeCount);
      }
    };
    const onRepost=ev=>{
      const dt=ev.detail;
      if(dt&&dt.postId===s.id){
        if(typeof dt.reposted==="boolean")setIsReposted(dt.reposted);
        if(typeof dt.repostCount==="number")setRepostsCount(dt.repostCount);
      }
    };
    const onComment=ev=>{
      const dt=ev.detail;
      if(dt&&dt.postId===s.id&&typeof dt.commentCount==="number"){
        setCommentsCount(dt.commentCount);
      }
    };
    const _unsubSocial=(typeof window<"u"&&typeof window.__banterLoreSubscribeSocial==="function")
      ?window.__banterLoreSubscribeSocial(s.id,st=>{
        if(!st)return;
        if(typeof st.liked==="boolean")setIsLiked(st.liked);
        if(typeof st.likeCount==="number")setLikesCount(st.likeCount);
        if(typeof st.reposted==="boolean")setIsReposted(st.reposted);
        if(typeof st.repostCount==="number")setRepostsCount(st.repostCount);
        if(typeof st.commentCount==="number")setCommentsCount(st.commentCount);
      }):null;
    window.addEventListener("banterlore-like-changed",onLike);
    window.addEventListener("banterlore-repost-changed",onRepost);
    window.addEventListener("banterlore-comment-changed",onComment);
    return ()=>{
      _unsubSocial&&_unsubSocial();
      window.removeEventListener("banterlore-like-changed",onLike);
      window.removeEventListener("banterlore-repost-changed",onRepost);
      window.removeEventListener("banterlore-comment-changed",onComment);
    };
  },[s.id,_me&&_me.id]);

  f.useEffect(()=>{
    if(!p||!x)return;
    const w=c.current,B=m.current;
    if(!w||!B)return;
    const pauseVid=()=>{try{B.pause()}catch(_){}n(!1)};
    const onOther=ev=>{if(ev&&ev.detail&&ev.detail.id!==_mediaKey)pauseVid()};
    const onVis=()=>{if(document.hidden)pauseVid()};
    window.addEventListener("banterlore-search-active-media",onOther);
    window.addEventListener("banterlore-pause-all-media",pauseVid);
    window.addEventListener("banterlore-stop-all-media",pauseVid);
    document.addEventListener("visibilitychange",onVis);
    const G=new IntersectionObserver(Q=>{
      Q.forEach(te=>{
        if(te.isIntersecting&&te.intersectionRatio>=0.5){
          _inViewRef.current=!0;
          _tryPlayVid();
        }else{
          _inViewRef.current=!1;
          pauseVid();
        }
      });
    },{threshold:[0,0.5,0.85]});
    G.observe(w);
    return()=>{
      G.disconnect();
      _inViewRef.current=!1;
      window.removeEventListener("banterlore-search-active-media",onOther);
      window.removeEventListener("banterlore-pause-all-media",pauseVid);
      window.removeEventListener("banterlore-stop-all-media",pauseVid);
      document.removeEventListener("visibilitychange",onVis);
      pauseVid();
    };
  },[p,x,_mediaKey,_tryPlayVid]);

  f.useEffect(()=>{
    if(!u||!s.audio_url)return;
    const w=c.current,au=_songAudioRef.current;
    if(!w||!au)return;
    const pauseSong=()=>{try{au.pause()}catch(_){}_setSongPlaying(!1)};
    const onOther=ev=>{if(ev&&ev.detail&&ev.detail.id!==_mediaKey)pauseSong()};
    const onVis=()=>{if(document.hidden)pauseSong()};
    window.addEventListener("banterlore-search-active-media",onOther);
    window.addEventListener("banterlore-pause-all-media",pauseSong);
    window.addEventListener("banterlore-stop-all-media",pauseSong);
    document.addEventListener("visibilitychange",onVis);
    const G=new IntersectionObserver(Q=>{
      Q.forEach(te=>{
        if(te.isIntersecting&&te.intersectionRatio>=0.5){
          window.dispatchEvent(new CustomEvent("banterlore-search-active-media",{detail:{id:_mediaKey}}));
          au.muted=!1;
          au.play().then(()=>_setSongPlaying(!0)).catch(()=>{
            au.muted=!0;
            au.play().then(()=>_setSongPlaying(!0)).catch(()=>_setSongPlaying(!1));
          });
        }else{
          pauseSong();
        }
      });
    },{threshold:[0,0.5,0.85]});
    G.observe(w);
    return()=>{
      G.disconnect();
      window.removeEventListener("banterlore-search-active-media",onOther);
      window.removeEventListener("banterlore-pause-all-media",pauseSong);
      window.removeEventListener("banterlore-stop-all-media",pauseSong);
      document.removeEventListener("visibilitychange",onVis);
      pauseSong();
    };
  },[u,s.audio_url,_mediaKey]);

  f.useEffect(()=>{
    if(!s.id)return;
    const w=c.current;
    if(!w)return;
    let rec=!1;
    const obs=new IntersectionObserver(ents=>{
      ents.forEach(en=>{
        if(en.isIntersecting&&!rec){
          rec=!0;
          try{
            if(window.__banterLoreRecordPostView){
              window.__banterLoreRecordPostView(s.id,s.post_type||"post");
            }else{
              const uId=_me?_me.id:null;
              const devId=(typeof window<"u"&&(localStorage.getItem("bl_device_id")||localStorage.getItem("banterlore_device_id")))||"guest";
              (async()=>{
                let ok=!1;
                try{const{error:re}=await g.rpc("record_post_view",{p_post_id:String(s.id),p_viewer_id:uId,p_device_id:devId,p_post_type:s.post_type||"post"});if(!re)ok=!0}catch(_){}
                if(!ok){try{await g.from("post_views").insert({post_id:s.id,viewer_id:uId,device_id:devId,post_type:s.post_type||"post"})}catch(_){}}
              })();
            }
          }catch(_){}
        }
      });
    },{threshold:[0.35]});
    obs.observe(w);
    return()=>obs.disconnect();
  },[s.id,_me]);

  const toggleLike=async ev=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    if(!_reqAuth())return;
    const prevL=isLiked,prevC=likesCount;
    const nl=!prevL;
    const nc=nl?prevC+1:Math.max(0,prevC-1);
    const cType=s.post_type==="song"?"song":"post";
    setIsLiked(nl);
    setLikesCount(nc);
    try{
      if(typeof window<"u"&&typeof window.__banterLoreToggleLike==="function"){
        const res=await window.__banterLoreToggleLike({
          postId:s.id,
          contentType:cType,
          ownerId:s.user_id,
          userId:_me.id,
          currentlyLiked:prevL,
          currentCount:prevC
        });
        if(res&&!res.ok){
          setIsLiked(prevL);
          setLikesCount(prevC);
        }else if(nl&&s.user_id&&s.user_id!==_me.id&&window.__banterLoreNotifySocial){
          window.__banterLoreNotifySocial({
            recipientId:s.user_id,
            actorId:_me.id,
            eventType:"like",
            title:"New Like",
            buildMessage:lbl=>`${lbl} liked your ${cType}`,
            actionUrl:`/post/${s.id}?type=${cType}&actor=${_me.id}`,
            eventId:s.id
          });
        }
        return;
      }
      if(window.__banterLoreUpdateSocial){
        window.__banterLoreUpdateSocial(s.id,{liked:nl,likeCount:nc,mutatedAt:Date.now()},_me.id);
      }
      window.dispatchEvent(new CustomEvent("banterlore-like-changed",{
        detail:{postId:s.id,liked:nl,likeCount:nc,userId:_me.id}
      }));
      const _mids=(typeof window<"u"&&window.__banterLoreGetAllMyIds)?await window.__banterLoreGetAllMyIds(_me.id):(window.__banterLoreGetMyIds?window.__banterLoreGetMyIds(_me.id):[_me.id]);
      if(!nl){
        await g.from("reactions").delete().in("user_id",_mids).eq("content_id",s.id).eq("reaction_type","love");
      }else{
        try{window.__banterLoreRecordPostView&&window.__banterLoreRecordPostView(s.id,cType,{force:!0,viewerId:_me.id})}catch(_){}
        await g.from("reactions").delete().in("user_id",_mids).eq("content_id",s.id).eq("reaction_type","love");
        let{error:ie}=await g.from("reactions").insert({
          user_id:_me.id,
          content_id:s.id,
          content_type:cType,
          reaction_type:"love"
        });
        if(ie&&(ie.code==="23503"||ie.code==="42501")&&window.__banterLoreResolveProfileId){
          const _pid=await window.__banterLoreResolveProfileId(_me.id);
          if(_pid&&_pid!==_me.id){
            const r2=await g.from("reactions").insert({user_id:_pid,content_id:s.id,content_type:cType,reaction_type:"love"});
            ie=r2.error;
          }
        }
        if(ie&&ie.code!=="23505"){
          setIsLiked(prevL);
          setLikesCount(prevC);
          return;
        }
        if(s.user_id&&s.user_id!==_me.id&&window.__banterLoreNotifySocial){
          window.__banterLoreNotifySocial({
            recipientId:s.user_id,
            actorId:_me.id,
            eventType:"like",
            title:"New Like",
            buildMessage:lbl=>`${lbl} liked your ${cType}`,
            actionUrl:`/post/${s.id}?type=${cType}&actor=${_me.id}`,
            eventId:s.id
          });
        }
      }
    }catch(err){
      console.warn("[Search] like error:",err);
      setIsLiked(prevL);
      setLikesCount(prevC);
    }
  };

  const toggleRepost=async ev=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    if(!_reqAuth())return;
    const nr=!isReposted;
    const nc=nr?repostsCount+1:Math.max(0,repostsCount-1);
    setIsReposted(nr);
    setRepostsCount(nc);
    if(window.__banterLoreUpdateSocial){
      window.__banterLoreUpdateSocial(s.id,{reposted:nr,repostCount:nc},_me.id);
    }
    window.dispatchEvent(new CustomEvent("banterlore-repost-changed",{
      detail:{postId:s.id,reposted:nr,repostCount:nc,userId:_me.id}
    }));
    try{
      const _mids=window.__banterLoreGetMyIds?window.__banterLoreGetMyIds(_me.id):[_me.id];
      if(!nr){
        await g.from("reposts").delete().in("user_id",_mids).eq("post_id",s.id);
      }else{
        await g.from("reposts").delete().in("user_id",_mids).eq("post_id",s.id);
        let{error:ie}=await g.from("reposts").insert({
          user_id:_me.id,
          post_id:s.id
        });
        if(ie&&ie.code==="23503"&&window.__banterLoreResolveProfileId){
          const _pid=await window.__banterLoreResolveProfileId(_me.id);
          if(_pid&&_pid!==_me.id){
            await g.from("reposts").insert({user_id:_pid,post_id:s.id});
          }
        }
        if(s.user_id&&s.user_id!==_me.id&&window.__banterLoreNotifySocial){
          window.__banterLoreNotifySocial({
            recipientId:s.user_id,
            actorId:_me.id,
            eventType:"repost",
            title:"Post Reposted",
            buildMessage:lbl=>`${lbl} reposted your post`,
            actionUrl:`/post/${s.id}?actor=${_me.id}`,
            eventId:s.id
          });
        }
      }
    }catch(err){
      console.warn("[Search] repost error:",err);
    }
  };

  const handleComment=ev=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    if(typeof window<"u"&&typeof window.__BanterLorePostCommentHubSheet==="function"){
      setCommentsMounted(!0);
      setCommentsOpen(!0);
      return;
    }
    if(!_reqAuth())return;
    N(s.id);
  };

  const handleShare=ev=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    const _ctype=s.post_type==="song"?"song":"post";
    const _surl=`https://banterlore.app/s/${_ctype}/${s.id}`;
    const _dlUrl=s.post_type==="text"?null:(s.audio_url||s.media_url||(Array.isArray(s.media_urls)&&s.media_urls[0])||null);
    if(typeof window.__banterLoreOpenShare==="function"){
      window.__banterLoreOpenShare({url:_surl,title:_disp,text:s.caption?(`${s.caption} `):`Check out ${_disp}'s post on BanterLore! `,contentId:s.id,contentType:_ctype,mediaUrl:_dlUrl,displayName:_disp,canDownload:Boolean(_dlUrl),onDownload:_dlUrl?async()=>{try{const a=document.createElement("a");a.href=_dlUrl;a.download="banterlore-media";a.target="_blank";document.body.appendChild(a);a.click();a.remove()}catch{}}:null});
    }else{
      navigator.clipboard.writeText(_surl).catch(()=>{});
    }
  };

  return e.jsxDEV("div",{
    ref:c,
    className:"w-full bg-card text-left min-w-0 box-border",style:{width:"100%",borderRadius:0,borderTop:"1px solid rgba(128,128,128,0.18)",borderBottom:"1px solid rgba(128,128,128,0.18)",boxShadow:"0 1px 3px rgba(0,0,0,0.06)",overflow:"hidden"},
    children:[
      e.jsxDEV("div",{
        className:"px-3.5 py-2.5 flex items-center justify-between gap-2 border-b border-border/15 w-full min-w-0 box-border",
        children:[
          e.jsxDEV("div",{
            className:"flex items-center gap-2.5 min-w-0 flex-1 cursor-pointer group overflow-visible pt-1",
            onClick:()=>S(s.user_id),
            children:[
              e.jsxDEV(He,{
                userId:s.user_id,
                src:s.avatar_url,
                name:_disp,
                size:38,
                className:"w-9 h-9 rounded-full shrink-0 ring-1 ring-border/50 group-hover:ring-primary/50 transition-all"
              },void 0,!1),
              e.jsxDEV("div",{
                className:"min-w-0 flex-1 overflow-hidden",
                children:[
                  e.jsxDEV("div",{
                    className:"flex items-center gap-1.5 flex-wrap",
                    children:[
                      e.jsxDEV("span",{
                        className:"text-xs sm:text-sm font-bold text-foreground leading-snug group-hover:text-primary transition-colors truncate",
                        children:_disp
                      },void 0,!1),
                      e.jsxDEV(Je,{isArtist:s.is_artist,isVerified:s.is_verified,size:13,className:"shrink-0"},void 0,!1)
                    ]
                  },void 0,!0),
                  ((_liveProf&&_liveProf.username&&!_blIsPh(_liveProf.username))?_liveProf.username:_un)?e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate",children:["@",(_liveProf&&_liveProf.username&&!_blIsPh(_liveProf.username))?_liveProf.username:_un]},void 0,!0):null
                ]
              },void 0,!0)
            ]
          },void 0,!0),
          e.jsxDEV("div",{
            onClick:w=>w.stopPropagation(),
            className:"shrink-0",
            children:e.jsxDEV(Ke,{targetUserId:s.user_id,compact:!0},void 0,!1)
          },void 0,!1)
        ]
      },void 0,!0),
      (s.caption&&!d)&&e.jsxDEV("div",{
        className:"px-3.5 py-2 cursor-pointer w-full min-w-0 box-border",
        onClick:()=>N(s.id),
        children:e.jsxDEV("p",{
          className:"text-xs sm:text-sm text-foreground/95 leading-relaxed whitespace-pre-wrap break-words line-clamp-4",
          children:s.caption
        },void 0,!1)
      },void 0,!1),
      e.jsxDEV("div",{
        className:"relative w-full select-none cursor-pointer",
        onClick:()=>{
          if(!(_isMultiPhoto&&_fbGrid))N(s.id);
        },
        children:d?e.jsxDEV("div",{
          style:{padding:"8px 16px",width:"100%",boxSizing:"border-box"},
          children:e.jsxDEV("div",{
            className:"flex flex-col items-center justify-center text-center",
            style:{background:br(s.bg_color,s.id),width:"100%",minHeight:"150px",maxHeight:"240px",padding:"24px",borderRadius:"16px",boxSizing:"border-box",boxShadow:"0 2px 8px rgba(0,0,0,0.08)"},
            children:e.jsxDEV("p",{
              className:"text-white text-base sm:text-lg font-semibold leading-relaxed drop-shadow-md break-words max-w-lg line-clamp-6",
              children:s.caption||"Text post"
            },void 0,!1)
          },void 0,!1)
        },void 0,!1)
        :(_isMultiPhoto&&_fbGrid)?e.jsxDEV(_fbGrid,{
          urls:_mUrls,
          fallbackUrl:x,
          alt:s.caption||"Photo",
          authorName:_disp,
          authorAvatar:s.avatar_url,
          caption:s.caption,
          postId:s.id,
          post:s,
          compact:!0,
          onTap:()=>N(s.id)
        },void 0,!1)
        :u?e.jsxDEV("div",{
          className:"relative w-full flex flex-col items-center justify-center py-5 px-4 bg-gradient-to-b from-primary/10 via-background to-background",
          children:[
            s.audio_url&&e.jsxDEV("audio",{ref:_songAudioRef,src:ee(s.audio_url),loop:!0,playsInline:!0,preload:"auto"},void 0,!1),
            e.jsxDEV("div",{
              className:"relative w-28 h-28 rounded-2xl overflow-hidden shadow-xl ring-2 ring-primary/30",
              children:[
                x?e.jsxDEV("img",{
                  src:x,
                  alt:"",
                  className:"w-full h-full object-cover",
                  loading:"lazy",
                  decoding:"async"
                },void 0,!1):e.jsxDEV("div",{
                  className:"w-full h-full flex items-center justify-center bg-primary/15 text-primary",
                  children:e.jsxDEV(se,{size:34},void 0,!1)
                },void 0,!1),
                _songPlaying&&e.jsxDEV("div",{
                  className:"absolute inset-0 bg-black/35 flex items-center justify-center gap-1 backdrop-blur-[1px]",
                  children:[
                    e.jsxDEV("span",{className:"w-1 h-3.5 bg-white rounded-full animate-pulse"},void 0,!1),
                    e.jsxDEV("span",{className:"w-1 h-6 bg-white rounded-full animate-pulse delay-75"},void 0,!1),
                    e.jsxDEV("span",{className:"w-1 h-2.5 bg-white rounded-full animate-pulse delay-150"},void 0,!1)
                  ]
                },void 0,!0)
              ]
            },void 0,!0),
            e.jsxDEV("div",{
              className:"mt-2.5 text-center",
              children:e.jsxDEV("p",{className:"text-sm font-bold text-foreground truncate max-w-xs",children:s.caption||"Song"},void 0,!1)
            },void 0,!1)
          ]
        },void 0,!0)
        :x?e.jsxDEV("div",{
          style:{position:"relative",width:"100%",height:p?"300px":"310px",maxHeight:p?"42vh":"44vh",backgroundColor:"#000000",display:"flex",alignItems:"center",justifyContent:"center",overflow:"hidden",borderRadius:0},
          children:p?e.jsxDEV(e.Fragment,{
            children:[
              e.jsxDEV(Nr,{
                ref:m,
                src:x,
                poster:s.thumbnail_url||void 0,
                className:"w-full h-full object-cover block",
                containerClassName:"relative w-full h-full flex items-center justify-center bg-black overflow-hidden",
                style:{width:"100%",height:"100%",maxHeight:"42vh",objectFit:"cover",display:"block"},
                playsInline:!0,
                muted:_vidMuted,
                loop:!0,
                preload:"none",
                onReady:()=>{if(_inViewRef.current&&m.current&&m.current.paused)_tryPlayVid()}
              },void 0,!1),
              !C&&e.jsxDEV("div",{
                className:"absolute inset-0 flex items-center justify-center pointer-events-none bg-black/25",
                children:e.jsxDEV("div",{
                  className:"w-11 h-11 rounded-full bg-black/60 text-white flex items-center justify-center ring-1 ring-white/20 shadow-lg",
                  children:e.jsxDEV(ye,{size:18,fill:"white",className:"ml-0.5"},void 0,!1)
                },void 0,!1)
              },void 0,!1),
              e.jsxDEV("button",{
                type:"button",
                "aria-label":_vidMuted?"Unmute video":"Mute video",
                onClick:ev=>{
                  ev.stopPropagation();
                  const nextM=!_vidMuted;
                  _setVidMuted(nextM);
                  if(m.current){
                    m.current.muted=nextM;
                    if(!nextM&&m.current.paused)m.current.play().then(()=>n(!0)).catch(()=>{});
                  }
                },
                style:{position:"absolute",bottom:"10px",right:"10px",zIndex:20,width:"34px",height:"34px",borderRadius:"9999px",backgroundColor:"rgba(0,0,0,0.62)",color:"#ffffff",border:"1px solid rgba(255,255,255,0.24)",display:"flex",alignItems:"center",justifyContent:"center",cursor:"pointer"},
                children:_vidMuted?e.jsxDEV("svg",{width:15,height:15,viewBox:"0 0 24 24",fill:"none",stroke:"currentColor",strokeWidth:2.2,strokeLinecap:"round",strokeLinejoin:"round",children:[e.jsxDEV("polygon",{points:"11 5 6 9 2 9 2 15 6 15 11 19 11 5"},void 0,!1),e.jsxDEV("line",{x1:"23",y1:"9",x2:"17",y2:"15"},void 0,!1),e.jsxDEV("line",{x1:"17",y1:"9",x2:"23",y2:"15"},void 0,!1)]},void 0,!0):e.jsxDEV("svg",{width:15,height:15,viewBox:"0 0 24 24",fill:"none",stroke:"currentColor",strokeWidth:2.2,strokeLinecap:"round",strokeLinejoin:"round",children:[e.jsxDEV("polygon",{points:"11 5 6 9 2 9 2 15 6 15 11 19 11 5"},void 0,!1),e.jsxDEV("path",{d:"M15.54 8.46a5 5 0 0 1 0 7.07"},void 0,!1),e.jsxDEV("path",{d:"M19.07 4.93a10 10 0 0 1 0 14.14"},void 0,!1)]},void 0,!0)
              },void 0,!1)
            ]
          },void 0,!0)
          :e.jsxDEV("img",{
            src:_mUrls[0]||x,
            alt:s.caption||"Photo",
            style:{width:"100%",height:"100%",objectFit:"cover",display:"block",userSelect:"none",borderRadius:0},
            loading:"lazy",
            decoding:"async"
          },void 0,!1)
        },void 0,!1):null
      },void 0,!1),
      e.jsxDEV("div",{
        className:"w-full border-t border-border/15 bg-card",
        children:[
          (likesCount>0||commentsCount>0||repostsCount>0)&&e.jsxDEV("div",{
            className:"px-3.5 py-1.5 flex items-center justify-between text-[11px] text-muted-foreground border-b border-border/10",
            children:[
              e.jsxDEV("div",{
                className:"flex items-center gap-3",
                children:[
                  likesCount>0&&e.jsxDEV("span",{children:`${likesCount} ${likesCount===1?"like":"likes"}`},void 0,!1),
                  repostsCount>0&&e.jsxDEV("span",{children:`${repostsCount} ${repostsCount===1?"repost":"reposts"}`},void 0,!1)
                ].filter(Boolean)
              },void 0,!0),
              commentsCount>0&&e.jsxDEV("button",{type:"button",onClick:handleComment,className:"hover:text-foreground hover:underline cursor-pointer",children:`${commentsCount} ${commentsCount===1?"comment":"comments"}`},void 0,!1)
            ]
          },void 0,!0),
          e.jsxDEV("div",{
            className:"flex items-center justify-around py-2 px-1 text-xs font-semibold text-muted-foreground",
            children:[
              e.jsxDEV("button",{
                type:"button",
                onClick:toggleLike,
                className:`flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-muted/40 active:scale-95 transition-all cursor-pointer ${isLiked?"text-rose-500 font-bold":"hover:text-foreground"}`,
                children:[
                  e.jsxDEV(_blHeart,{size:16,className:isLiked?"fill-rose-500 text-rose-500":""},void 0,!1),
                  e.jsxDEV("span",{children:isLiked?"Liked":"Like"},void 0,!1)
                ]
              },void 0,!0),
              e.jsxDEV("button",{
                type:"button",
                onClick:handleComment,
                className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-muted/40 hover:text-foreground active:scale-95 transition-all cursor-pointer",
                children:[
                  e.jsxDEV(_blComment,{size:16},void 0,!1),
                  e.jsxDEV("span",{children:"Comment"},void 0,!1)
                ]
              },void 0,!0),
              e.jsxDEV("button",{
                type:"button",
                onClick:toggleRepost,
                className:`flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-muted/40 active:scale-95 transition-all cursor-pointer ${isReposted?"text-emerald-500 font-bold":"hover:text-foreground"}`,
                children:[
                  e.jsxDEV(_blRepost,{size:16,className:isReposted?"text-emerald-500":""},void 0,!1),
                  e.jsxDEV("span",{children:isReposted?"Reposted":"Repost"},void 0,!1)
                ]
              },void 0,!0),
              e.jsxDEV("button",{
                type:"button",
                onClick:handleShare,
                className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-muted/40 hover:text-foreground active:scale-95 transition-all cursor-pointer",
                children:[
                  e.jsxDEV(_blShare,{size:16},void 0,!1),
                  e.jsxDEV("span",{children:"Share"},void 0,!1)
                ]
              },void 0,!0)
            ]
          },void 0,!0)
        ]
      },void 0,!0),
      (commentsMounted&&typeof window<"u"&&typeof window.__BanterLorePostCommentHubSheet==="function")&&e.jsxDEV(window.__BanterLorePostCommentHubSheet,{
        open:commentsOpen,
        onOpenChange:setCommentsOpen,
        contentId:s.id,
        contentType:s.post_type==="song"?"song":"post",
        caption:s.caption,
        likeCount:likesCount,
        commentCount:commentsCount,
        repostCount:repostsCount,
        creatorId:s.user_id,
        creatorName:_disp,
        onSelectCreatorPost:pObj=>{pObj&&pObj.id&&N(pObj.id)},
        initialTab:"comments"
      },void 0,!1)
    ]
  },void 0,!0);
}function jr({song:s,onSelect:N}){const S=f.useRef(null),x=f.useRef(null),[p,d]=f.useState(!1),_sid=`search-song-${s.id}`;return f.useEffect(()=>{const u=x.current,m=S.current;if(!u||!m||!s.audio_url)return;const stopSong=()=>{try{m.pause()}catch(_){}d(!1)},onOther=ev=>{if(ev&&ev.detail&&ev.detail.id!==_sid)stopSong()},onVis=()=>{if(document.hidden)stopSong()};window.addEventListener("banterlore-search-active-media",onOther);window.addEventListener("banterlore-pause-all-media",stopSong);window.addEventListener("banterlore-stop-all-media",stopSong);document.addEventListener("visibilitychange",onVis);const c=new IntersectionObserver(C=>{C.forEach(n=>{if(n.isIntersecting&&n.intersectionRatio>=.5){window.dispatchEvent(new CustomEvent("banterlore-search-active-media",{detail:{id:_sid}}));m.muted=!1;m.play().then(()=>d(!0)).catch(()=>{m.muted=!0,m.play().then(()=>d(!0)).catch(()=>d(!1))})}else stopSong()})},{threshold:[0,.5,.9]});return c.observe(u),()=>{c.disconnect(),window.removeEventListener("banterlore-search-active-media",onOther),window.removeEventListener("banterlore-pause-all-media",stopSong),window.removeEventListener("banterlore-stop-all-media",stopSong),document.removeEventListener("visibilitychange",onVis),stopSong()}},[s.audio_url,_sid]),e.jsxDEV("div",{ref:x,onClick:N,className:"flex items-center gap-3.5 p-3 rounded-2xl bg-card border border-primary/25 hover:border-primary/50 hover:bg-muted/20 transition-all text-left shadow-xs cursor-pointer group w-full max-w-full min-w-0 box-border overflow-hidden",children:[s.audio_url&&e.jsxDEV("audio",{ref:S,src:s.audio_url,loop:!0,preload:"auto"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:395,columnNumber:9},this),e.jsxDEV("div",{className:"relative w-14 h-14 rounded-xl overflow-hidden shrink-0 bg-muted ring-1 ring-primary/30",children:[s.image_url?e.jsxDEV("img",{src:s.image_url,alt:"",className:"w-full h-full object-cover group-hover:scale-105 transition-transform duration-300",loading:"eager",decoding:"sync"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:401,columnNumber:11},this):e.jsxDEV("div",{className:"w-full h-full flex items-center justify-center bg-primary/10 text-primary",children:e.jsxDEV(se,{size:22},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:409,columnNumber:13},this)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:408,columnNumber:11},this),p?e.jsxDEV("div",{className:"absolute inset-0 bg-black/40 flex items-center justify-center gap-1 backdrop-blur-[1px]",children:[e.jsxDEV("span",{className:"w-1 h-3 bg-primary rounded-full animate-pulse"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:416,columnNumber:13},this),e.jsxDEV("span",{className:"w-1 h-5 bg-primary rounded-full animate-pulse delay-75"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:417,columnNumber:13},this),e.jsxDEV("span",{className:"w-1 h-2 bg-primary rounded-full animate-pulse delay-150"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:418,columnNumber:13},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:415,columnNumber:11},this):e.jsxDEV("div",{className:"absolute inset-0 bg-black/25 group-hover:bg-black/35 flex items-center justify-center transition-colors",children:e.jsxDEV(ye,{size:16,fill:"white",className:"text-white ml-0.5 opacity-90 group-hover:opacity-100"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:422,columnNumber:13},this)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:421,columnNumber:11},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:399,columnNumber:7},this),e.jsxDEV("div",{className:"min-w-0 flex-1",children:[e.jsxDEV("div",{className:"flex items-center gap-1.5 mb-0.5 flex-wrap",children:[e.jsxDEV("span",{className:"inline-flex items-center gap-1 px-1.5 py-0.5 rounded-full bg-emerald-500/15 text-emerald-600 dark:text-emerald-400 border border-emerald-500/30 text-[8px] font-heading font-bold uppercase tracking-wider",children:[e.jsxDEV("span",{className:"w-1.5 h-1.5 rounded-full bg-emerald-500"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:431,columnNumber:13},this),e.jsxDEV("span",{children:"AVAILABLE"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:432,columnNumber:13},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:430,columnNumber:11},this),s.style&&e.jsxDEV("span",{className:"text-[10px] text-muted-foreground uppercase tracking-wider",children:["• ",s.style]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:435,columnNumber:13},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:429,columnNumber:9},this),e.jsxDEV("p",{className:"text-xs sm:text-sm font-bold text-foreground truncate group-hover:text-primary transition-colors",children:s.title},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:440,columnNumber:9},this),e.jsxDEV("p",{className:"text-[11px] sm:text-xs text-muted-foreground truncate flex items-center gap-1",children:[e.jsxDEV("span",{children:s.artist||"Banterlore Artist"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:444,columnNumber:11},this),s.artistOnBanterlore&&e.jsxDEV(xr,{size:13,className:"shrink-0"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:445,columnNumber:39},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:443,columnNumber:9},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:428,columnNumber:7},this)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:389,columnNumber:5},this)}const Ee="banterlore_persisted_search_state",We=()=>{var s,N,S,x,p;try{const d=sessionStorage.getItem(Ee);if(!d)return null;const u=JSON.parse(d);if(!u)return null;const m=Array.isArray((s=u.results)==null?void 0:s.posts)?u.results.posts:[],c=Array.isArray((N=u.results)==null?void 0:N.songs)?u.results.songs:[],C=m.filter(o=>o&&!$e(o)&&!re(o.id,o.user_id)&&(!o.user_id||!Me.includes(o.user_id)&&!we(o.user_id))&&!T(o.media_url)&&o.caption!=="[deleted]"&&o.moderation_status!=="deleted"),n=c.filter(o=>o&&!$e(o)&&!re(o.id,o.user_id)&&(!o.user_id||!Me.includes(o.user_id)&&!we(o.user_id))&&!T(o.audio_url)&&!T(o.image_url));return{query:typeof u.query=="string"?u.query:"",category:u.category||"all",results:{posts:C,users:Array.isArray((S=u.results)==null?void 0:S.users)?u.results.users:[],songs:n,hashtags:Array.isArray((x=u.results)==null?void 0:x.hashtags)?u.results.hashtags:[],sounds:Array.isArray((p=u.results)==null?void 0:p.sounds)?u.results.sounds:[]},autoSuggestion:typeof u.autoSuggestion=="string"?u.autoSuggestion:""}}catch{return null}},U=s=>{var N,S,x,p,d,u,m;try{(((N=s.query)==null?void 0:N.trim().length)>0||(((x=(S=s.results)==null?void 0:S.songs)==null?void 0:x.length)??0)>0||(((d=(p=s.results)==null?void 0:p.users)==null?void 0:d.length)??0)>0||(((m=(u=s.results)==null?void 0:u.posts)==null?void 0:m.length)??0)>0)&&sessionStorage.setItem(Ee,JSON.stringify(s))}catch{}},O=()=>{try{sessionStorage.removeItem(Ee)}catch{}},zr=()=>{var ke,Ce,Ie,Ae,Re;const s=mr(),N=dr(),{user:S}=hr(),x=f.useRef(null),_suggBoxRef=f.useRef(null),[fastSuggestions,setFastSuggestions]=f.useState([]),[showSuggestions,setShowSuggestions]=f.useState(!1),p=(()=>{try{if(sessionStorage.getItem("banterlore_keep_search")==="1"){sessionStorage.removeItem("banterlore_keep_search");return We()}}catch{}O();try{sessionStorage.removeItem("banterlore_from_search")}catch{}return null})(),[d,u]=f.useState(()=>(p==null?void 0:p.query)||""),m=f.useRef((p==null?void 0:p.query)||""),[c,C]=f.useState(()=>(p==null?void 0:p.category)||"all"),[n,o]=f.useState(()=>(p==null?void 0:p.results)||{posts:[],users:[],songs:[],hashtags:[],sounds:[]}),w=f.useRef(n),[B,G]=f.useState(!1),[Q,te]=f.useState([]),[me,Xe]=f.useState([]),[de,Ze]=f.useState([]),[trPosts,setTrPosts]=f.useState([]),[trGroups,setTrGroups]=f.useState([]),[totalPlatformUsers,setTotalPlatformUsers]=f.useState(1),[E,I]=f.useState(()=>(p==null?void 0:p.autoSuggestion)||""),[je,he]=f.useState([]),ie="banterlore-recent-searches",er=()=>{try{const r=localStorage.getItem(ie);r&&he(JSON.parse(r).slice(0,12))}catch{}},rr=r=>{const i=r.trim();if(i)try{const a=localStorage.getItem(ie),j=a?JSON.parse(a):[],V=[i,...j.filter(k=>k.toLowerCase()!==i.toLowerCase())].slice(0,12);localStorage.setItem(ie,JSON.stringify(V)),he(V)}catch{}},sr=()=>{try{localStorage.removeItem(ie)}catch{}he([])};f.useEffect(()=>{m.current=d,d.trim().length>0?U({query:d,category:c,results:n,autoSuggestion:E}):O()},[d,c,n,E]),f.useEffect(()=>{w.current=n},[n]),f.useEffect(()=>{try{const sy=sessionStorage.getItem("banterlore_search_scroll_y");if(sy){sessionStorage.removeItem("banterlore_search_scroll_y");const yv=parseInt(sy,10)||0;yv>0&&setTimeout(()=>window.scrollTo(0,yv),60)}}catch{}},[]),f.useEffect(()=>{if(N.pathname==="/search"){const r=We();r!=null&&r.query&&!m.current&&(u(r.query),m.current=r.query,r.category&&C(r.category),r.results&&(o(r.results),w.current=r.results),r.autoSuggestion&&I(r.autoSuggestion))}},[N.pathname]),f.useEffect(()=>{const r=N.pathname.startsWith("/post/")||N.pathname.startsWith("/user/")||N.pathname.startsWith("/hashtag/")||N.pathname.startsWith("/sound/")||N.pathname.startsWith("/unavailable-song/")||N.pathname.startsWith("/messages");N.pathname!=="/search"&&!r&&(O(),u(""),m.current="",o({posts:[],users:[],songs:[],hashtags:[],sounds:[]}),w.current={posts:[],users:[],songs:[],hashtags:[],sounds:[]},I(""))},[N.pathname]),f.useEffect(()=>{const r=()=>{try{sessionStorage.removeItem("banterlore_keep_search"),sessionStorage.removeItem("banterlore_from_search")}catch{}O(),u(""),m.current="",o({posts:[],users:[],songs:[],hashtags:[],sounds:[]}),w.current={posts:[],users:[],songs:[],hashtags:[],sounds:[]},I("")};return window.addEventListener("banterlore-reset-search",r),()=>{window.removeEventListener("banterlore-reset-search",r);try{if(sessionStorage.getItem("banterlore_keep_search")!=="1"){O(),sessionStorage.removeItem("banterlore_from_search")}}catch{}}},[]),f.useEffect(()=>{const r=i=>{var j;const a=(j=i.detail)==null?void 0:j.postId;a&&o(V=>{const k=V.posts.filter(A=>A.id!==a),W=V.songs.filter(A=>A.id!==a);if(k.length===V.posts.length&&W.length===V.songs.length)return V;const L={...V,posts:k,songs:W};return w.current=L,U({query:m.current,category:c,results:L,autoSuggestion:E}),L})};return window.addEventListener("banterlore-post-deleted",r),window.addEventListener("feed-post-deleted",r),()=>{window.removeEventListener("banterlore-post-deleted",r),window.removeEventListener("feed-post-deleted",r)}},[c,E]),f.useEffect(()=>{const _onFc=ev=>{const dt=ev&&ev.detail;if(!dt||!dt.targetUserId)return;const tid=String(dt.targetUserId),delta=Number(dt.delta)||(dt.following?1:-1),cands=Array.isArray(dt.candidates)?dt.candidates.map(String):[tid];o(prev=>{if(!prev||!Array.isArray(prev.users)||prev.users.length===0)return prev;let chg=!1;const nextUsers=prev.users.map(uRow=>{if(!uRow)return uRow;const uid=String(uRow.user_id||""),pid=String(uRow.id||"");if(uid===tid||pid===tid||cands.includes(uid)||cands.includes(pid)){chg=!0;const nextCnt=typeof dt.followersCount==="number"?Math.max(0,dt.followersCount):Math.max(0,(Number(uRow.followers_count)||0)+delta);return{...uRow,followers_count:nextCnt}}return uRow});if(!chg)return prev;const L={...prev,users:nextUsers};w.current=L;U({query:m.current,category:c,results:L,autoSuggestion:E});return L})};window.addEventListener("banterlore:follow_changed",_onFc);return()=>window.removeEventListener("banterlore:follow_changed",_onFc)},[c,E]),f.useEffect(()=>{er();try{window.dispatchEvent(new Event("banterlore-pause-all-media"))}catch{}(async()=>{const localWatched=(typeof window<"u"&&typeof window.__banterLoreGetWatchedPostIds==="function")?window.__banterLoreGetWatchedPostIds():new Set;let bundleLoaded=!1;try{const{data:bundle,error:bErr}=await g.rpc("get_dynamic_trending_bundle");if(!bErr&&bundle&&typeof bundle=="object"){bundleLoaded=!0;if(bundle.total_users)setTotalPlatformUsers(Math.max(1,Number(bundle.total_users)||1));const bTags=bundle.hashtags||bundle.trending_hashtags;if(Array.isArray(bTags)&&bTags.length>0)te(bTags);const bSearches=bundle.searches||bundle.trending_searches;if(Array.isArray(bSearches)&&bSearches.length>0)Xe(bSearches);const bGroups=bundle.groups||bundle.trending_groups;if(Array.isArray(bGroups)&&bGroups.length>0)setTrGroups(bGroups.map(gr=>({...gr,members_count:gr.members_count??gr.member_count??0})));const bPosts=bundle.posts||bundle.trending_posts;if(Array.isArray(bPosts)&&bPosts.length>0){let cleanedPosts=bPosts.filter(pt=>pt&&pt.id&&!re(pt.id,pt.user_id)&&!T(pt.media_url)).map(pt=>({...pt,watched:Boolean(pt.watched||pt.is_watched||localWatched.has(String(pt.id))),media_url:pt.media_url&&!Y(pt.media_url)?ee(pt.media_url):null,media_urls:Array.isArray(pt.media_urls)?pt.media_urls.map(uUrl=>ee(uUrl)):null,thumbnail_url:pt.thumbnail_url?ee(pt.thumbnail_url):null}));const needPrUids=[...new Set(cleanedPosts.filter(pt=>pt.user_id&&(_blIsPh(pt.display_name)||_blIsPh(pt.username)||String(pt.display_name||"").trim().toLowerCase()==="creator")).map(pt=>pt.user_id))];if(needPrUids.length>0){try{const[rU,rI]=await Promise.all([g.from("profiles").select("id, user_id, display_name, username, avatar_url").in("user_id",needPrUids),g.from("profiles").select("id, user_id, display_name, username, avatar_url").in("id",needPrUids)]);const prLookup=new Map;[...(rU.data||[]),...(rI.data||[])].forEach(pr=>{if(!pr)return;pr.user_id&&prLookup.set(pr.user_id,pr);pr.id&&prLookup.set(pr.id,pr)});const missPr=needPrUids.filter(uid=>!prLookup.has(uid));if(missPr.length>0){await Promise.all(missPr.map(async uid=>{try{const rr=await g.rpc("get_public_profile",{_user_id:uid});const rd=rr&&rr.data,row=Array.isArray(rd)?rd[0]:rd;if(row){row.user_id&&prLookup.set(row.user_id,row);row.id&&prLookup.set(row.id,row);if(!prLookup.has(uid))prLookup.set(uid,row)}}catch{}}))}cleanedPosts=cleanedPosts.map(pt=>{const pr=prLookup.get(pt.user_id);if(!pr)return{...pt,display_name:_blCleanNm(pt.display_name,pt.username,"BanterLore Member")};return{...pt,display_name:_blCleanNm(pr.display_name,pr.username,pt.display_name||"BanterLore Member"),username:!_blIsPh(pr.username)?pr.username:(pt.username||null),avatar_url:pr.avatar_url||pt.avatar_url||null}})}catch{}}cleanedPosts.sort((a,b)=>(a.watched===b.watched?0:a.watched?1:-1)||((b.trend_score||0)-(a.trend_score||0)));setTrPosts(cleanedPosts)}}}catch{}if(!bundleLoaded){const[r,i,{count:uCount},{data:pubGrps},{data:rawPosts},{data:myViews}]=await Promise.all([g.from("hashtags").select("name, use_count").order("use_count",{ascending:!1}).limit(8),g.from("trending_searches").select("term, count").order("count",{ascending:!1}).limit(8),g.from("profiles").select("id",{count:"exact",head:!0}),g.from("groups").select("id, name, description, avatar_url, created_by").or("is_private.eq.false,is_private.is.null").limit(8),g.from("user_posts").select("id, user_id, post_type, caption, media_url, media_urls, thumbnail_url, bg_color, created_at, moderation_status, views_count").or("moderation_status.neq.deleted,moderation_status.is.null").order("created_at",{ascending:!1}).limit(30),S?g.from("post_views").select("post_id").eq("viewer_id",S.id).limit(200):Promise.resolve({data:[]})]);const totU=Math.max(1,Number(uCount)||1);setTotalPlatformUsers(totU);te(r.data||[]);Xe(i.data||[]);if(Array.isArray(pubGrps)&&pubGrps.length>0)setTrGroups(pubGrps);const dbWatched=new Set((myViews||[]).map(vRow=>String(vRow.post_id)));if(Array.isArray(rawPosts)&&rawPosts.length>0){const pIds=rawPosts.map(pt=>pt.id).filter(Boolean);const uIds=[...new Set(rawPosts.map(pt=>pt.user_id).filter(Boolean))];const[{data:rxRows},{data:rpRows},{data:cmRows},{data:vwRows},{data:prRows}]=await Promise.all([g.from("reactions").select("content_id, post_id, user_id, reaction_type").in("content_id",pIds).eq("reaction_type","love").limit(400),g.from("reposts").select("post_id, user_id").in("post_id",pIds).limit(300),g.from("comments").select("post_id, media_id").or(`post_id.in.(${pIds.join(",")}),media_id.in.(${pIds.join(",")})`).limit(300),g.from("post_views").select("post_id").in("post_id",pIds).limit(400),uIds.length>0?g.from("profiles").select("user_id, display_name, username, avatar_url").in("user_id",uIds):Promise.resolve({data:[]})]);const _trMyIds=(S&&S.id&&window.__banterLoreGetAllMyIds)?await window.__banterLoreGetAllMyIds(S.id):((S&&S.id&&window.__banterLoreGetMyIds)?window.__banterLoreGetMyIds(S.id):(S&&S.id?[S.id]:[]));const _trMyLikes=new Set((rxRows||[]).filter(rx=>_trMyIds.includes(rx.user_id)).map(rx=>rx.content_id||rx.post_id));const _trMyReposts=new Set((rpRows||[]).filter(rp=>_trMyIds.includes(rp.user_id)).map(rp=>rp.post_id));const prMap=new Map;(prRows||[]).forEach(pr=>{if(!pr)return;pr.user_id&&prMap.set(pr.user_id,pr);pr.id&&prMap.set(pr.id,pr)});const _missUids=[...new Set((rawPosts||[]).map(pt=>pt&&pt.user_id).filter(uid=>uid&&!prMap.has(uid)))];if(_missUids.length>0){await Promise.all(_missUids.map(async uid=>{try{const rr=await g.rpc("get_public_profile",{_user_id:uid});const rd=rr&&rr.data,row=Array.isArray(rd)?rd[0]:rd;if(row){row.user_id&&prMap.set(row.user_id,row);row.id&&prMap.set(row.id,row);if(!prMap.has(uid))prMap.set(uid,row)}}catch{}}))}const rxCount={},rpCount={},cmCount={},vwCount={};(rxRows||[]).forEach(rx=>{const k=rx.content_id||rx.post_id;if(k)rxCount[k]=(rxCount[k]||0)+1});(rpRows||[]).forEach(rp=>{if(rp.post_id)rpCount[rp.post_id]=(rpCount[rp.post_id]||0)+1});(cmRows||[]).forEach(cm=>{const k=cm.post_id||cm.media_id;if(k)cmCount[k]=(cmCount[k]||0)+1});(vwRows||[]).forEach(vw=>{const k=vw.post_id;if(k)vwCount[k]=(vwCount[k]||0)+1});const scored=rawPosts.filter(pt=>pt&&pt.id&&!re(pt.id,pt.user_id)&&!T(pt.media_url)).map(pt=>{const lCnt=rxCount[pt.id]||0,cCnt=cmCount[pt.id]||0,vCnt=vwCount[pt.id]||0;const ageH=Math.max(1,(Date.now()-new Date(pt.created_at).getTime())/36e5);const relScore=((lCnt*3+cCnt*4+vCnt)*100)/(totU*Math.pow(ageH+2,0.35));const pr=prMap.get(pt.user_id);const isW=localWatched.has(String(pt.id))||dbWatched.has(String(pt.id))||(S&&pt.user_id===S.id);return{...pt,display_name:_blCleanNm((pr==null?void 0:pr.display_name)||pt.artist_name,pr==null?void 0:pr.username,"BanterLore Member"),username:(pr&&!_blIsPh(pr.username))?pr.username:null,avatar_url:(pr==null?void 0:pr.avatar_url)||null,likes_count:lCnt,comments_count:cCnt,reposts_count:rpCount[pt.id]||0,views_count:Math.max(Number(vCnt),Number(pt.views_count||0)),_isLiked:_trMyLikes.has(pt.id),_isReposted:_trMyReposts.has(pt.id),trend_score:relScore,watched:Boolean(isW),media_url:pt.media_url&&!Y(pt.media_url)?ee(pt.media_url):null,media_urls:Array.isArray(pt.media_urls)?pt.media_urls.map(uUrl=>ee(uUrl)):null,thumbnail_url:pt.thumbnail_url?ee(pt.thumbnail_url):null}}).sort((a,b)=>(a.watched===b.watched?0:a.watched?1:-1)||(b.trend_score-a.trend_score));setTrPosts(scored.slice(0,8))}}if(S){const{data:a}=await g.from("post_views").select("post_id, created_at").eq("viewer_id",S.id).order("created_at",{ascending:!1}).limit(1).maybeSingle();if(a!=null&&a.post_id){const{data:j}=await g.from("user_posts").select("caption").eq("id",a.post_id).maybeSingle();if(j!=null&&j.caption){const V=j.caption.replace(/#[a-zA-Z0-9_]+/g,"").split(/\s+/).map(k=>k.trim()).filter(k=>k.length>3).slice(0,4);Ze(V)}}}})()},[S]);const tr=f.useCallback(async r=>{const i=r.trim().toLowerCase();if(!(i.length<2))try{await g.rpc("increment_search_count",{search_term:i})}catch{}},[]),ir=async r=>{try{const i=r.trim(),a=encodeURIComponent(i),j=[`https://itunes.apple.com/search?term=${a}&entity=song&limit=200`,`https://itunes.apple.com/search?term=${a}&entity=song&attribute=artistTerm&limit=200`],V=async l=>{try{let v=await fetch(l).catch(()=>null);if(!v||!v.ok){const y=`https://api.allorigins.win/raw?url=${encodeURIComponent(l)}`;v=await fetch(y).catch(()=>null)}if(v&&v.ok){const y=await v.json().catch(()=>null);return Array.isArray(y==null?void 0:y.results)?y.results:[]}}catch{}return[]},[k,W]=await Promise.all(j.map(V)),L=[...W,...k],A=L.find(l=>l.artistName&&l.artistName.toLowerCase().includes(i.toLowerCase())&&l.artistId);let R=[];if(A!=null&&A.artistId){const l=`https://itunes.apple.com/lookup?id=${A.artistId}&entity=song&limit=200`;R=(await V(l)).filter(y=>y.wrapperType==="track")}const pe=[...R,...L],X=new Set,H=[];for(const l of pe)l!=null&&l.trackId&&!X.has(l.trackId)&&(X.add(l.trackId),H.push(l));H.sort((l,v)=>{var le,ce;const y=(le=l.artistName)!=null&&le.toLowerCase().includes(i.toLowerCase())?1:0;return((ce=v.artistName)!=null&&ce.toLowerCase().includes(i.toLowerCase())?1:0)-y});const ae=Array.from(new Set(H.map(l=>String(l.artistId)).filter(Boolean)));let ne=new Map;if(ae.length>0)try{const{data:l}=await g.from("profiles").select("user_id, display_name, apple_music_artist_id").in("apple_music_artist_id",ae.slice(0,50));(l||[]).forEach(v=>{v.apple_music_artist_id&&ne.set(String(v.apple_music_artist_id),v)})}catch(l){console.warn("[Search] Error checking claimed artists:",l)}return H.map(l=>{const v=l.artistId?ne.get(String(l.artistId)):void 0,y=!!v;return{id:`catalog-${l.trackId}`,appleTrackId:l.trackId,title:l.trackName||"Unknown Track",artist:l.artistName||"Unknown Artist",artistId:l.artistId,image_url:l.artworkUrl100?l.artworkUrl100.replace("100x100bb","300x300bb"):void 0,style:l.primaryGenreName||l.collectionName||"Music",collectionName:l.collectionName,isAvailable:y,artistOnBanterlore:y,artistUserId:(v==null?void 0:v.user_id)||null,isPlayableNative:!1}})}catch(i){return console.warn("Catalog search error:",i),[]}},fe=f.useCallback(async r=>{var a;const i=r.trim();if(i.length<2){o({posts:[],users:[],songs:[],hashtags:[],sounds:[]}),I(""),O();return}G(!0);try{const j=(async()=>{const _pQ=i.replace(/^@+/,"").trim()||i;let h=g.from("profiles").select("id, user_id, display_name, username, avatar_url, is_public, apple_music_artist_id, primary_domain, specializations").or(`display_name.ilike.%${_pQ}%,username.ilike.%${_pQ}%`).limit(30);const{data:q}=await h,ue=await Be(q||[],D=>D.user_id),$=qe(ue,D=>D.user_id,D=>D.username).filter(b=>b&&b.is_public!==!1&&!(_blIsPh(b.display_name)&&_blIsPh(b.username)));if($.length>0){const D=Array.from(new Set($.flatMap(b=>[b.user_id,b.id]).filter(Boolean))),[Ne,xe,ge,J]=await Promise.all([g.from("verification_badges").select("user_id").in("user_id",D),g.from("follows").select("following_id, follower_id").in("following_id",D),g.from("follows").select("follower_id, following_id").in("follower_id",D),g.from("subscriptions").select("subscribed_to_id").in("subscribed_to_id",D)]),M=new Set((Ne.data||[]).map(b=>b.user_id)),K={},P={},z={};return(xe.data||[]).forEach(b=>{b.following_id&&b.follower_id!==b.following_id&&(K[b.following_id]=(K[b.following_id]||0)+1)}),(ge.data||[]).forEach(b=>{b.follower_id&&b.follower_id!==b.following_id&&(P[b.follower_id]=(P[b.follower_id]||0)+1)}),(J.data||[]).forEach(b=>{b.subscribed_to_id&&(z[b.subscribed_to_id]=(z[b.subscribed_to_id]||0)+1)}),$.map(b=>({...b,display_name:_blCleanNm(b.display_name,b.username,"BanterLore Member"),username:!_blIsPh(b.username)?b.username:null,is_verified:M.has(b.user_id)||Boolean(b.id&&M.has(b.id)),is_artist:!!(b.apple_music_artist_id||b.primary_domain==="Music Artist"||Array.isArray(b.specializations)&&b.specializations.includes("Verified Artist")),followers_count:(K[b.user_id]||0)+((b.id&&b.id!==b.user_id)?(K[b.id]||0):0),following_count:(P[b.user_id]||0)+((b.id&&b.id!==b.user_id)?(P[b.id]||0):0),subscribers_count:(z[b.user_id]||0)+((b.id&&b.id!==b.user_id)?(z[b.id]||0):0)}))}return $})(),V=(async()=>{var h,q,ue,$;try{const _tagQ=i.replace(/^#/,"").trim(),[D,Ne,_htRes]=await Promise.all([g.from("profiles").select("id, user_id, display_name, username, avatar_url").ilike("display_name",`%${i.replace(/^@+/,"").trim()||i}%`).limit(30),g.from("profiles").select("id, user_id, display_name, username, avatar_url").ilike("username",`%${i.replace(/^@+/,"").trim()||i}%`).limit(30),_tagQ.length>=2?g.from("hashtags").select("id").ilike("name",`%${_tagQ}%`).limit(10):Promise.resolve({data:[]})]),xe=[...D.data||[],...Ne.data||[]],ge=qe(xe,t=>t.user_id||t.id,t=>t.username),J=new Map;ge.forEach(t=>{t.user_id&&J.set(t.user_id,t),t.id&&t.id!==t.user_id&&J.set(t.id,t)});const M=Array.from(J.keys()),_htIds=((_htRes==null?void 0:_htRes.data)||[]).map(t=>t.id).filter(Boolean);let _htPostIds=[];if(_htIds.length>0){try{const{data:_ph}=await g.from("post_hashtags").select("post_id").in("hashtag_id",_htIds).limit(50);_htPostIds=[...new Set((_ph||[]).map(t=>t.post_id).filter(Boolean))]}catch{}}const K=[g.from("user_posts").select("id, user_id, post_type, caption, media_url, media_urls, thumbnail_url, bg_color, created_at, moderation_status, views_count").or("moderation_status.neq.deleted,moderation_status.is.null").ilike("caption",`%${i}%`).order("created_at",{ascending:!1}).limit(50),g.from("posted_songs").select("id, user_id, title, artist_name, caption, image_url, audio_url, style, created_at").eq("is_active",!0).not("audio_url","is",null).or(`title.ilike.%${i}%,caption.ilike.%${i}%`).order("created_at",{ascending:!1}).limit(30)];M.length>0&&K.push(g.from("user_posts").select("id, user_id, post_type, caption, media_url, media_urls, thumbnail_url, bg_color, created_at, moderation_status, views_count").or("moderation_status.neq.deleted,moderation_status.is.null").in("user_id",M).order("created_at",{ascending:!1}).limit(50),g.from("posted_songs").select("id, user_id, title, artist_name, caption, image_url, audio_url, style, created_at").eq("is_active",!0).not("audio_url","is",null).in("user_id",M).order("created_at",{ascending:!1}).limit(30)),_htPostIds.length>0&&K.push(g.from("user_posts").select("id, user_id, post_type, caption, media_url, media_urls, thumbnail_url, bg_color, created_at, moderation_status, views_count").or("moderation_status.neq.deleted,moderation_status.is.null").in("id",_htPostIds).order("created_at",{ascending:!1}).limit(50));const P=await Promise.all(K),z=[];(h=P[0])!=null&&h.data&&z.push(...P[0].data);let _pIdx=2;M.length>0&&(((q=P[_pIdx])!=null&&q.data&&z.push(...P[_pIdx].data)),_pIdx+=2),_htPostIds.length>0&&((P[_pIdx]!=null&&P[_pIdx].data)&&z.push(...P[_pIdx].data));const b=[...((ue=P[1])==null?void 0:ue.data)||[],...M.length>0?(($=P[3])==null?void 0:$.data)||[]:[]];for(const t of b)!t||!t.id||re(t.id)||t.audio_url&&(Y(t.audio_url)||T(t.audio_url))||t.image_url&&T(t.image_url)||z.push({id:t.id,user_id:t.user_id,post_type:"song",artist_name:t.artist_name||null,caption:t.title||t.caption||"Song",media_url:t.image_url&&!Y(t.image_url)?t.image_url:null,thumbnail_url:t.image_url&&!Y(t.image_url)?t.image_url:null,audio_url:t.audio_url,bg_color:null,created_at:t.created_at});if(z.length===0)return[];const ze=new Set,ve=[];for(const t of z)if(!(!t||!t.id)&&!$e(t)&&!re(t.id,t.user_id)&&!(t.moderation_status==="deleted"||t.caption==="[deleted]")&&!T(t.media_url)&&!ze.has(t.id)){if(ze.add(t.id),t.post_type==="song"){ve.push(t);continue}const _m0=(Array.isArray(t.media_urls)&&t.media_urls[0])||t.media_url,_=t.post_type==="text"&&!_m0,or=_m0&&!Y(_m0);if(!_&&!or||_&&(!t.caption||!String(t.caption).trim()))continue;ve.push({...t,post_type:_?"text":t.post_type,media_url:_?null:ee(_m0),media_urls:_?null:Array.isArray(t.media_urls)?t.media_urls.map(uUrl=>ee(uUrl)):null,thumbnail_url:_?null:ee(t.thumbnail_url)})}const Se=(await Be(ve,t=>t.user_id)).filter(t=>!we(t.user_id)),Le=[...new Set(Se.map(t=>t.user_id).filter(t=>t&&!J.has(t)))];if(Le.length>0){const[rU,rI]=await Promise.all([g.from("profiles").select("id, user_id, display_name, username, avatar_url").in("user_id",Le),g.from("profiles").select("id, user_id, display_name, username, avatar_url").in("id",Le)]);[...(rU.data||[]),...(rI.data||[])].forEach(_=>{if(!_)return;_.user_id&&J.set(_.user_id,_);_.id&&J.set(_.id,_)});const _miss=Le.filter(uid=>!J.has(uid));if(_miss.length>0){await Promise.all(_miss.slice(0,20).map(async uid=>{try{const rr=await g.rpc("get_public_profile",{_user_id:uid});const rd=rr&&rr.data,row=Array.isArray(rd)?rd[0]:rd;if(row){row.user_id&&J.set(row.user_id,row);row.id&&J.set(row.id,row);if(!J.has(uid))J.set(uid,row)}}catch{}}))}}const Ue=[...new Set(Se.map(t=>t.user_id))];let Te=new Set;if(Ue.length>0){const{data:t}=await g.from("verification_badges").select("user_id").in("user_id",Ue);Te=new Set((t||[]).map(_=>_.user_id))}const _pIds=Se.map(t=>t.id);let _likedIds=new Set(),_repostedIds=new Set(),_likeCounts={},_repostCounts={},_commentCounts={};if(_pIds.length>0){try{const _myIds=(S&&S.id&&window.__banterLoreGetAllMyIds)?await window.__banterLoreGetAllMyIds(S.id):((S&&S.id&&window.__banterLoreGetMyIds)?window.__banterLoreGetMyIds(S.id):(S&&S.id?[S.id]:[]));const[rxRes,rpRes,cmRes]=await Promise.allSettled([g.from("reactions").select("content_id, user_id").in("content_id",_pIds).eq("reaction_type","love"),g.from("reposts").select("post_id, user_id").in("post_id",_pIds),g.from("comments").select("media_id").in("media_id",_pIds)]);if(rxRes.status==="fulfilled"&&Array.isArray(rxRes.value.data)){rxRes.value.data.forEach(r=>{_likeCounts[r.content_id]=(_likeCounts[r.content_id]||0)+1;if(_myIds.includes(r.user_id))_likedIds.add(r.content_id);});}if(rpRes.status==="fulfilled"&&Array.isArray(rpRes.value.data)){rpRes.value.data.forEach(r=>{_repostCounts[r.post_id]=(_repostCounts[r.post_id]||0)+1;if(_myIds.includes(r.user_id))_repostedIds.add(r.post_id);});}if(cmRes.status==="fulfilled"&&Array.isArray(cmRes.value.data)){cmRes.value.data.forEach(r=>{_commentCounts[r.media_id]=(_commentCounts[r.media_id]||0)+1;});}}catch(_e){}}return Se.map(t=>{const _=J.get(t.user_id);const _soc=(typeof window<"u"&&window.__banterLoreGetSocial&&S)?window.__banterLoreGetSocial(t.id,S.id):null;const _freshMut=Boolean(_soc&&_soc.mutatedAt&&(Date.now()-_soc.mutatedAt<3e4));const isL=(_freshMut&&typeof _soc.liked==="boolean")?_soc.liked:_likedIds.has(t.id);const lCnt=(_freshMut&&typeof _soc.likeCount==="number")?_soc.likeCount:(_likeCounts[t.id]??t.likes_count??0);const isR=(_freshMut&&typeof _soc.reposted==="boolean")?_soc.reposted:_repostedIds.has(t.id);const rCnt=(_freshMut&&typeof _soc.repostCount==="number")?_soc.repostCount:(_repostCounts[t.id]??t.reposts_count??0);const cCnt=(_freshMut&&typeof _soc.commentCount==="number")?_soc.commentCount:(_commentCounts[t.id]??t.comments_count??0);if(!_freshMut&&typeof window<"u"&&window.__banterLoreUpdateSocial&&S){try{window.__banterLoreUpdateSocial(t.id,{liked:isL,likeCount:lCnt,reposted:isR,repostCount:rCnt,commentCount:cCnt,lastFetched:Date.now()},S.id)}catch(_){}}return{...t,display_name:_blCleanNm((_==null?void 0:_.display_name)||t.artist_name,_==null?void 0:_.username,"BanterLore Member"),username:(_&&!_blIsPh(_.username))?_.username:null,avatar_url:(_==null?void 0:_.avatar_url)||null,is_verified:Te.has(t.user_id),_isLiked:isL,likes_count:lCnt,_isReposted:isR,reposts_count:rCnt,comments_count:cCnt,views_count:Number(t.views_count||0)}})}catch(D){return console.warn("Posts search exception:",D),[]}})(),k=g.from("posted_songs").select("id, title, artist_name, style, caption, image_url, audio_url, user_id").eq("is_active",!0).not("audio_url","is",null).or(`title.ilike.%${i}%,style.ilike.%${i}%,caption.ilike.%${i}%`).limit(25),W=ir(i),L=g.from("hashtags").select("id, name, use_count").ilike("name",`%${i.replace(/^#/,"")}%`).limit(10),A=g.from("sounds").select("id, title, artist, play_count").ilike("title",`%${i}%`).limit(10),[R,pe,X,H,ae,ne]=await Promise.all([j,V,k,W,L,A]);let _allX=[...(X.data||[])];const _matchedUids=[...new Set((R||[]).flatMap(uRow=>[uRow&&uRow.user_id,uRow&&uRow.id]).filter(Boolean))];if(_matchedUids.length>0){try{const{data:_aSongs}=await g.from("posted_songs").select("id, title, artist_name, style, caption, image_url, audio_url, user_id").eq("is_active",!0).not("audio_url","is",null).in("user_id",_matchedUids).limit(40);if(Array.isArray(_aSongs)&&_aSongs.length>0){const _seenS=new Set(_allX.map(x=>x.id));for(const _as of _aSongs){if(_as&&_as.id&&!_seenS.has(_as.id)){_seenS.add(_as.id);_allX.push(_as)}}}}catch{}}const l=[...new Set(_allX.map(h=>h.user_id).filter(Boolean))];let v=new Map;if(l.length>0){const[rByU,rByI]=await Promise.all([g.from("profiles").select("id, user_id, display_name, username").in("user_id",l),g.from("profiles").select("id, user_id, display_name, username").in("id",l)]);const _pAll=[...(rByU.data||[]),...(rByI.data||[])];v=new Map;_pAll.forEach(q=>{if(!q)return;const nm=_blCleanNm(q.display_name,q.username,"BanterLore Artist");q.user_id&&v.set(q.user_id,nm);q.id&&v.set(q.id,nm)});const _missL=l.filter(uid=>!v.has(uid));if(_missL.length>0){await Promise.all(_missL.slice(0,20).map(async uid=>{try{const rr=await g.rpc("get_public_profile",{_user_id:uid});const rd=rr&&rr.data,q=Array.isArray(rd)?rd[0]:rd;if(q){const nm=_blCleanNm(q.display_name,q.username,"BanterLore Artist");q.user_id&&v.set(q.user_id,nm);q.id&&v.set(q.id,nm);if(!v.has(uid))v.set(uid,nm)}}catch{}}))}}const y=_allX.filter(h=>h&&!re(h.id)&&!T(h.audio_url)&&!T(h.image_url)).map(h=>({id:h.id,title:h.title,style:h.style,artist:v.get(h.user_id)||(!_blIsPh(h.artist_name)?h.artist_name.trim():void 0),image_url:h.image_url&&!Y(h.image_url)?ee(h.image_url):void 0,audio_url:h.audio_url&&!Y(h.audio_url)?ee(h.audio_url):void 0,isAvailable:!0,artistOnBanterlore:!0,artistUserId:h.user_id,isPlayableNative:!!h.audio_url})),Pe=new Set(y.map(h=>h.title.toLowerCase().trim())),le=H.filter(h=>!Pe.has(h.title.toLowerCase().trim())),ce=[...y,...le],be={posts:pe||[],users:R||[],songs:ce,hashtags:ae.data||[],sounds:ne.data||[]};o(be),w.current=be,U({query:i,category:c,results:be,autoSuggestion:E}),y.length>0&&y[0].title.toLowerCase().startsWith(i.toLowerCase())?I(y[0].title):R&&R.length>0&&((a=R[0].display_name||R[0].username)!=null&&a.toLowerCase().startsWith(i.toLowerCase()))?I(R[0].display_name||R[0].username):I("")}catch(j){console.error("Search query error:",j)}finally{G(!1)}},[c,E]);f.useEffect(()=>{const q=d.trim().toLowerCase();if(!q){setFastSuggestions([]);setShowSuggestions(!1);return}setShowSuggestions(!0);const instant=[];const seen=new Set();const addSugg=item=>{const k=item.text.toLowerCase().trim();if(!k||seen.has(k)||k===q)return;seen.add(k);instant.push(item)};je.forEach(term=>{if(term&&term.toLowerCase().includes(q))addSugg({text:term,type:"recent",label:term,subtext:"Recent search"})});me.forEach(ts=>{if(ts&&ts.term&&ts.term.toLowerCase().includes(q))addSugg({text:ts.term,type:"trending",label:ts.term,subtext:"Popular search"})});Q.forEach(ht=>{if(ht&&ht.name&&ht.name.toLowerCase().includes(q.replace(/^#/,""))){const t="#"+ht.name;addSugg({text:t,type:"hashtag",label:t,subtext:ht.use_count?`${ht.use_count} posts`:"Hashtag"})}});de.forEach(term=>{if(term&&term.toLowerCase().includes(q))addSugg({text:term,type:"suggested",label:term,subtext:"Suggested"})});setFastSuggestions(instant.slice(0,8));let cancelled=!1;const timer=setTimeout(async()=>{try{const[prRes,sgRes]=await Promise.all([g.from("profiles").select("id, user_id, display_name, username, avatar_url").eq("is_public",!0).or(`display_name.ilike.%${q}%,username.ilike.%${q}%`).limit(4),g.from("posted_songs").select("id, title, style, image_url").eq("is_active",!0).not("audio_url","is",null).ilike("title",`%${q}%`).limit(3)]);if(cancelled)return;const asyncSugg=[...instant];const asyncSeen=new Set(seen);(prRes.data||[]).forEach(pRow=>{const nm=_blCleanNm(pRow.display_name,pRow.username,"BanterLore Member");const un=typeof pRow.username==="string"&&!_blIsPh(pRow.username)?"@"+pRow.username.replace(/^@+/,""):null;const k=nm.toLowerCase().trim();if(!asyncSeen.has(k)){asyncSeen.add(k);asyncSugg.push({text:nm,type:"user",label:nm,subtext:un||"BanterLore",avatarUrl:pRow.avatar_url,userId:pRow.user_id||pRow.id})}});(sgRes.data||[]).forEach(sRow=>{const k=sRow.title.toLowerCase().trim();if(!asyncSeen.has(k)){asyncSeen.add(k);asyncSugg.push({text:sRow.title,type:"song",label:sRow.title,subtext:sRow.style||"Song",imageUrl:sRow.image_url,songId:sRow.id})}});setFastSuggestions(asyncSugg.slice(0,8))}catch(_){}},120);return()=>{cancelled=!0;clearTimeout(timer)}},[d,je,me,Q,de]);f.useEffect(()=>{const onDoc=ev=>{if(_suggBoxRef.current&&!_suggBoxRef.current.contains(ev.target))setShowSuggestions(!1)};document.addEventListener("mousedown",onDoc);document.addEventListener("touchstart",onDoc,{passive:!0});return()=>{document.removeEventListener("mousedown",onDoc);document.removeEventListener("touchstart",onDoc)}},[]);const F=r=>{const i=r.trim();setShowSuggestions(!1);i&&(rr(i),tr(i),fe(i))},_lastAutoQRef=f.useRef("");f.useEffect(()=>{try{const _sp=new URLSearchParams(N.search||"");const _q=(_sp.get("q")||_sp.get("topic")||_sp.get("tag")||"").trim();if(_q&&_lastAutoQRef.current!==_q){_lastAutoQRef.current=_q;u(_q);m.current=_q;setShowSuggestions(!1);F(_q)}}catch{}},[N.search]);const ar=r=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1")}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search");const i=((n==null?void 0:n.posts)||[]).map(j=>j.id),a=Math.max(0,i.indexOf(r));s(`/post/${r}`,{state:{postIds:i,index:a}})},Ve=r=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1"),sessionStorage.setItem("banterlore_search_scroll_y",String(window.scrollY||0))}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search"),s(`/user/${r}`)},Dm=r=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1"),sessionStorage.setItem("banterlore_search_scroll_y",String(window.scrollY||0))}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search"),s(`/messages/${r}`)},nr=r=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1")}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search"),s(`/hashtag/${r}`)},lr=r=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1")}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search"),s(`/sound/${r}`)},cr=()=>{try{sessionStorage.removeItem("banterlore_keep_search"),sessionStorage.removeItem("banterlore_from_search")}catch{}u(""),m.current="",o({posts:[],users:[],songs:[],hashtags:[],sounds:[]}),w.current={posts:[],users:[],songs:[],hashtags:[],sounds:[]},I(""),O(),pr(s,"/")},De=r=>{if(r.isPlayableNative&&r.audio_url){try{sessionStorage.setItem("banterlore-focus-song-id",r.id);sessionStorage.setItem("banterlore-active-tab","songs")}catch{}s("/")}else{const i=String(r.appleTrackId||r.id),a={trackId:i,trackName:r.title,artistName:r.artist||"Unknown Artist",artistId:r.artistId,artworkUrl:r.image_url,collectionName:r.collectionName,artistOnBanterlore:r.artistOnBanterlore,artistUserId:r.artistUserId};try{sessionStorage.setItem(`banterlore_unavailable_song_${i}`,JSON.stringify(a)),sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1")}catch{}U({query:m.current,category:c,results:w.current,autoSuggestion:E}),Z("/search"),s(`/unavailable-song/${i}`,{state:{song:a}})}},ur=(((ke=n==null?void 0:n.posts)==null?void 0:ke.length)??0)>0||(((Ce=n==null?void 0:n.users)==null?void 0:Ce.length)??0)>0||(((Ie=n==null?void 0:n.songs)==null?void 0:Ie.length)??0)>0||(((Ae=n==null?void 0:n.hashtags)==null?void 0:Ae.length)??0)>0||(((Re=n==null?void 0:n.sounds)==null?void 0:Re.length)??0)>0;return e.jsxDEV("div",{className:"min-h-screen bg-background text-foreground flex flex-col pb-24 w-full overflow-x-hidden",children:[e.jsxDEV("header",{className:"sticky top-0 z-30 bg-background/95 backdrop-blur-md border-b border-border/40 shadow-xs w-full",children:[e.jsxDEV("div",{className:"w-full max-w-lg mx-auto px-4 pt-3 pb-2 box-border",children:e.jsxDEV("div",{className:"flex items-center gap-2 w-full",children:[e.jsxDEV("button",{onClick:cr,className:"p-2 -ml-2 text-muted-foreground hover:text-foreground active:scale-95 transition-all rounded-full hover:bg-muted/50 cursor-pointer shrink-0","aria-label":"Back",children:e.jsxDEV(gr,{size:20},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1298,columnNumber:15},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1293,columnNumber:13},void 0),e.jsxDEV("div",{ref:_suggBoxRef,className:"relative flex-1 min-w-0",children:[e.jsxDEV(Ye,{size:16,className:"absolute left-3.5 top-1/2 -translate-y-1/2 text-muted-foreground pointer-events-none"},void 0,!1),E&&E.toLowerCase().startsWith(d.toLowerCase())&&d.length>=2&&e.jsxDEV("div",{className:"absolute left-10 top-1/2 -translate-y-1/2 text-sm text-muted-foreground/40 pointer-events-none font-mono truncate pr-9",children:[e.jsxDEV("span",{className:"invisible",children:d},void 0,!1),E.slice(d.length)]},void 0,!0),e.jsxDEV(fr,{ref:x,value:d,onChange:r=>u(r.target.value),onFocus:()=>{if(d.trim())setShowSuggestions(!0)},onKeyDown:r=>{if(r.key==="Enter"){setShowSuggestions(!1);F(d);r.currentTarget&&r.currentTarget.blur()}if(r.key==="Tab"&&E){r.preventDefault();u(E);setShowSuggestions(!1);F(E)}},placeholder:"Search people, songs, tags...",className:"pl-10 pr-9 h-11 bg-muted/60 border-transparent focus-visible:border-primary/50 text-sm rounded-full w-full",autoFocus:!0},void 0,!1),d&&e.jsxDEV("button",{onClick:()=>{var r;u(""),m.current="",o({posts:[],users:[],songs:[],hashtags:[],sounds:[]}),w.current={posts:[],users:[],songs:[],hashtags:[],sounds:[]},I(""),O(),setShowSuggestions(!1),setFastSuggestions([]),(r=x.current)==null||r.focus()},className:"absolute right-3 top-1/2 -translate-y-1/2 p-1 text-muted-foreground hover:text-foreground rounded-full hover:bg-muted cursor-pointer","aria-label":"Clear",children:e.jsxDEV(vr,{size:15},void 0,!1)},void 0,!1),showSuggestions&&fastSuggestions.length>0&&e.jsxDEV("div",{className:"absolute left-0 right-0 top-full mt-2 bg-card/95 backdrop-blur-xl border border-border/80 rounded-2xl shadow-2xl overflow-hidden z-50 divide-y divide-border/20 max-h-[60vh] overflow-y-auto",children:[e.jsxDEV("div",{className:"px-3.5 py-1.5 bg-muted/40 flex items-center justify-between text-[10px] font-heading text-muted-foreground uppercase tracking-wider font-semibold",children:[e.jsxDEV("span",{children:"Suggestions"},void 0,!1),e.jsxDEV("span",{className:"text-[9px] text-muted-foreground/70 normal-case",children:"Tap to search"},void 0,!1)]},void 0,!0),fastSuggestions.map((item,idx)=>e.jsxDEV("button",{key:idx,type:"button",onMouseDown:ev=>ev.preventDefault(),onClick:()=>{u(item.text);m.current=item.text;setShowSuggestions(!1);F(item.text)},className:"w-full flex items-center gap-3 px-3.5 py-2.5 hover:bg-muted/50 active:bg-muted text-left transition-colors cursor-pointer group",children:[item.avatarUrl?e.jsxDEV("img",{src:ee(item.avatarUrl),alt:"",className:"w-7 h-7 rounded-full object-cover shrink-0 ring-1 ring-border/50"},void 0,!1):item.imageUrl?e.jsxDEV("img",{src:ee(item.imageUrl),alt:"",className:"w-7 h-7 rounded-lg object-cover shrink-0 ring-1 ring-border/50"},void 0,!1):e.jsxDEV("div",{className:"w-7 h-7 rounded-full bg-muted flex items-center justify-center shrink-0 text-muted-foreground group-hover:text-primary transition-colors",children:item.type==="hashtag"?e.jsxDEV(oe,{size:13},void 0,!1):item.type==="song"?e.jsxDEV(se,{size:13},void 0,!1):item.type==="user"?e.jsxDEV(Qe,{size:13},void 0,!1):item.type==="trending"?e.jsxDEV(Sr,{size:13},void 0,!1):e.jsxDEV(Ye,{size:13},void 0,!1)},void 0,!1),e.jsxDEV("div",{className:"min-w-0 flex-1",children:[e.jsxDEV("p",{className:"text-xs sm:text-sm font-semibold text-foreground truncate group-hover:text-primary transition-colors",children:item.label},void 0,!1),item.subtext&&e.jsxDEV("p",{className:"text-[10px] text-muted-foreground truncate",children:item.subtext},void 0,!1)]},void 0,!0),e.jsxDEV("div",{className:"text-muted-foreground/40 group-hover:text-primary shrink-0 transition-colors",children:e.jsxDEV("svg",{width:13,height:13,viewBox:"0 0 24 24",fill:"none",stroke:"currentColor",strokeWidth:2.2,strokeLinecap:"round",strokeLinejoin:"round",children:[e.jsxDEV("line",{x1:"7",y1:"17",x2:"17",y2:"7"},void 0,!1),e.jsxDEV("polyline",{points:"7 7 17 7 17 17"},void 0,!1)]},void 0,!0)},void 0,!1)]},idx,!0))]},void 0,!0)]},void 0,!0),e.jsxDEV("button",{type:"button",onClick:()=>{if(d.trim()){setShowSuggestions(!1);F(d);x.current&&x.current.blur()}},className:"h-11 px-3.5 rounded-full bg-primary hover:bg-primary/90 text-primary-foreground text-xs font-heading font-semibold flex items-center gap-1.5 shrink-0 shadow-xs active:scale-95 transition-all cursor-pointer","aria-label":"Search",children:[e.jsxDEV(Ye,{size:14},void 0,!1),e.jsxDEV("span",{children:"Search"},void 0,!1)]},void 0,!0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1292,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1291,columnNumber:9},void 0),e.jsxDEV("div",{className:"w-full border-t border-border/20 bg-background/50",children:e.jsxDEV("div",{className:"w-full max-w-lg mx-auto box-border",children:e.jsxDEV("div",{className:"flex items-center gap-2 overflow-x-auto scrollbar-none px-4 py-2 scroll-smooth touch-pan-x w-full",children:_r.map(r=>{const i=r.icon,a=c===r.key;return e.jsxDEV("button",{onClick:()=>C(r.key),className:`flex items-center gap-1.5 px-3.5 py-1.5 rounded-full text-xs font-heading font-medium tracking-wide whitespace-nowrap shrink-0 transition-all active:scale-95 cursor-pointer ${a?"bg-primary text-primary-foreground font-semibold shadow-xs":"bg-muted/60 text-muted-foreground hover:text-foreground hover:bg-muted"}`,children:[e.jsxDEV(i,{size:13,className:a?"text-primary-foreground":"text-muted-foreground"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1367,columnNumber:21},void 0),e.jsxDEV("span",{children:r.label},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1368,columnNumber:21},void 0)]},r.key,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1358,columnNumber:19},void 0)})},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1353,columnNumber:13},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1352,columnNumber:11},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1351,columnNumber:9},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1290,columnNumber:7},void 0),e.jsxDEV("main",{className:"flex-1 w-full max-w-lg mx-auto px-4 py-5 space-y-6 min-w-0 box-border overflow-x-hidden",children:[!d&&f.createElement(BL_SearchLiveSection,{query:"",onNavigate:s}),!d&&je.length>0&&e.jsxDEV("div",{children:[e.jsxDEV("div",{className:"flex items-center justify-between mb-2.5",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase font-semibold",children:"Recent Searches"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1383,columnNumber:17},void 0),e.jsxDEV("button",{onClick:sr,className:"text-[11px] text-muted-foreground hover:text-primary cursor-pointer",children:"Clear"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1384,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1382,columnNumber:15},void 0),e.jsxDEV("div",{className:"flex flex-wrap gap-2",children:je.map(r=>e.jsxDEV("button",{onClick:()=>{u(r),m.current=r,F(r)},className:"px-3.5 py-1.5 rounded-full bg-muted/60 hover:bg-muted text-xs text-foreground flex items-center gap-1.5 transition-colors cursor-pointer border border-border/30",children:e.jsxDEV("span",{children:r},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1399,columnNumber:21},void 0)},r,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1390,columnNumber:19},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1388,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1381,columnNumber:13},void 0),!d&&e.jsxDEV("div",{className:"space-y-6",children:[de.length>0&&e.jsxDEV("div",{children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase mb-2.5 flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(_e,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1412,columnNumber:21},void 0)," Suggested for You"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1411,columnNumber:19},void 0),e.jsxDEV("div",{className:"flex flex-wrap gap-2",children:de.map(r=>e.jsxDEV("button",{onClick:()=>{u(r),m.current=r,F(r)},className:"px-3.5 py-1.5 rounded-full bg-muted/40 hover:bg-muted text-foreground text-xs font-medium border border-border/40 transition-colors cursor-pointer",children:r},r,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1416,columnNumber:23},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1414,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1410,columnNumber:17},void 0),me.length>0&&e.jsxDEV("div",{children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase mb-2.5 flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(Sr,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1435,columnNumber:21},void 0)," Popular Searches"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1434,columnNumber:19},void 0),e.jsxDEV("div",{className:"space-y-1",children:me.map((r,i)=>e.jsxDEV("button",{onClick:()=>{u(r.term),m.current=r.term,F(r.term)},className:"flex items-center justify-between w-full py-2.5 px-3 hover:bg-muted/40 rounded-xl text-left transition-colors cursor-pointer",children:[e.jsxDEV("span",{className:"text-sm font-medium text-foreground flex items-center gap-2",children:[e.jsxDEV("span",{className:"text-xs text-muted-foreground font-mono w-4",children:i+1},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1449,columnNumber:27},void 0),r.term]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1448,columnNumber:25},void 0),e.jsxDEV("span",{className:"text-[11px] text-muted-foreground font-mono",children:[r.count," searches"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1452,columnNumber:25},void 0)]},r.term,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1439,columnNumber:23},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1437,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1433,columnNumber:17},void 0),Q.length>0&&e.jsxDEV("div",{children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase mb-2.5 flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(oe,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1462,columnNumber:21},void 0)," Trending Hashtags"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1461,columnNumber:19},void 0),e.jsxDEV("div",{className:"flex flex-wrap gap-2",children:Q.map(r=>e.jsxDEV("button",{onClick:()=>{const i=`#${r.name}`;u(i),m.current=i,F(i)},className:"px-3.5 py-1.5 rounded-full bg-muted/50 text-foreground text-xs font-bold hover:bg-muted flex items-center gap-1.5 border border-border/30 transition-colors cursor-pointer",children:[e.jsxDEV("span",{children:["#",r.name]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1476,columnNumber:25},void 0),e.jsxDEV("span",{className:"text-[10px] text-muted-foreground font-normal",children:r.use_count},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1477,columnNumber:25},void 0)]},r.name,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1466,columnNumber:23},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1464,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1460,columnNumber:17},void 0),trGroups.length>0&&e.jsxDEV("div",{style:{marginLeft:"-16px",marginRight:"-16px",width:"calc(100% + 32px)"},children:[e.jsxDEV("div",{style:{display:"flex",alignItems:"center",justifyContent:"space-between",marginBottom:"8px",paddingLeft:"14px",paddingRight:"14px"},children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(Qe,{size:13,className:"text-primary"},void 0,!1)," Trending Public Groups"]},void 0,!0),e.jsxDEV("button",{type:"button",onClick:()=>s("/messages?tab=groups"),className:"text-[11px] text-primary font-semibold hover:underline cursor-pointer",children:"Explore all"},void 0,!1)]},void 0,!0),e.jsxDEV("div",{style:{display:"grid",gridTemplateColumns:"repeat(2, minmax(0, 1fr))",gap:"6px",padding:"0 2px",width:"100%"},children:trGroups.slice(0,4).map(grp=>e.jsxDEV("button",{type:"button",onClick:()=>s(`/messages?tab=groups&groupId=${grp.id}`),className:"aspect-square bg-card transition-all flex flex-col justify-between text-left group cursor-pointer overflow-hidden",style:{aspectRatio:"1 / 1",padding:"7px",gap:"6px",borderRadius:"14px",border:"2px solid hsl(var(--foreground) / 0.28)",boxShadow:"0 2px 10px hsl(var(--foreground) / 0.08)"},children:[e.jsxDEV("div",{className:"w-full flex items-center justify-center overflow-hidden",style:{width:"100%",flex:"1 1 0%",minHeight:0,borderRadius:"10px",backgroundColor:"hsl(var(--primary) / 0.1)",border:"1px solid hsl(var(--foreground) / 0.18)"},children:grp.avatar_url?e.jsxDEV("img",{src:ee(grp.avatar_url),alt:grp.name||"Group",style:{width:"100%",height:"100%",objectFit:"cover",objectPosition:"center",display:"block"}},void 0,!1):e.jsxDEV(Qe,{size:36,className:"text-primary"},void 0,!1)},void 0,!1),e.jsxDEV("div",{className:"w-full min-w-0",style:{flexShrink:0},children:[e.jsxDEV("p",{className:"font-bold text-foreground truncate",style:{fontSize:"12.5px",lineHeight:"1.25",margin:0},children:grp.name||"Public Group"},void 0,!1),e.jsxDEV("p",{className:"text-muted-foreground line-clamp-2",style:{fontSize:"10.5px",lineHeight:"1.25",margin:"2px 0 0 0"},children:grp.description||"Active community group on BanterLore"},void 0,!1)]},void 0,!0),e.jsxDEV("span",{style:{alignSelf:"flex-start",padding:"2px 8px",borderRadius:"9999px",backgroundColor:"hsl(var(--primary) / 0.12)",color:"hsl(var(--primary))",fontSize:"10px",fontWeight:700,flexShrink:0},children:grp.members_count?`${grp.members_count} members`:"Join Group"},void 0,!1)]},grp.id,!0))},void 0,!1)]},void 0,!0),trPosts.length>0&&e.jsxDEV("div",{style:{marginLeft:"-16px",marginRight:"-16px",width:"calc(100% + 32px)",display:"flex",flexDirection:"column",gap:"8px"},children:[e.jsxDEV("div",{style:{display:"flex",alignItems:"center",justifyContent:"space-between",paddingLeft:"16px",paddingRight:"16px"},children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(Sr,{size:13,className:"text-primary"},void 0,!1)," Trending on BanterLore"]},void 0,!0),e.jsxDEV("span",{className:"text-[10px] text-muted-foreground font-mono",children:`Live across ${totalPlatformUsers} ${totalPlatformUsers===1?"member":"members"}`},void 0,!1)]},void 0,!0),e.jsxDEV("div",{className:"w-full bg-muted",style:{backgroundColor:"rgba(128,136,148,0.22)",paddingTop:"10px",paddingBottom:"10px",display:"flex",flexDirection:"column",gap:"12px",width:"100%"},children:trPosts.slice(0,6).map((tp,tpIdx)=>{const isFresh=Boolean(tp.created_at&&(Date.now()-new Date(tp.created_at).getTime())<48*36e5);const showNew=!tp.watched&&isFresh&&tpIdx>0;return e.jsxDEV("div",{className:"relative w-full",children:[!tp.watched&&e.jsxDEV("div",{className:"px-3.5 pt-2 pb-1 bg-card border-t border-border/60",children:e.jsxDEV("span",{className:showNew?"inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-emerald-500/15 border border-emerald-500/30 text-emerald-600 dark:text-emerald-400 text-[10px] font-bold tracking-wide uppercase":"inline-flex items-center gap-1.5 px-2.5 py-0.5 rounded-full bg-primary/15 border border-primary/30 text-primary text-[10px] font-bold tracking-wide uppercase",children:[e.jsxDEV("span",{className:showNew?"w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse":"w-1.5 h-1.5 rounded-full bg-primary animate-pulse"},void 0,!1),showNew?"New":"Trending"]},void 0,!0)},void 0,!1),e.jsxDEV(Er,{post:tp,onOpenPost:rId=>{try{sessionStorage.setItem("banterlore_keep_search","1"),sessionStorage.setItem("banterlore_from_search","1")}catch{}Z("/search");const pIds=trPosts.map(x=>x.id),idx=Math.max(0,pIds.indexOf(rId));s(`/post/${rId}`,{state:{postIds:pIds,index:idx}})},onOpenUser:Ve},void 0,!1)]},tp.id,!0)})},void 0,!1)]},void 0,!0),de.length===0&&Q.length===0&&me.length===0&&trPosts.length===0&&trGroups.length===0&&e.jsxDEV("div",{className:"text-center py-16 px-6",children:[e.jsxDEV(Oe,{size:44,className:"mx-auto text-muted-foreground/40 mb-4"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1486,columnNumber:19},void 0),e.jsxDEV("p",{className:"font-display text-xl tracking-wide text-foreground mb-1",children:"Looking for something specific"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1487,columnNumber:19},void 0),e.jsxDEV("p",{className:"font-display text-xl tracking-wide text-primary",children:"on Banterlore?"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1488,columnNumber:19},void 0),e.jsxDEV("p",{className:"text-xs text-muted-foreground mt-3",children:"Type at least 2 characters to start searching."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1489,columnNumber:19},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1485,columnNumber:17},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1408,columnNumber:13},void 0),B&&e.jsxDEV("div",{className:"text-center py-12 px-4 space-y-2",children:[e.jsxDEV("div",{className:"inline-block w-6 h-6 border-2 border-primary border-t-transparent rounded-full animate-spin"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1497,columnNumber:15},void 0),e.jsxDEV("p",{className:"text-muted-foreground text-xs tracking-wide",children:"Searching across Banterlore & music catalog..."},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1498,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1496,columnNumber:13},void 0),!B&&d.length>=2&&!ur&&e.jsxDEV("div",{className:"text-center py-16 px-6",children:[e.jsxDEV(Oe,{size:40,className:"mx-auto text-muted-foreground/40 mb-3"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1504,columnNumber:15},void 0),e.jsxDEV("p",{className:"font-display text-lg tracking-wide text-foreground",children:"Looking for something specific on Banterlore?"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1505,columnNumber:15},void 0),e.jsxDEV("p",{className:"text-xs text-muted-foreground mt-2",children:['No matches for "',d,'". Try a different search term.']},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1506,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1503,columnNumber:13},void 0),(()=>{const r=n.songs.filter(a=>a.isAvailable),i=n.songs.filter(a=>!a.isAvailable);return e.jsxDEV(e.Fragment,{children:[d.trim().length>=2&&c!=="not_available"&&f.createElement(BL_SearchLiveSection,{query:d,matchedUsers:n.users,onNavigate:s}),n.users.length>0&&(c==="all"||c==="users")&&e.jsxDEV("div",{className:"space-y-3",children:[e.jsxDEV("div",{className:"flex items-center justify-between",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(Qe,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1522,columnNumber:25},void 0)," People"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1521,columnNumber:23},void 0),c==="all"&&n.users.length>3&&e.jsxDEV("button",{onClick:()=>C("users"),className:"text-xs text-primary font-medium hover:underline cursor-pointer",children:["View all (",n.users.length,")"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1525,columnNumber:25},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1520,columnNumber:21},void 0),e.jsxDEV("div",{className:"space-y-2.5",children:(c==="all"?n.users.slice(0,3):n.users).map(a=>e.jsxDEV(yr,{user:a,onNavigate:Ve,onMessage:Dm},a.id||a.user_id,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1536,columnNumber:25},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1534,columnNumber:21},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1519,columnNumber:19},void 0),n.posts.length>0&&(c==="all"||c==="posts")&&e.jsxDEV("div",{style:{marginLeft:"-16px",marginRight:"-16px",width:"calc(100% + 32px)",display:"flex",flexDirection:"column",gap:"8px"},children:[e.jsxDEV("div",{style:{display:"flex",alignItems:"center",justifyContent:"space-between",paddingLeft:"16px",paddingRight:"16px"},children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(Ge,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1551,columnNumber:25},void 0)," Posts"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1550,columnNumber:23},void 0),c==="all"&&n.posts.length>5&&e.jsxDEV("button",{onClick:()=>C("posts"),className:"text-xs text-primary font-medium hover:underline cursor-pointer",children:["View all (",n.posts.length,")"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1554,columnNumber:25},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1549,columnNumber:21},void 0),e.jsxDEV("div",{className:"w-full bg-muted",style:{backgroundColor:"rgba(128,136,148,0.22)",paddingTop:"10px",paddingBottom:"10px",display:"flex",flexDirection:"column",gap:"12px",width:"100%"},children:(c==="all"?n.posts.slice(0,25):n.posts).map(a=>e.jsxDEV(Er,{post:a,onOpenPost:ar,onOpenUser:Ve},a.id,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1565,columnNumber:25},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1563,columnNumber:21},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1548,columnNumber:19},void 0),r.length>0&&(c==="all"||c==="songs")&&e.jsxDEV("div",{className:"space-y-3",children:[e.jsxDEV("div",{className:"flex items-center justify-between",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(se,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1581,columnNumber:25},void 0)," Available Songs"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1580,columnNumber:23},void 0),c==="all"&&r.length>4&&e.jsxDEV("button",{onClick:()=>C("songs"),className:"text-xs text-primary font-medium hover:underline cursor-pointer",children:["View all (",r.length,")"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1584,columnNumber:25},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1579,columnNumber:21},void 0),e.jsxDEV("div",{className:"space-y-2.5",children:(c==="all"?r.slice(0,4):r).map(a=>e.jsxDEV(jr,{song:a,onSelect:()=>De(a)},a.id,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1595,columnNumber:25},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1593,columnNumber:21},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1578,columnNumber:19},void 0),(()=>{const _exactUnavail=i.filter(a=>_blIsExactSong(a,d));const _orderedAll=[..._exactUnavail,...i.filter(a=>!_blIsExactSong(a,d))];const _showList=c==="not_available"?_orderedAll:_exactUnavail;if(c==="not_available"&&i.length===0){return e.jsxDEV("div",{className:"text-center py-12 px-4 rounded-2xl bg-muted/20 border border-border/50 space-y-1.5",children:[e.jsxDEV(Fe,{size:28,className:"mx-auto text-muted-foreground/50"},void 0,!1,{},void 0),e.jsxDEV("p",{className:"text-sm font-semibold text-foreground",children:"No unavailable songs"},void 0,!1,{},void 0),e.jsxDEV("p",{className:"text-xs text-muted-foreground",children:"Songs that are not yet on BanterLore appear here."},void 0,!1,{},void 0)]},void 0,!0,{},void 0)}if(_showList.length===0)return null;return e.jsxDEV("div",{className:"space-y-2.5 pt-1 w-full max-w-full min-w-0 overflow-hidden box-border",children:[e.jsxDEV("div",{className:"flex items-center justify-between gap-2",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold shrink-0",children:[e.jsxDEV(Fe,{size:13,className:"text-rose-500"},void 0,!1,{},void 0)," Not Available"]},void 0,!0,{},void 0),c!=="not_available"&&i.length>_exactUnavail.length?e.jsxDEV("button",{type:"button",onClick:()=>C("not_available"),className:"text-xs text-primary font-medium hover:underline cursor-pointer shrink-0",children:["Not Available (",i.length,")"]},void 0,!0,{},void 0):e.jsxDEV("span",{className:"text-[11px] text-muted-foreground font-medium truncate",children:[_showList.length,_showList.length===1?" song":" songs"]},void 0,!0,{},void 0)]},void 0,!0,{},void 0),e.jsxDEV("div",{className:c==="not_available"?"space-y-2.5":"w-full max-w-full overflow-x-auto scrollbar-none scroll-smooth touch-pan-x pb-2",children:e.jsxDEV("div",{className:c==="not_available"?"flex flex-col gap-2.5":"flex items-stretch gap-3 w-max",children:_showList.map(a=>e.jsxDEV("button",{type:"button",onClick:()=>De(a),className:c==="not_available"?"w-full flex items-center gap-3 p-3 rounded-2xl border border-border/60 bg-muted/20 hover:bg-muted/40 hover:border-border transition-all text-left group shadow-xs cursor-pointer box-border":"shrink-0 flex items-center gap-3 p-3 rounded-2xl border border-border/60 bg-muted/20 hover:bg-muted/40 hover:border-border transition-all text-left group shadow-xs w-64 max-w-[78vw] cursor-pointer box-border",children:[a.image_url?e.jsxDEV("img",{src:a.image_url,alt:"",className:"w-12 h-12 rounded-xl object-cover shrink-0 grayscale-[25%] opacity-90 border border-border/40",loading:"eager",decoding:"sync"},void 0,!1,{},void 0):e.jsxDEV("div",{className:"w-12 h-12 rounded-xl flex items-center justify-center shrink-0 bg-muted text-muted-foreground",children:e.jsxDEV(se,{size:20},void 0,!1,{},void 0)},void 0,!1,{},void 0),e.jsxDEV("div",{className:"min-w-0 flex-1 overflow-hidden flex flex-col justify-center",children:[e.jsxDEV("span",{className:"inline-flex items-center gap-1 px-1.5 py-0.5 rounded-full bg-rose-500/15 text-rose-600 dark:text-rose-400 border border-rose-500/30 text-[8px] font-heading font-semibold uppercase tracking-wider mb-1 w-fit shrink-0",children:[e.jsxDEV(Fe,{size:9,className:"shrink-0 text-rose-500"},void 0,!1,{},void 0),e.jsxDEV("span",{children:"NOT AVAILABLE"},void 0,!1,{},void 0)]},void 0,!0,{},void 0),e.jsxDEV("p",{className:"text-xs font-bold text-foreground truncate block group-hover:text-primary transition-colors",title:a.title,children:a.title},void 0,!1,{},void 0),e.jsxDEV("p",{className:"text-[11px] text-muted-foreground truncate block mt-0.5",title:a.artist||"Music Catalog",children:a.artist||"Music Catalog"},void 0,!1,{},void 0)]},void 0,!0,{},void 0)]},a.id,!0,{},void 0))},void 0,!1,{},void 0)},void 0,!1,{},void 0)]},void 0,!0,{},void 0)})()]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1516,columnNumber:15},void 0)})(),n.hashtags.length>0&&(c==="all"||c==="hashtags")&&e.jsxDEV("div",{className:"space-y-3",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(oe,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1674,columnNumber:17},void 0)," Hashtags"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1673,columnNumber:15},void 0),e.jsxDEV("div",{className:"space-y-1.5",children:n.hashtags.map(r=>e.jsxDEV("button",{onClick:()=>nr(r.name),className:"flex items-center justify-between w-full p-3 rounded-2xl bg-card border border-border/50 hover:border-primary/40 hover:bg-muted/30 transition-all text-left shadow-xs group cursor-pointer",children:[e.jsxDEV("div",{className:"flex items-center gap-3",children:[e.jsxDEV("div",{className:"w-9 h-9 rounded-xl bg-muted flex items-center justify-center group-hover:bg-primary/10 transition-colors",children:e.jsxDEV(oe,{size:16,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1685,columnNumber:25},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1684,columnNumber:23},void 0),e.jsxDEV("span",{className:"text-sm font-bold text-foreground group-hover:text-primary transition-colors",children:["#",r.name]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1687,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1683,columnNumber:21},void 0),e.jsxDEV("span",{className:"text-xs text-muted-foreground font-mono",children:[r.use_count," posts"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1691,columnNumber:21},void 0)]},r.id,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1678,columnNumber:19},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1676,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1672,columnNumber:13},void 0),n.sounds.length>0&&(c==="all"||c==="sounds")&&e.jsxDEV("div",{className:"space-y-3",children:[e.jsxDEV("h3",{className:"text-xs font-heading text-muted-foreground tracking-wider uppercase flex items-center gap-1.5 font-semibold",children:[e.jsxDEV(_e,{size:13,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1702,columnNumber:17},void 0)," Sounds"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1701,columnNumber:15},void 0),e.jsxDEV("div",{className:"space-y-1.5",children:n.sounds.map(r=>e.jsxDEV("button",{onClick:()=>lr(r.id),className:"flex items-center justify-between w-full p-3 rounded-2xl bg-card border border-border/50 hover:border-primary/40 hover:bg-muted/30 transition-all text-left shadow-xs group cursor-pointer",children:[e.jsxDEV("div",{className:"flex items-center gap-3 min-w-0 flex-1",children:[e.jsxDEV("div",{className:"w-9 h-9 rounded-xl bg-muted flex items-center justify-center shrink-0 group-hover:bg-primary/10 transition-colors",children:e.jsxDEV(se,{size:16,className:"text-primary"},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1713,columnNumber:25},void 0)},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1712,columnNumber:23},void 0),e.jsxDEV("div",{className:"min-w-0 flex-1",children:[e.jsxDEV("p",{className:"text-sm font-bold text-foreground truncate group-hover:text-primary transition-colors",children:r.title},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1716,columnNumber:25},void 0),r.artist&&e.jsxDEV("p",{className:"text-xs text-muted-foreground truncate",children:r.artist},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1720,columnNumber:27},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1715,columnNumber:23},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1711,columnNumber:21},void 0),e.jsxDEV("span",{className:"text-xs text-muted-foreground font-mono shrink-0",children:[r.play_count||0," plays"]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1724,columnNumber:21},void 0)]},r.id,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1706,columnNumber:19},void 0))},void 0,!1,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1704,columnNumber:15},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1700,columnNumber:13},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1378,columnNumber:7},void 0)]},void 0,!0,{fileName:"/tmp/hcu-chronicle-hub/src/pages/Search.tsx",lineNumber:1288,columnNumber:5},void 0)};export{zr as default,Pr as splitIntoLines};
