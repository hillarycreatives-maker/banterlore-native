import sys
import re

with open("app/src/main/assets/web/assets/index-BlZXKlh4.js", "r", encoding="utf-8") as f:
    code = f.read()

# Find dL component definition
dl_idx = code.find('dL=({urls:n,filterCss:e')
if dl_idx == -1:
    dl_idx = code.find('function dL(')

if dl_idx == -1:
    print("! dL not found")
    sys.exit(1)

print("Found dL at index:", dl_idx)

# Let's locate state definitions inside dL
old_states = '''    [photoLikes,setPhotoLikes]=p.useState(()=>{
      try{const s=localStorage.getItem(`bl_ph_likes_${targetPostId}`);return s?JSON.parse(s):{}}catch{return{}}
    }),
    [photoComments,setPhotoComments]=p.useState(()=>{
      try{const s=localStorage.getItem(`bl_ph_comments_${targetPostId}`);return s?JSON.parse(s):{}}catch{return{}}
    }),'''

new_states = '''    [photoLikes,setPhotoLikes]=p.useState(()=>{
      try{const s=localStorage.getItem(`bl_ph_likes_${targetPostId}`);return s?JSON.parse(s):{}}catch{return{}}
    }),
    [photoReposts,setPhotoReposts]=p.useState(()=>{
      try{const s=localStorage.getItem(`bl_ph_reposts_${targetPostId}`);return s?JSON.parse(s):{}}catch{return{}}
    }),
    [photoComments,setPhotoComments]=p.useState(()=>{
      try{const s=localStorage.getItem(`bl_ph_comments_${targetPostId}`);return s?JSON.parse(s):{}}catch{return{}}
    }),'''

if old_states in code:
    code = code.replace(old_states, new_states, 1)
    print("✓ Added photoReposts state")
else:
    print("! old_states not found exactly")

# Replace togglePhotoLike and add togglePhotoRepost & handlePhotoComment
old_toggle_like = '''  const togglePhotoLike=(idx,cx,cy)=>{
    const isL=!photoLikes[idx],nLikes={...photoLikes,[idx]:isL};
    setPhotoLikes(nLikes);
    try{localStorage.setItem(`bl_ph_likes_${targetPostId}`,JSON.stringify(nLikes))}catch{}
    if(cx&&cy){
      const hid=Date.now()+Math.random();
      setBurstHearts(prev=>[...prev,{id:hid,x:cx,y:cy}]);
      setTimeout(()=>setBurstHearts(prev=>prev.filter(h=>h.id!==hid)),850);
    }
  };'''

new_toggle_like = '''  const togglePhotoLike=(idx,cx,cy)=>{
    if(!window.__banterLoreCurrentUserId){
      try{sessionStorage.setItem("banterlore_post_login_redirect",window.location.pathname+window.location.search)}catch{}
      window.location.href="#/auth";
      return;
    }
    const isL=!photoLikes[idx],nLikes={...photoLikes,[idx]:isL};
    setPhotoLikes(nLikes);
    try{localStorage.setItem(`bl_ph_likes_${targetPostId}`,JSON.stringify(nLikes))}catch{}
    if(cx&&cy){
      const hid=Date.now()+Math.random();
      setBurstHearts(prev=>[...prev,{id:hid,x:cx,y:cy}]);
      setTimeout(()=>setBurstHearts(prev=>prev.filter(h=>h.id!==hid)),850);
    }
    try{
      const cId=`${targetPostId}_photo_${idx}`;
      if(isL){
        $.from("reactions").insert({user_id:window.__banterLoreCurrentUserId,content_id:cId,content_type:"photo_item",reaction_type:"love"}).then(()=>{},()=>{});
      }else{
        $.from("reactions").delete().eq("user_id",window.__banterLoreCurrentUserId).eq("content_id",cId).eq("reaction_type","love").then(()=>{},()=>{});
      }
    }catch(_){}
  };
  const togglePhotoRepost=(idx)=>{
    if(!window.__banterLoreCurrentUserId){
      try{sessionStorage.setItem("banterlore_post_login_redirect",window.location.pathname+window.location.search)}catch{}
      window.location.href="#/auth";
      return;
    }
    const isR=!photoReposts[idx],nReposts={...photoReposts,[idx]:isR};
    setPhotoReposts(nReposts);
    try{localStorage.setItem(`bl_ph_reposts_${targetPostId}`,JSON.stringify(nReposts))}catch{}
    try{
      const cId=`${targetPostId}_photo_${idx}`;
      if(isR){
        $.from("reposts").insert({user_id:window.__banterLoreCurrentUserId,post_id:cId}).then(()=>{},()=>{});
      }else{
        $.from("reposts").delete().eq("user_id",window.__banterLoreCurrentUserId).eq("post_id",cId).then(()=>{},()=>{});
      }
    }catch(_){}
  };
  const handlePhotoComment=(idx)=>{
    if(!window.__banterLoreCurrentUserId){
      try{sessionStorage.setItem("banterlore_post_login_redirect",window.location.pathname+window.location.search)}catch{}
      window.location.href="#/auth";
      return;
    }
    setActiveCommentPhotoIdx(idx);
  };'''

