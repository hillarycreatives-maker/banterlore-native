import sys
import re

print("Starting social sync patch...")

# ==============================================================================
# 1. PATCH index-BlZXKlh4.js
# ==============================================================================
with open("app/src/main/assets/web/assets/index-BlZXKlh4.js", "r", encoding="utf-8") as f:
    index_content = f.read()

# A. Expose Co and Bl on window
co_target = 'function Co(n,e,t){if(!n)return{likeCount:0,liked:!1,commentCount:0,giftCount:0,repostCount:0,reposted:!1,bookmarkCount:0,bookmarked:!1,lastFetched:Date.now(),...e};const i=`${n}_${t||"guest"}`,s={...Jl.get(i)||{likeCount:0,liked:!1,commentCount:0,giftCount:0,repostCount:0,reposted:!1,bookmarkCount:0,bookmarked:!1,lastFetched:0},...e,lastFetched:e.lastFetched??Date.now()};Jl.set(i,s);try{sessionStorage.setItem(LS(n,t),JSON.stringify(s))}catch{}const a=wa.get(n);return a&&a.forEach(l=>l(s)),s}'
co_replacement = co_target + ';typeof window<"u"&&(window.__banterLoreUpdateSocial=Co,window.__banterLoreGetSocial=Bl);'

if co_target in index_content:
    index_content = index_content.replace(co_target, co_replacement, 1)
    print("✓ Co and Bl exposed on window")
else:
    print("! Co target not found exactly, searching substring...")
    idx = index_content.find('function Co(n,e,t){')
    if idx != -1:
        end_idx = index_content.find('return a&&a.forEach(l=>l(s)),s}', idx) + len('return a&&a.forEach(l=>l(s)),s}')
        old_co = index_content[idx:end_idx]
        new_co = old_co + ';typeof window<"u"&&(window.__banterLoreUpdateSocial=Co,window.__banterLoreGetSocial=Bl);'
        index_content = index_content[:idx] + new_co + index_content[end_idx:]
        print("✓ Co and Bl exposed on window via substring")

# B. In wt (FeedActionBar like toggle): dispatch banterlore-like-changed
wt_target = 'if(R(ye),M(Ne),Co(n,{liked:ye,likeCount:Ne},L==null?void 0:L.id),ye){'
wt_replacement = 'if(R(ye),M(Ne),Co(n,{liked:ye,likeCount:Ne},L==null?void 0:L.id),window.dispatchEvent(new CustomEvent("banterlore-like-changed",{detail:{postId:n,liked:ye,likeCount:Ne,userId:L==null?void 0:L.id}})),ye){'

if wt_target in index_content:
    index_content = index_content.replace(wt_target, wt_replacement, 1)
    print("✓ wt like dispatch added")
else:
    print("! wt target not found")

# C. In Ce (FeedActionBar repost toggle): add repostCount to event detail
ce_target = 'window.dispatchEvent(new CustomEvent("banterlore-repost-changed",{detail:{postId:n,reposted:ye,userId:L==null?void 0:L.id}}))'
ce_replacement = 'window.dispatchEvent(new CustomEvent("banterlore-repost-changed",{detail:{postId:n,reposted:ye,repostCount:Ne,userId:L==null?void 0:L.id}}))'

if ce_target in index_content:
    index_content = index_content.replace(ce_target, ce_replacement, 1)
    print("✓ Ce repost dispatch updated with repostCount")
else:
    print("! Ce target not found")