if old_toggle_like in code:
    code = code.replace(old_toggle_like, new_toggle_like, 1)
    print("✓ Updated togglePhotoLike and added togglePhotoRepost & handlePhotoComment")
else:
    print("! old_toggle_like not found exactly")

# Now update the action bar inside scrollModal for individual photos to include repost and auth check
old_photo_bar = '''            o.jsxDEV("div",{className:"flex items-center justify-around py-2.5 px-3 bg-zinc-900/90 border-t border-white/10 text-xs font-semibold text-white/90",children:[
              o.jsxDEV("button",{type:"button",onClick:()=>togglePhotoLike(idx),className:`flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-white/10 active:scale-95 transition-all cursor-pointer ${isPhLiked?"text-rose-500 font-bold":"text-white/85"}`,children:[o.jsxDEV(jn,{size:16,className:isPhLiked?"fill-rose-500 text-rose-500":""},void 0,!1),o.jsxDEV("span",{children:phLikeCnt>0?`${phLikeCnt} Like`:"Like"},void 0,!1)]},void 0,!0),
              o.jsxDEV("button",{type:"button",onClick:()=>setActiveCommentPhotoIdx(idx),className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-white/10 active:scale-95 transition-all cursor-pointer text-white/85",children:[o.jsxDEV(Mw,{size:16},void 0,!1),o.jsxDEV("span",{children:phCommCnt>0?`${phCommCnt} Comments`:"Comment"},void 0,!1)]},void 0,!0)'''

new_photo_bar = '''            o.jsxDEV("div",{className:"flex items-center justify-around py-2.5 px-3 bg-zinc-900/90 border-t border-white/10 text-xs font-semibold text-white/90",children:[
              o.jsxDEV("button",{type:"button",onClick:()=>togglePhotoLike(idx),className:`flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-white/10 active:scale-95 transition-all cursor-pointer ${isPhLiked?"text-rose-500 font-bold":"text-white/85"}`,children:[o.jsxDEV(jn,{size:16,className:isPhLiked?"fill-rose-500 text-rose-500":""},void 0,!1),o.jsxDEV("span",{children:phLikeCnt>0?`${phLikeCnt} Like`:"Like"},void 0,!1)]},void 0,!0),
              o.jsxDEV("button",{type:"button",onClick:()=>handlePhotoComment(idx),className:"flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-white/10 active:scale-95 transition-all cursor-pointer text-white/85",children:[o.jsxDEV(Mw,{size:16},void 0,!1),o.jsxDEV("span",{children:phCommCnt>0?`${phCommCnt} Comments`:"Comment"},void 0,!1)]},void 0,!0),
              o.jsxDEV("button",{type:"button",onClick:()=>togglePhotoRepost(idx),className:`flex items-center gap-1.5 px-3 py-1.5 rounded-full hover:bg-white/10 active:scale-95 transition-all cursor-pointer ${Boolean(photoReposts[idx])?"text-emerald-500 font-bold":"text-white/85"}`,children:[o.jsxDEV("svg",{viewBox:"0 0 24 24",width:16,height:16,stroke:"currentColor",strokeWidth:2,fill:"none",strokeLinecap:"round",strokeLinejoin:"round",className:Boolean(photoReposts[idx])?"text-emerald-500":""},void 0,!1,{children:[o.jsxDEV("path",{d:"m17 2 4 4-4 4"},void 0,!1),o.jsxDEV("path",{d:"M3 11v-1a4 4 0 0 1 4-4h14"},void 0,!1),o.jsxDEV("path",{d:"m7 22-4-4 4-4"},void 0,!1),o.jsxDEV("path",{d:"M21 13v1a4 4 0 0 1-4 4H3"},void 0,!1)]}),o.jsxDEV("span",{children:Boolean(photoReposts[idx])?"Reposted":"Repost"},void 0,!1)]},void 0,!0)'''

if old_photo_bar in code:
    code = code.replace(old_photo_bar, new_photo_bar, 1)
    print("✓ Updated photo action bar with repost & auth checks")
else:
    print("! old_photo_bar not found exactly")

with open("app/src/main/assets/web/assets/index-BlZXKlh4.js", "w", encoding="utf-8") as f:
    f.write(code)

print("Successfully patched index-BlZXKlh4.js for individual photo reactions & reposts")