# D. In FeedActionBar: listen to banterlore-like-changed and banterlore-repost-changed
feed_listener_target = 'return window.addEventListener("double-tap-like",Y),window.addEventListener("banterlore-double-tap-like",Y),()=>{window.removeEventListener("double-tap-like",Y),window.removeEventListener("banterlore-double-tap-like",Y)}'
feed_listener_replacement = 'const _onLk=ev=>{const d=ev.detail;if(d&&d.postId===n){if(typeof d.liked==="boolean")R(d.liked);if(typeof d.likeCount==="number")M(d.likeCount)}};const _onRp=ev=>{const d=ev.detail;if(d&&d.postId===n){if(typeof d.reposted==="boolean")T(d.reposted);if(typeof d.repostCount==="number")W(d.repostCount)}};return window.addEventListener("double-tap-like",Y),window.addEventListener("banterlore-double-tap-like",Y),window.addEventListener("banterlore-like-changed",_onLk),window.addEventListener("banterlore-repost-changed",_onRp),()=>{window.removeEventListener("double-tap-like",Y),window.removeEventListener("banterlore-double-tap-like",Y),window.removeEventListener("banterlore-like-changed",_onLk),window.removeEventListener("banterlore-repost-changed",_onRp)}'

if feed_listener_target in index_content:
    index_content = index_content.replace(feed_listener_target, feed_listener_replacement, 1)
    print("✓ FeedActionBar listeners added for banterlore-like-changed and banterlore-repost-changed")
else:
    print("! feed_listener_target not found")

# E. In dL (FacebookPhotoGrid): update togglePostLike to check auth and write to DB
dl_like_target = 'const togglePostLike=ev=>{    ev&&ev.stopPropagation&&ev.stopPropagation();    const nl=!postLiked,nc=nl?postLikeCount+1:Math.max(0,postLikeCount-1);    setPostLiked(nl),setPostLikeCount(nc);    window.dispatchEvent(new CustomEvent("banterlore-double-tap-like",{detail:{postId:targetPostId}}));  };'
dl_like_replacement = '''const togglePostLike=ev=>{
    ev&&ev.stopPropagation&&ev.stopPropagation();
    if(!window.__banterLoreCurrentUserId){
      try{sessionStorage.setItem("banterlore_post_login_redirect",window.location.pathname+window.location.search)}catch{}
      window.location.href="#/auth";
      return;
    }
    const nl=!postLiked,nc=nl?postLikeCount+1:Math.max(0,postLikeCount-1);
    setPostLiked(nl),setPostLikeCount(nc);
    window.__banterLoreUpdateSocial&&window.__banterLoreUpdateSocial(targetPostId,{liked:nl,likeCount:nc},window.__banterLoreCurrentUserId);
    window.dispatchEvent(new CustomEvent("banterlore-like-changed",{detail:{postId:targetPostId,liked:nl,likeCount:nc,userId:window.__banterLoreCurrentUserId}}));
    try{
      if(nl){
        $.from("reactions").insert({user_id:window.__banterLoreCurrentUserId,content_id:targetPostId,content_type:"post",reaction_type:"love"}).then(()=>{},()=>{});
      }else{
        $.from("reactions").delete().eq("user_id",window.__banterLoreCurrentUserId).eq("content_id",targetPostId).eq("reaction_type","love").then(()=>{},()=>{});
      }
    }catch(_){}
  };'''

if dl_like_target in index_content:
    index_content = index_content.replace(dl_like_target, dl_like_replacement, 1)
    print("✓ dL togglePostLike updated with auth and DB writes")
else:
    print("! dl_like_target not found, trying normalized search...")
    # Try normalized whitespace
    pattern = r'const\s+togglePostLike\s*=\s*ev\s*=>\s*\{\s*ev&&ev\.stopPropagation&&ev\.stopPropagation\(\);\s*const\s+nl=!postLiked,nc=nl\?postLikeCount\+1:Math\.max\(0,postLikeCount-1\);\s*setPostLiked\(nl\),setPostLikeCount\(nc\);\s*window\.dispatchEvent\(new\s+CustomEvent\("banterlore-double-tap-like",\{detail:\{postId:targetPostId\}\}\)\);\s*\};'
    m = re.search(pattern, index_content)
    if m:
        index_content = index_content[:m.start()] + dl_like_replacement + index_content[m.end():]
        print("✓ dL togglePostLike updated with regex match")
    else:
        print("! regex failed for togglePostLike")

# Write updated index-BlZXKlh4.js
with open("app/src/main/assets/web/assets/index-BlZXKlh4.js", "w", encoding="utf-8") as f:
    f.write(index_content)
print("Updated index-BlZXKlh4.js successfully")
